#pragma once
#include <jni.h>

namespace localify::phone_subtitles {
void initialize(JNIEnv* env, jclass entry);
void install(void* (*resolve)(const char*));
}
