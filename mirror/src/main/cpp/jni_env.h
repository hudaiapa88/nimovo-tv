// SPDX-License-Identifier: GPL-3.0-only
// Copyright (c) 2026 Apadev
// Derived from CastBay airplay/src/main/cpp/video_sink.cpp (https://github.com/weenas/castbay
// @ b56aeed, GPL-3.0, (c) CastBay contributors): the attach-once / detach-on-exit pattern.
#pragma once

#include <jni.h>

namespace nimovo_mirror {

void setJavaVm(JavaVM *vm);
JavaVM *javaVm();

/**
 * This thread's JNIEnv, attaching the thread to the VM the first time it calls in. A thread
 * attached here is detached by a pthread key destructor when it ends: UxPlay's protocol threads
 * (httpd, RTP, mirror, NTP) call into Java and then exit on their own, and Android 6 aborts the
 * process when an attached native thread exits without DetachCurrentThread. Returns nullptr when
 * no VM is known or attaching fails.
 */
JNIEnv *currentEnv();

/** Clears and logs a pending Java exception from a callback; returns true if there was one. */
bool clearException(JNIEnv *env, const char *where);

}  // namespace nimovo_mirror
