// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 Apadev
package com.nimovo.tv.mirror;

import java.nio.ByteBuffer;

/**
 * The JNI boundary of the iPhone screen-mirroring receiver (libnimovo_mirror.so: UxPlay's
 * protocol library plus glue). One receiver per process. The natives are bound with
 * RegisterNatives in JNI_OnLoad; the static {@code on*} methods below are called from UxPlay's
 * protocol threads and forward to the {@link Callbacks} set with {@link #setCallbacks}.
 *
 * <p>Threading: callbacks run on native protocol threads (one for the HTTP/RTSP control
 * connections, one for mirrored video, one for audio). They must return quickly and must never
 * call the natives of this class (stop or disconnect would wait for the very thread that is
 * calling); post such work to another thread.
 *
 * <p>The higher-level receiver (MirrorReceiver, step 3 of ADR-062) owns the lifecycle.
 */
public final class MirrorNative {
    /** Client access: anyone on the network may mirror. */
    public static final int ACCESS_OPEN = 0;
    /** Client access: a new sender types a PIN shown on the TV once; then it is remembered. */
    public static final int ACCESS_PIN = 1;

    /** nativeStart errors (a port is &gt; 0). */
    public static final int START_BAD_ARGUMENTS = -1;
    public static final int START_INIT_FAILED = -2;
    public static final int START_NO_PORT = -3;
    public static final int START_TXT_FAILED = -4;

    /** {@link Callbacks#onVideo} flags. */
    public static final int FLAG_KEY = 0x1;
    public static final int FLAG_CONFIG = 0x2;
    public static final int FLAG_HEVC = 0x4;

    /** TXT records for {@link #txtRecord}. */
    public static final int SERVICE_RAOP = 0;
    public static final int SERVICE_AIRPLAY = 1;

    /** Audio compression types (ct) senders report. */
    public static final int AUDIO_CT_ALAC = 2;
    public static final int AUDIO_CT_AAC_LC = 4;
    public static final int AUDIO_CT_AAC_ELD = 8;

    /** Events from the native receiver; see the class comment for the threading rules. */
    public interface Callbacks {
        /** A sender opened its first connection (a session begins). */
        void onConnectionOpened();

        /** The sender's last connection closed; {@code toreDown}: it ended the stream itself. */
        void onSessionEnded(boolean toreDown);

        /** A sender asks to start a session; return false to refuse it. Names are UTF-8. */
        boolean onClientRequest(String deviceId, byte[] nameUtf8, byte[] modelUtf8);

        /** Mirroring begins with this codec and picture size (the size can change later). */
        void onMirrorStarted(boolean hevc, int width, int height);

        /** The mirror stream thread started or ended. */
        void onMirrorRunning(boolean running);

        /**
         * One Annex B access unit in {@code data[0, size)}, valid only during this call. When
         * {@code configSize} &gt; 0 the first configSize bytes are parameter sets (SPS/PPS, plus
         * VPS for HEVC). {@code ptsUs} is on the sender's clock (same base as audio).
         */
        void onVideo(ByteBuffer data, int size, int configSize, long ptsUs, int flags);

        /** The sender paused (screen locked, app hid the picture) or resumed the stream. */
        void onVideoPaused(boolean paused);

        /** The audio format the sender announced (ct: AUDIO_CT_*, spf: samples per frame). */
        void onAudioFormat(int ct, int samplesPerFrame, boolean usingScreen, boolean isMedia);

        /** One compressed audio frame in {@code data[0, size)}, valid only during this call. */
        void onAudio(ByteBuffer data, int size, int ct, long ptsUs);

        /** Drop audio not yet played. */
        void onAudioFlush();

        /** The sender's volume in its dB scale (-30 to 0; -144 = mute). */
        void onVolume(float db);

        /** Show this 4-digit PIN full screen until the session starts or ends. */
        void onPinRequested(String pin);

        /** A sender just paired by PIN: remember its public key so it skips the PIN next time. */
        void onSenderPaired(String publicKey, String deviceId, byte[] nameUtf8);

        /** The sender's heartbeat (about every 2 s while connected). */
        void onFeedback();
    }

    private static volatile Callbacks callbacks;
    private static volatile boolean loaded;

    private MirrorNative() {}

    /** Loads the native library; false if it is missing or failed to bind. */
    public static synchronized boolean load() {
        if (loaded) return true;
        try {
            System.loadLibrary("nimovo_mirror");
            loaded = true;
        } catch (UnsatisfiedLinkError e) {
            loaded = false;
        }
        return loaded;
    }

    public static void setCallbacks(Callbacks value) {
        callbacks = value;
    }

    /**
     * Starts listening. Returns the TCP port (&gt; 0) or a START_* error. See the native
     * documentation in mirror_jni.cpp for each parameter.
     */
    public static int start(byte[] nameUtf8, byte[] hwAddr, String keyFile, int width, int height,
            int maxFps, int access, String[] pairedKeys, boolean allowTakeover, boolean hevc,
            int preferredPort) {
        return nativeStart(nameUtf8, hwAddr, keyFile, width, height, maxFps, access,
                pairedKeys == null ? new String[0] : pairedKeys, allowTakeover, hevc, preferredPort);
    }

    public static void stop() {
        nativeStop();
    }

    public static boolean isRunning() {
        return nativeIsRunning();
    }

    /** Ends the current sender's session; the receiver keeps listening. */
    public static void disconnect() {
        nativeDisconnect();
    }

    /** The TXT record of SERVICE_RAOP or SERVICE_AIRPLAY as "key=value" entries. */
    public static String[] txtRecord(int service) {
        String[] txt = nativeTxtRecord(service);
        return txt == null ? new String[0] : txt;
    }

    /** Replaces the list of senders allowed to skip the PIN (e.g. after "forget devices"). */
    public static void setPairedKeys(String[] keys) {
        nativeSetPairedKeys(keys == null ? new String[0] : keys);
    }

    /** Test hook: a native thread attaches, calls in and exits (must not abort the process). */
    public static void testThreadExit() {
        nativeTestThreadExit();
    }

    private static native int nativeStart(byte[] nameUtf8, byte[] hwAddr, String keyFile, int width,
            int height, int maxFps, int access, String[] pairedKeys, boolean allowTakeover,
            boolean hevc, int preferredPort);

    private static native void nativeStop();

    private static native boolean nativeIsRunning();

    private static native void nativeDisconnect();

    private static native String[] nativeTxtRecord(int service);

    private static native void nativeSetPairedKeys(String[] keys);

    private static native void nativeTestThreadExit();

    // ---- called from native code (names and signatures are bound in mirror_jni.cpp) ----

    private static void onConnectionOpened() {
        Callbacks c = callbacks;
        if (c != null) c.onConnectionOpened();
    }

    private static void onSessionEnded(boolean toreDown) {
        Callbacks c = callbacks;
        if (c != null) c.onSessionEnded(toreDown);
    }

    private static boolean onClientRequest(String deviceId, byte[] nameUtf8, byte[] modelUtf8) {
        Callbacks c = callbacks;
        return c == null || c.onClientRequest(deviceId, nameUtf8, modelUtf8);
    }

    private static void onMirrorStarted(boolean hevc, int width, int height) {
        Callbacks c = callbacks;
        if (c != null) c.onMirrorStarted(hevc, width, height);
    }

    private static void onMirrorRunning(boolean running) {
        Callbacks c = callbacks;
        if (c != null) c.onMirrorRunning(running);
    }

    private static void onVideo(ByteBuffer data, int size, int configSize, long ptsUs, int flags) {
        Callbacks c = callbacks;
        if (c != null) c.onVideo(data, size, configSize, ptsUs, flags);
    }

    private static void onVideoPaused(boolean paused) {
        Callbacks c = callbacks;
        if (c != null) c.onVideoPaused(paused);
    }

    private static void onAudioFormat(int ct, int samplesPerFrame, boolean usingScreen, boolean isMedia) {
        Callbacks c = callbacks;
        if (c != null) c.onAudioFormat(ct, samplesPerFrame, usingScreen, isMedia);
    }

    private static void onAudio(ByteBuffer data, int size, int ct, long ptsUs) {
        Callbacks c = callbacks;
        if (c != null) c.onAudio(data, size, ct, ptsUs);
    }

    private static void onAudioFlush() {
        Callbacks c = callbacks;
        if (c != null) c.onAudioFlush();
    }

    private static void onVolume(float db) {
        Callbacks c = callbacks;
        if (c != null) c.onVolume(db);
    }

    private static void onPinRequested(String pin) {
        Callbacks c = callbacks;
        if (c != null) c.onPinRequested(pin);
    }

    private static void onSenderPaired(String publicKey, String deviceId, byte[] nameUtf8) {
        Callbacks c = callbacks;
        if (c != null) c.onSenderPaired(publicKey, deviceId, nameUtf8);
    }

    private static void onFeedback() {
        Callbacks c = callbacks;
        if (c != null) c.onFeedback();
    }
}
