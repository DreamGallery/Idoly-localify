#pragma once
#include "managed_api.h"
#include <jni.h>
#include <android/log.h>

namespace localify::subtitles {
class CallbackEnv {
public:
    JNIEnv* env = nullptr;
    explicit CallbackEnv(JavaVM* vm) : vm(vm) {
        const auto status = vm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6);
        if (status == JNI_EDETACHED) attached = vm->AttachCurrentThread(&env, nullptr) == JNI_OK;
    }
    ~CallbackEnv() {
        if (env && env->ExceptionCheck()) {
            env->ExceptionClear();
            __android_log_print(ANDROID_LOG_WARN, "IdolyCaptions", "Subtitle callback failed");
        }
        if (attached) vm->DetachCurrentThread();
    }
    bool ok() const { return env && !env->ExceptionCheck(); }
private:
    JavaVM* vm;
    bool attached = false;
};

struct Point { float x, y, z; };
struct Pixel { float x, y; };
struct Rect { float x, y, width, height; };

inline float screenEdge(const managed::Api& api, const managed::Method* toScreen, void* graphic, bool upperEdge, void* camera) {
    void* rect = api.get(graphic, "transform");
    if (!rect) throw std::runtime_error("Missing subtitle anchor rectangle");
    Rect bounds = api.value<Rect>(api.get(rect, "rect", "UnityEngine.Rect"));
    Point edge{bounds.x + bounds.width * 0.5f, bounds.y + (upperEdge ? bounds.height : 0.f), 0.f};
    void* local[] = {&edge};
    auto* transform = api.find(api.objectClass(rect), "TransformPoint", "UnityEngine.Vector3", {"UnityEngine.Vector3"});
    Point world = api.value<Point>(api.call(transform, rect, local));
    void* args[] = {camera, &world};
    return api.value<Pixel>(api.call(toScreen, nullptr, args)).y;
}

} // namespace localify::subtitles
