#include "phone_subtitles.h"
#include "phone_voice_clock.h"
#include "managed_api.h"
#include "inline_hook.h"
#include <android/log.h>
#include <shadowhook.h>
#include <cstdint>

namespace localify::phone_subtitles {
namespace {
using Event = void (*)(void*, const void*);
using Bind = void (*)(void*, void*, const void*);
Bind originalBind = nullptr;
Event originalTalk = nullptr, originalFinish = nullptr, originalClear = nullptr, originalUpdate = nullptr;
managed::Api api{};
VoiceClock voice(api);
const managed::Method* getAssetId = nullptr;
JavaVM* vm = nullptr;
jclass callbackClass = nullptr;
jmethodID selectTrack = nullptr, updatePosition = nullptr, setArea = nullptr;
void* iconField = nullptr;
void* timerField = nullptr;
const managed::Method* toScreen = nullptr;
const managed::Method* screenHeight = nullptr;
bool installed = false;

// TelephoneView runs on the Unity thread. The view is only an identity for
// matching callbacks and is never dereferenced after the game hands it back.
void* activeView = nullptr;
bool talking = false;
bool layoutSettled = false;
int64_t lastMs = -1, nextMs = 0;

class CallbackEnv {
public:
    JNIEnv* env = nullptr;
    CallbackEnv() {
        const auto status = vm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6);
        if (status == JNI_EDETACHED) attached = vm->AttachCurrentThread(&env, nullptr) == JNI_OK;
    }
    ~CallbackEnv() {
        if (env && env->ExceptionCheck()) {
            env->ExceptionClear();
            __android_log_print(ANDROID_LOG_WARN, "IdolyPhone", "Subtitle callback failed");
        }
        if (attached) vm->DetachCurrentThread();
    }
    bool ok() const { return env && !env->ExceptionCheck(); }
private:
    bool attached = false;
};

bool select(void* id) {
    CallbackEnv callback;
    if (!callback.env) return false;
    jstring name = nullptr;
    if (id) {
        name = callback.env->NewString(reinterpret_cast<const jchar*>(api.stringChars(id)), api.stringLength(id));
        if (!name) return false;
    }
    const auto found = callback.env->CallStaticBooleanMethod(callbackClass, selectTrack, name);
    if (name) callback.env->DeleteLocalRef(name);
    return callback.ok() && found == JNI_TRUE;
}

struct Point { float x, y, z; };
struct Pixel { float x, y; };
struct Rect { float x, y, width, height; };

float screenEdge(void* graphic, bool upperEdge, void* camera) {
    void* rect = api.get(graphic, "transform");
    if (!rect) throw std::runtime_error("Missing phone graphic rectangle");
    Rect bounds = api.value<Rect>(api.get(rect, "rect", "UnityEngine.Rect"));
    Point edge{bounds.x + bounds.width * 0.5f, bounds.y + (upperEdge ? bounds.height : 0.f), 0.f};
    void* local[] = {&edge};
    auto* transform = api.find(api.objectClass(rect), "TransformPoint", "UnityEngine.Vector3", {"UnityEngine.Vector3"});
    Point world = api.value<Point>(api.call(transform, rect, local));
    void* args[] = {camera, &world};
    return api.value<Pixel>(api.call(toScreen, nullptr, args)).y;
}

void measureArea(void* view) {
    if (!iconField || !timerField || !toScreen || !screenHeight || !setArea) return;
    try {
        void* icon = nullptr;
        void* timer = nullptr;
        api.fieldGet(view, iconField, &icon);
        api.fieldGet(view, timerField, &timer);
        if (!icon || !timer) return;
        const auto height = api.value<int32_t>(api.call(screenHeight, nullptr));
        if (height <= 0) return;
        void* canvas = api.get(timer, "canvas");
        void* root = api.get(canvas, "rootCanvas");
        void* camera = api.value<int32_t>(api.get(root, "renderMode", "UnityEngine.RenderMode")) == 0
                ? nullptr : api.get(root, "worldCamera");
        const float top = 1.f - screenEdge(icon, false, camera) / height;
        const float bottom = 1.f - screenEdge(timer, true, camera) / height;
#ifndef NDEBUG
        __android_log_print(ANDROID_LOG_DEBUG, "IdolyPhone", "Graphic edges %.4f..%.4f", top, bottom);
#endif
        if (!(top > 0.f && bottom < 1.f && bottom > top)) return;
        CallbackEnv callback;
        if (callback.env) callback.env->CallStaticVoidMethod(callbackClass, setArea, top, bottom);
    } catch (const std::exception& error) {
        // Some game layouts do not expose their graphics. The overlay also
        // has a proportional placement for the standard telephone layout.
#ifndef NDEBUG
        __android_log_print(ANDROID_LOG_DEBUG, "IdolyPhone", "Telephone layout: %s", error.what());
#endif
    }
}

void position(int64_t ms) {
    const bool due = ms < lastMs || ms >= nextMs;
    lastMs = ms;
    if (!due) return;
    CallbackEnv callback;
    if (!callback.env) return;
    const auto next = callback.env->CallStaticLongMethod(callbackClass, updatePosition, static_cast<jlong>(ms));
    if (callback.ok()) nextMs = next;
}

void reset(void* self) {
    if (!installed || self != activeView || !self) return;
    activeView = nullptr;
    talking = false;
    voice.clear();
    select(nullptr);
}

void bind(void* self, void* telephone, const void* method) {
    reset(activeView);
    originalBind(self, telephone, method);
    if (installed) {
        void* id = nullptr;
        try { if (telephone) id = api.call(getAssetId, telephone); }
        catch (const std::exception&) { id = nullptr; }
        if (id && select(id)) {
            voice.bind(api.string(id));
            activeView = self;
            talking = false;
            lastMs = -1;
            nextMs = 0;
        }
    }
}

void talk(void* self, const void* method) {
    originalTalk(self, method);
    if (!installed || self != activeView) return;
    talking = true;
    layoutSettled = false;
    measureArea(self);
}

void update(void* self, const void* method) {
    originalUpdate(self, method);
    if (!installed || !talking || self != activeView) return;
    const auto ms = voice.milliseconds();
    if (ms && !layoutSettled) {
        measureArea(self);
        layoutSettled = true;
    }
    position(ms.value_or(-1));
}

void finish(void* self, const void* method) {
    reset(self);
    originalFinish(self, method);
}
void clear(void* self, const void* method) {
    // The game also clears this view between binding the call and showing
    // the ringing/talking states. The track remains bound until the next
    // telephone is selected or this call finishes.
    if (installed && activeView == self && talking) {
        position(-1);
        talking = false;
        lastMs = -1;
        nextMs = 0;
    }
    originalClear(self, method);
}

template<class Fn>
bool hook(const managed::Method* method, Fn replacement, Fn& original) {
    return method && installInlineHook(method->pointer, reinterpret_cast<void*>(replacement),
                                       original, shadowhook_hook_func_addr);
}
} // namespace

void initialize(JNIEnv* env, jclass entry) {
    if (callbackClass) return;
    if (env->GetJavaVM(&vm) != JNI_OK) return;
    selectTrack = env->GetStaticMethodID(entry, "selectPhoneSubtitleTrack", "(Ljava/lang/String;)Z");
    if (!env->ExceptionCheck()) updatePosition = env->GetStaticMethodID(entry, "updatePhoneSubtitlePosition", "(J)J");
    if (!env->ExceptionCheck()) setArea = env->GetStaticMethodID(entry, "setPhoneSubtitleArea", "(FF)V");
    if (env->ExceptionCheck()) { env->ExceptionClear(); return; }
    callbackClass = static_cast<jclass>(env->NewGlobalRef(entry));
}

void install(void* (*resolve)(const char*)) {
    if (installed || !callbackClass) return;
    try {
        api.load(resolve);
        auto* view = api.klass("Solis.Common", "TelephoneView");
        const auto* setData = api.find(view, "SetTelephoneData", "System.Void", {"Solis.Common.Proto.Master.Telephone"});
        const auto* showTalk = api.find(view, "ShowTalkingView", "System.Void");
        const auto* showFinish = api.find(view, "ShowFinishTalkView", "System.Void");
        const auto* clearView = api.find(view, "ClearView", "System.Void");
        if (!setData || !showTalk || !showFinish || !clearView) return;
        auto* master = api.classFromType(api.paramType(setData, 0));
        getAssetId = api.find(master, "get_AssetId", "System.String");
        if (!getAssetId) return;
        // The portrait sprite extends well past its mask. The visible bottom
        // belongs to the circular frame, not to the portrait's texture.
        iconField = api.field(view, "_charaIconCircle");
        timerField = api.field(view, "_talkingTime");
        toScreen = api.find(api.klass("UnityEngine", "RectTransformUtility", "UnityEngine.UIModule.dll"),
                            "WorldToScreenPoint", "UnityEngine.Vector2", {"UnityEngine.Camera", "UnityEngine.Vector3"}, true);
        screenHeight = api.find(api.klass("UnityEngine", "Screen", "UnityEngine.CoreModule.dll"),
                                "get_height", "System.Int32", {}, true);
        installed = voice.prepare() && hook(api.find(view, "Update", "System.Void"), update, originalUpdate)
                 && hook(setData, bind, originalBind)
                 && hook(showTalk, talk, originalTalk) && hook(showFinish, finish, originalFinish)
                 && hook(clearView, clear, originalClear);
    } catch (const std::exception&) {
        installed = false;
    }
    __android_log_print(installed ? ANDROID_LOG_INFO : ANDROID_LOG_WARN, "IdolyPhone",
                        "Telephone subtitle integration %s", installed ? "ready" : "unavailable");
}
} // namespace localify::phone_subtitles
