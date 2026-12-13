# SPDX-License-Identifier: GPL-3.0-or-later
# libnimovo_mirror.so finds MirrorNative and its static on* callbacks by name (FindClass /
# GetStaticMethodID / RegisterNatives in mirror_jni.cpp): R8 must not rename or remove them.
-keep class com.nimovo.tv.mirror.MirrorNative { *; }
-keep interface com.nimovo.tv.mirror.MirrorNative$Callbacks { *; }
