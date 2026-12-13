// SPDX-License-Identifier: GPL-3.0-only
// Copyright (c) 2026 Apadev
// Derived from CastBay airplay/src/main/cpp/video_sink.cpp (https://github.com/weenas/castbay
// @ b56aeed, GPL-3.0, (c) CastBay contributors).
#include "jni_env.h"

#include <android/log.h>
#include <pthread.h>

namespace {
JavaVM *g_vm = nullptr;
pthread_key_t g_detach_key;
pthread_once_t g_detach_key_once = PTHREAD_ONCE_INIT;

// Runs as a thread that currentEnv() attached ends (any non-null key value triggers it).
void detachOnExit(void *) {
    JNIEnv *env = nullptr;
    if (g_vm && g_vm->GetEnv(reinterpret_cast<void **>(&env), JNI_VERSION_1_6) == JNI_OK) {
        g_vm->DetachCurrentThread();
    }
}

void createKey() { pthread_key_create(&g_detach_key, detachOnExit); }
}  // namespace

namespace nimovo_mirror {

void setJavaVm(JavaVM *vm) { g_vm = vm; }
JavaVM *javaVm() { return g_vm; }

JNIEnv *currentEnv() {
    if (!g_vm) return nullptr;
    JNIEnv *env = nullptr;
    if (g_vm->GetEnv(reinterpret_cast<void **>(&env), JNI_VERSION_1_6) == JNI_OK) return env;
    JavaVMAttachArgs args{JNI_VERSION_1_6, "NimovoMirror", nullptr};
    if (g_vm->AttachCurrentThread(&env, &args) != JNI_OK) return nullptr;
    pthread_once(&g_detach_key_once, createKey);
    pthread_setspecific(g_detach_key, g_vm);
    return env;
}

bool clearException(JNIEnv *env, const char *where) {
    if (!env->ExceptionCheck()) return false;
    __android_log_print(ANDROID_LOG_ERROR, "NimovoMirror", "Java exception in %s", where);
    env->ExceptionDescribe();
    env->ExceptionClear();
    return true;
}

}  // namespace nimovo_mirror
