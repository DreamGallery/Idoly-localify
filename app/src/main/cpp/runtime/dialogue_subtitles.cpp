#include "dialogue_subtitles.h"
#include "subtitle_support.h"
#include "inline_hook.h"
#include "game_animated_text.h"
#include <shadowhook.h>
#include <atomic>
#include <cmath>
#include <cstring>

namespace localify::dialogue {
namespace {
using subtitles::CallbackEnv;
using Event = void (*)(void*, const managed::Method*);
JavaVM* vm = nullptr;
jclass entry = nullptr;
jmethodID selectScript = nullptr, annotateText = nullptr, selectMovie = nullptr, updateMovie = nullptr;
void* (*newUtf16)(const char16_t*, int32_t) = nullptr;
managed::Api api{};
Event originalLate = nullptr, originalDisable = nullptr;
void* playerField = nullptr;
const managed::Method *getClip, *getTime, *prepared, *playing, *paused, *toScreen, *screenHeight;
bool active = false;
std::atomic<bool> bilingualEnabled{false};

// Only compare these identities while handling a live VideoImage callback.
struct Playback {
    void* view = nullptr;
    void* clip = nullptr;
    bool matched = false;
    int64_t last = -1, next = 0;
};
Playback current;

bool bindMovie(void* id) {
    CallbackEnv callback(vm);
    if (!callback.env) return false;
    jstring name = id ? callback.env->NewString(reinterpret_cast<const jchar*>(api.stringChars(id)),
                                                api.stringLength(id)) : nullptr;
    if (id && !name) return false;
    auto found = callback.env->CallStaticBooleanMethod(entry, selectMovie, name);
    if (name) callback.env->DeleteLocalRef(name);
    return callback.ok() && found == JNI_TRUE;
}

void reset(void* self) {
    if (current.view != self) return;
    if (current.matched) bindMovie(nullptr);
    current = {};
}

void position(void* image, int64_t ms) {
    const bool due = ms < current.last || ms >= current.next;
    current.last = ms;
    if (!due) return;
    float top = 0, bottom = 1;
    try {
        const auto height = api.value<int32_t>(api.call(screenHeight, nullptr));
        void* root = api.get(api.get(image, "canvas"), "rootCanvas");
        void* camera = api.value<int32_t>(api.get(root, "renderMode", "UnityEngine.RenderMode")) == 0
                            ? nullptr : api.get(root, "worldCamera");
        if (height > 0 && toScreen) {
            const float upper = 1.f - subtitles::screenEdge(api, toScreen, image, true, camera) / height;
            const float lower = 1.f - subtitles::screenEdge(api, toScreen, image, false, camera) / height;
            if (lower > upper && upper >= -0.01f && lower <= 1.01f) {
                top = upper;
                bottom = lower;
            }
        }
    } catch (const std::exception&) {
        // Older UI prefabs rely on the video's aspect ratio and the game viewport.
    }
    CallbackEnv callback(vm);
    if (!callback.env) return;
    auto next = callback.env->CallStaticLongMethod(entry, updateMovie, static_cast<jlong>(ms), top, bottom);
    if (callback.ok()) current.next = next;
}

void lateUpdate(void* self, const managed::Method* method) {
    originalLate(self, method);
    if (!active) return;
    try {
        void* player = nullptr;
        api.fieldGet(self, playerField, &player);
        void* clip = player ? api.call(getClip, player) : nullptr;
        if (!clip) { reset(self); return; }
        if (current.view != self || current.clip != clip) {
            void* name = api.get(clip, "name", "System.String");
            const auto asset = api.string(name);
            if (asset.rfind("mov_adv_", 0) != 0 && asset.rfind("mov_campaign_", 0) != 0 &&
                asset.rfind("adv_campaign_", 0) != 0) {
                // Menu and title movies also use VideoImage. Skip their name
                // lookup on following frames without replacing an active story.
                if (self == current.view) reset(self);
                if (!current.matched) current = {self, clip, false};
                return;
            }
            current = {self, clip, bindMovie(name)};
#ifndef NDEBUG
            __android_log_print(ANDROID_LOG_DEBUG, "IdolyCaptions", "Movie %s matched=%d", asset.c_str(), current.matched);
#endif
        }
        if (!current.matched) return;
        if (!api.value<bool>(api.call(prepared, player)) ||
            !(api.value<bool>(api.call(playing, player)) || api.value<bool>(api.call(paused, player)))) {
            if (current.last >= 0) position(self, -1);
            return;
        }
        double time = api.value<double>(api.call(getTime, player));
        position(self, std::isfinite(time) && time >= 0 && time < 2147483 ? std::llround(time * 1000) : -1);
    } catch (const std::exception&) {
        reset(self);
    }
}

void disable(void* self, const managed::Method* method) {
    reset(self);
    originalDisable(self, method);
}

bool installMovies() {
    auto* view = api.klass("Solis.Common", "VideoImage", "solis-submodule.Runtime.dll");
    auto* player = api.klass("UnityEngine.Video", "VideoPlayer", "UnityEngine.VideoModule.dll");
    if (!view || !player) return false;
    playerField = api.field(view, "_videoPlayer");
    const auto* late = api.find(view, "LateUpdate", "System.Void");
    const auto* off = api.find(view, "OnDisable", "System.Void");
    getClip = api.find(player, "get_clip", "UnityEngine.Video.VideoClip");
    getTime = api.find(player, "get_time", "System.Double");
    prepared = api.find(player, "get_isPrepared", "System.Boolean");
    playing = api.find(player, "get_isPlaying", "System.Boolean");
    paused = api.find(player, "get_isPaused", "System.Boolean");
    toScreen = api.find(api.klass("UnityEngine", "RectTransformUtility", "UnityEngine.UIModule.dll"),
                        "WorldToScreenPoint", "UnityEngine.Vector2", {"UnityEngine.Camera", "UnityEngine.Vector3"}, true);
    screenHeight = api.find(api.klass("UnityEngine", "Screen", "UnityEngine.CoreModule.dll"),
                            "get_height", "System.Int32", {}, true);
    return playerField && late && off && getClip && getTime && prepared && playing && paused &&
        installInlineHook(off->pointer, reinterpret_cast<void*>(disable), originalDisable, shadowhook_hook_func_addr) &&
        installInlineHook(late->pointer, reinterpret_cast<void*>(lateUpdate), originalLate, shadowhook_hook_func_addr);
}
} // namespace

void setBilingual(bool value) { bilingualEnabled.store(value, std::memory_order_relaxed); }

bool enabled() { return bilingualEnabled.load(std::memory_order_relaxed) && entry && newUtf16; }

void initialize(JNIEnv* env, jclass clazz, bool bilingual) {
    if (env->GetJavaVM(&vm) != JNI_OK) return;
    // The original subtitles are part of the video. Only live dialogue needs ruby.
    selectMovie = env->GetStaticMethodID(clazz, "selectMovieSubtitleTrack", "(Ljava/lang/String;)Z");
    if (!env->ExceptionCheck()) updateMovie = env->GetStaticMethodID(clazz, "updateMovieSubtitlePosition", "(JFF)J");
    if (!env->ExceptionCheck()) selectScript = env->GetStaticMethodID(clazz, "selectDialogueStory", "(Ljava/lang/String;)V");
    if (!env->ExceptionCheck()) annotateText = env->GetStaticMethodID(clazz, "annotateDialogue",
        "(Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;");
    if (env->ExceptionCheck()) { env->ExceptionClear(); return; }
    entry = static_cast<jclass>(env->NewGlobalRef(clazz));
    setBilingual(bilingual);
}

void install(void* (*resolve)(const char*)) {
    if (!entry) return;
    try {
        api.load(resolve);
        newUtf16 = reinterpret_cast<decltype(newUtf16)>(resolve("il2cpp_string_new_utf16"));
        active = installMovies();
    } catch (const std::exception&) {
        active = false;
    }
    __android_log_print(ANDROID_LOG_INFO, "IdolyCaptions", "Dialogue=%d movie=%d", enabled(), active);
}

void selectStory(const std::string& filename) {
    // Remember the current script even if the user enables annotations mid-story.
    if (!entry) return;
    CallbackEnv callback(vm);
    if (!callback.env) return;
    auto name = callback.env->NewStringUTF(filename.c_str());
    if (!name) return;
    callback.env->CallStaticVoidMethod(entry, selectScript, name);
    callback.env->DeleteLocalRef(name);
}

bool candidate(std::string_view name) {
    return name == "Message Label" || name == "Message Text" || name == "MessageText" ||
           name == "CalcText" || name == "SerifLabel" || name == "SelectText" || name == "Serif" || name == "Text" || name == "Narration Label" ||
           name == "Narration Text" || name == "Title Label";
}

const char* role(std::string_view path) {
    using game_animated_text::endsWithPath;
    if (path.find("/ADVCaptureCanvas/") != path.npos) return nullptr;
    // Match a full engine segment. VerticalADVEngine uses a different box.
    if (endsWithPath(path, "ADVEngine/UI/Canvas/Root/UI Layer/Message Area/Message Container/Message Label"))
        return "wide";
    if (endsWithPath(path, "Message Container/Message Label")) return "ordinary";
    if (endsWithPath(path, "Love UI/Message Area/Message Container/Message Root/Message Text")) return "love";
    if (path.find("SelectButtonRoot/") != path.npos && endsWithPath(path, "SelectText")) return "homeChoice";
    if (endsWithPath(path, "Bottom/SerifWIndow/Serif")) return "home";
    if (endsWithPath(path, "Serif/SerifBox/SerifLabel")) return "homeBubble";
    if (endsWithPath(path, "MessageDetailList/CalcText")) return "measure";
    if (endsWithPath(path, "MessageDetailListCell(Clone)/CharaMessage/MessageArea/MessageText")) return "message";
    if (endsWithPath(path, "MessageDetailListCell(Clone)/SelfMessage/MessageArea/MessageText") ||
        (path.find("/MessageDetailFooter/SelectMessageArea/") != path.npos &&
         endsWithPath(path, "MessageMask/MessageText")) ||
        endsWithPath(path, "MessageDetailFooter/MessageSelectButton/Text")) return "reply";
    if (path.find("ADVEngine/") != path.npos) {
        if (path.find("/Choice Group/") != path.npos) return "choice";
        if (path.find("/Narration") != path.npos || path.find("/Title") != path.npos) return "ordinary";
    }
    return nullptr;
}

void* annotate(void* text, const char* kind) {
    if (!enabled() || !text || !kind) return text;
    const int count = api.stringLength(text);
    if (count <= 0 || count > 2048) return text;
    CallbackEnv callback(vm);
    auto* env = callback.env;
    if (!env || env->PushLocalFrame(4) != JNI_OK) return text;
    auto roleName = env->NewStringUTF(kind);
    auto line = roleName ? env->NewString(reinterpret_cast<const jchar*>(api.stringChars(text)), count) : nullptr;
    auto result = line ? static_cast<jstring>(env->CallStaticObjectMethod(entry, annotateText, roleName, line)) : nullptr;
    void* replacement = nullptr;
    if (callback.ok() && result) {
        const auto length = env->GetStringLength(result);
        if (const auto* chars = env->GetStringChars(result, nullptr)) {
            replacement = newUtf16(reinterpret_cast<const char16_t*>(chars), length);
            env->ReleaseStringChars(result, chars);
        }
    }
    env->PopLocalFrame(nullptr);
    return replacement ? replacement : text;
}
} // namespace localify::dialogue
