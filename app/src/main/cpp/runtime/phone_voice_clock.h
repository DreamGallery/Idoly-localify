#pragma once
#include "managed_api.h"
#include <chrono>
#include <optional>

namespace localify::phone_subtitles {

// The telephone UI enters "talking" before the voice starts. Only the
// matching playing clip provides a position relative to the subtitle file.
class VoiceClock {
public:
    explicit VoiceClock(const managed::Api& api) : api(api) {}

    bool prepare() {
        auto* audio = api.klass("UnityEngine", "AudioSource", "UnityEngine.AudioModule.dll");
        auto* clip = api.klass("UnityEngine", "AudioClip", "UnityEngine.AudioModule.dll");
        auto* object = api.klass("UnityEngine", "Object", "UnityEngine.CoreModule.dll");
        auto* array = api.klass("System", "Array", "mscorlib.dll");
        if (!audio || !clip || !object || !array) return false;
        audioType = api.typeObject(api.classType(audio));
        findSources = api.find(object, "FindObjectsOfType", "UnityEngine.Object[]", {"System.Type"}, true);
        if (!findSources) {
            auto* resources = api.klass("UnityEngine", "Resources", "UnityEngine.CoreModule.dll");
            findSources = api.find(resources, "FindObjectsOfTypeAll", "UnityEngine.Object[]", {"System.Type"}, true);
        }
        length = api.find(array, "get_Length", "System.Int32");
        item = api.find(array, "GetValue", "System.Object", {"System.Int32"});
        playing = api.find(audio, "get_isPlaying", "System.Boolean");
        getClip = api.find(audio, "get_clip", "UnityEngine.AudioClip");
        getName = api.find(object, "get_name", "System.String");
        samples = api.find(audio, "get_timeSamples", "System.Int32");
        frequency = api.find(clip, "get_frequency", "System.Int32");
        return audioType && findSources && length && item && playing && getClip && getName && samples && frequency;
    }

    void bind(const std::string& id) {
        clear();
        expected = "sud_vo_phone_" + id;
    }

    void clear() {
        if (sourceHandle) api.release(sourceHandle);
        if (clipHandle) api.release(clipHandle);
        sourceHandle = clipHandle = 0;
        expected.clear();
        nextSearch = {};
    }

    std::optional<int64_t> milliseconds() {
        if (expected.empty()) return {};
        try {
            void* source = sourceHandle ? api.target(sourceHandle) : nullptr;
            void* clip = clipHandle ? api.target(clipHandle) : nullptr;
            if (!source || !clip || api.call(getClip, source) != clip) {
                const auto now = std::chrono::steady_clock::now();
                if (now < nextSearch) return {};
                nextSearch = now + std::chrono::milliseconds(100);
                source = findPlayingSource();
            }
            if (!source || !api.value<bool>(api.call(playing, source))) return {};
            const int frames = api.value<int>(api.call(samples, source));
            if (frames < 0) return {};
            return int64_t(frames) * 1000 / rate;
        } catch (const std::exception&) {
            return {};
        }
    }

private:
    void* findPlayingSource() {
        void* args[] = {audioType};
        managed::Root array(api, api.call(findSources, nullptr, args));
        if (!array.get()) return nullptr;
        const int count = api.value<int>(api.call(length, array.get()));
        for (int i = 0; i < count; ++i) {
            void* index[] = {&i};
            void* source = api.call(item, array.get(), index);
            if (!source || !api.value<bool>(api.call(playing, source))) continue;
            void* clip = api.call(getClip, source);
            if (!clip || api.string(api.call(getName, clip)) != expected) continue;
            const int hz = api.value<int>(api.call(frequency, clip));
            if (hz <= 0) continue;
            if (sourceHandle) api.release(sourceHandle);
            if (clipHandle) api.release(clipHandle);
            sourceHandle = api.weak(source, false);
            clipHandle = api.weak(clip, false);
            rate = hz;
            return source;
        }
        return nullptr;
    }

    const managed::Api& api;
    void* audioType = nullptr;
    const managed::Method *findSources = nullptr, *length = nullptr, *item = nullptr;
    const managed::Method *playing = nullptr, *getClip = nullptr, *getName = nullptr;
    const managed::Method *samples = nullptr, *frequency = nullptr;
    uint32_t sourceHandle = 0, clipHandle = 0;
    int rate = 0;
    std::string expected;
    std::chrono::steady_clock::time_point nextSearch{};
};
}
