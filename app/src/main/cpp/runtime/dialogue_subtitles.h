#pragma once
#include <jni.h>
#include <string>
#include <string_view>

namespace localify::dialogue {
void initialize(JNIEnv* env, jclass entry, bool bilingual);
void setBilingual(bool value);
void install(void* (*resolve)(const char*));
bool enabled();
void selectStory(const std::string& filename);
void* annotate(void* text, const char* role);
const char* role(std::string_view path);
bool candidate(std::string_view name);
}
