// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 Apadev
package com.nimovo.tv.mirror;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * The iPhone screen-mirroring receiver (ADR-062): the native protocol receiver
 * ({@link MirrorNative}), its DNS-SD announcement ({@link MirrorAdvertiser}), the remembered PIN
 * pairings ({@link PairedSenders}) and the session state ({@link MirrorSession}) behind one
 * object the app owns from onStart to onStop. One per process (the native receiver is global).
 *
 * <p>Threads. {@link #start}, {@link #stop}, {@link #disconnect}, {@link #reannounce} and
 * {@link #forgetPairedSenders} are called on the main thread. Listener methods marked "main"
 * are posted to the main thread and never arrive after {@link #stop}. The hot-path methods
 * ({@code onMirrorFrame}, {@code onMirrorAudio*}) run on the protocol threads: they must copy
 * what they need before returning (the buffer is reused) and must not call this class.
 */
public final class MirrorReceiver {
    private static final String TAG = "NimovoMirror";
    private static final long WATCHDOG_EVERY_MS = 2_000;

    /** Events for the app. Only the first three must be implemented. */
    public interface Listener {
        /**
         * Main. Mirroring started, or its codec or picture size changed (rotation can do
         * that): (re)start the decoder for {@code hevc ? video/hevc : video/avc}. The first
         * frames carry the parameter sets; {@link #latestVideoConfig} has the newest.
         */
        void onMirrorStarted(int width, int height, boolean hevc);

        /**
         * Protocol thread, hot path. One Annex B access unit in {@code data[0, size)}, valid
         * only during this call. When {@code configSize} &gt; 0 the first configSize bytes are
         * parameter sets (SPS/PPS, plus VPS for H.265). {@code flags}: MirrorNative.FLAG_*.
         * {@code ptsUs} is on the sender's clock, the same clock as the audio.
         */
        void onMirrorFrame(ByteBuffer data, int size, int configSize, long ptsUs, int flags);

        /**
         * Main. The session ended without the TV asking ({@link #disconnect} is not reported).
         * {@code lost}: it went away without a goodbye (show LOST, briefly); otherwise the
         * sender stopped (back to WAITING).
         */
        void onMirrorEnded(boolean lost);

        /** Main. Show this 4-digit PIN full screen. */
        default void onPinRequested(String pin) {
        }

        /** Main. The PIN screen can go (paired, refused or the sender gave up). */
        default void onPinDone() {
        }

        /** Main. A sender was refused by the {@link Gate}. */
        default void onSenderRefused() {
        }

        /** Main. The sender paused (screen locked) or resumed the picture. */
        default void onMirrorPaused(boolean paused) {
        }

        /** Main. The sender's volume as a linear gain (0 = mute), see {@link MirrorAudio#toGain}. */
        default void onMirrorVolume(float gain) {
        }

        /**
         * Protocol thread. Sound starts: an AAC decoder with this csd-0 ({@link MirrorAudio}),
         * 44.1 kHz stereo. Comes before the first {@link #onMirrorAudio}.
         */
        default void onMirrorAudioStarted(int ct, byte[] audioSpecificConfig) {
        }

        /** Protocol thread, hot path. One AAC frame in {@code data[0, size)}, valid during the call. */
        default void onMirrorAudio(ByteBuffer data, int size, long ptsUs) {
        }

        /** Protocol thread. Drop the sound not yet played (the sender seeked or paused). */
        default void onMirrorAudioFlush() {
        }

        /** Main. The services are announced (iPhones can see the TV). */
        default void onAdvertised(boolean ownResponder) {
        }

        /** Main. The receiver is not discoverable: {@code reason} is for the log. */
        default void onReceiverFailed(String reason) {
        }
    }

    /** Decides at once whether a sender may start a session (protocol thread; must be quick). */
    public interface Gate {
        boolean admit(String deviceId, String name, String model);
    }

    /** What to start with. */
    public static final class Config {
        String name = MirrorNames.FALLBACK_NAME;
        int access = MirrorNative.ACCESS_PIN;
        boolean allowTakeover;
        boolean forceOwnResponder;
        MirrorProfile profile;

        /** The name iPhones list (cleaned by {@link MirrorNames#displayName}). */
        public Config name(String value) {
            name = value;
            return this;
        }

        /** MirrorNative.ACCESS_PIN (default) or ACCESS_OPEN. */
        public Config access(int value) {
            access = value;
            return this;
        }

        /** A second sender replaces the current one instead of being told "busy" (default off). */
        public Config allowTakeover(boolean value) {
            allowTakeover = value;
            return this;
        }

        /** Skip NsdManager and announce with the own responder (hidden discovery mode). */
        public Config forceOwnResponder(boolean value) {
            forceOwnResponder = value;
            return this;
        }

        /** From {@link MirrorProfile#detect} (run off the main thread). Required. */
        public Config profile(MirrorProfile value) {
            profile = value;
            return this;
        }
    }

    private final Context appContext;
    private final Listener listener;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "NimovoMirror-io");
        t.setDaemon(true);
        return t;
    });
    private final MirrorSession session = new MirrorSession();
    private final MirrorAdvertiser advertiser;
    private volatile Gate gate;
    private volatile int generation;
    private volatile boolean running;
    private volatile PairedSenders paired;
    private MirrorIdentity identity;
    private Config config;
    private String advertisedName = "";
    private int port;
    /** The newest parameter sets; replaced (rarely) when they change. */
    private volatile byte[] videoConfig;
    /** A copy of the newest key frame (rare: start, rotation, recovery). */
    private volatile KeyFrame keyFrame;
    private volatile boolean mirrorHevc;

    private final Runnable watchdog = new Runnable() {
        @Override
        public void run() {
            if (!running) return;
            MirrorSession.Ended ended = session.checkStale(SystemClock.uptimeMillis());
            if (ended != null) {
                Log.i(TAG, "No sign of the sender for " + MirrorSession.STALE_AFTER_MS + " ms: lost");
                disconnectNative(generation);
                clearVideoCache();
                report(ended);
            }
            main.postDelayed(this, WATCHDOG_EVERY_MS);
        }
    };

    public MirrorReceiver(Context context, Listener listener) {
        this.appContext = context.getApplicationContext();
        this.listener = listener;
        this.advertiser = new MirrorAdvertiser(appContext);
    }

    /** Loads the native library; false when this build or device cannot mirror. */
    public static boolean available() {
        return MirrorNative.load();
    }

    public void setGate(Gate value) {
        gate = value;
    }

    public boolean isRunning() {
        return running;
    }

    /** The TCP port senders connect to (0 when stopped). */
    public int port() {
        return running ? port : 0;
    }

    /** The name iPhones list. */
    public String advertisedName() {
        return advertisedName;
    }

    /**
     * Starts listening and announcing. Main thread. False when the native library is missing or
     * the receiver could not start ({@link Listener#onReceiverFailed} is not called for that).
     */
    public boolean start(Config startConfig) {
        stop();
        if (startConfig == null || startConfig.profile == null) {
            throw new IllegalArgumentException("Config.profile is required");
        }
        if (!available()) {
            Log.w(TAG, "libnimovo_mirror.so is missing: no iPhone mirroring");
            return false;
        }
        try {
            identity = MirrorIdentity.open(new File(appContext.getFilesDir(), "mirror"));
        } catch (IOException error) {
            Log.w(TAG, "No identity directory", error);
            return false;
        }
        paired = new PairedSenders(identity.pairedSendersFile());
        config = startConfig;
        advertisedName = MirrorNames.displayName(startConfig.name);
        MirrorProfile profile = startConfig.profile;
        int gen = ++generation;
        MirrorNative.setCallbacks(new NativeEvents(gen));
        byte[] hardwareAddress = identity.hardwareAddress();
        int result = MirrorNative.start(advertisedName.getBytes(StandardCharsets.UTF_8), hardwareAddress,
                identity.keyFile().getAbsolutePath(), profile.width, profile.height, profile.maxFps,
                startConfig.access, paired.keys(), startConfig.allowTakeover, profile.hevc,
                identity.preferredPort());
        if (result <= 0) {
            Log.w(TAG, "Native receiver did not start: " + result);
            MirrorNative.setCallbacks(null);
            return false;
        }
        port = result;
        identity.savePort(port);
        TxtRecord airplay = TxtRecord.parse(MirrorNative.txtRecord(MirrorNative.SERVICE_AIRPLAY));
        TxtRecord raop = TxtRecord.parse(MirrorNative.txtRecord(MirrorNative.SERVICE_RAOP));
        logProblems("_airplay", airplay.problems());
        logProblems("_raop", raop.problems());
        running = true;
        advertiser.start(advertisedName, hardwareAddress, port, airplay, raop, startConfig.forceOwnResponder,
                new MirrorAdvertiser.Listener() {
                    @Override
                    public void onAdvertised(boolean ownResponder) {
                        if (gen == generation) listener.onAdvertised(ownResponder);
                    }

                    @Override
                    public void onAdvertiseFailed(String reason) {
                        if (gen == generation) listener.onReceiverFailed(reason);
                    }
                });
        main.postDelayed(watchdog, WATCHDOG_EVERY_MS);
        Log.i(TAG, "Receiver '" + advertisedName + "' on port " + port + ", " + profile + ", access "
                + (startConfig.access == MirrorNative.ACCESS_PIN ? "PIN" : "open"));
        return true;
    }

    /**
     * Stops announcing and listening; joins the protocol threads. Main thread. The listener is
     * not called for a session that was on (the app resets its own state).
     */
    public void stop() {
        generation++;
        main.removeCallbacks(watchdog);
        advertiser.stop();
        if (running) {
            running = false;
            MirrorNative.stop();
            Log.i(TAG, "Receiver stopped");
        }
        MirrorNative.setCallbacks(null);
        session.disconnect();
        session.ended(true); // clears the "disconnecting" mark for the next start
        clearVideoCache();
        port = 0;
    }

    /** Restarts with the same config (a setting or the TV name changed). Main thread. */
    public boolean restart(Config changed) {
        return start(changed != null ? changed : config);
    }

    /**
     * Ends the current sender's session from the TV (Back, or another source took the screen);
     * the receiver keeps listening. Not reported to the listener; a PIN on screen is the app's
     * to hide. Main thread.
     */
    public void disconnect() {
        if (!running) return;
        if (session.disconnect() != null) {
            clearVideoCache();
            disconnectNative(generation);
        }
    }

    /**
     * Drops the native session on the io thread, unless the receiver was stopped or restarted
     * in the meantime: a late disconnect must not hit the next server's first session.
     */
    private void disconnectNative(int gen) {
        io.execute(() -> {
            if (gen == generation && running) MirrorNative.disconnect();
        });
    }

    /** True while a sender mirrors. */
    public boolean isMirroring() {
        return session.mirroring();
    }

    /** The codec of the current mirroring session. */
    public boolean isHevc() {
        return mirrorHevc;
    }

    /** The newest parameter sets (Annex B), to prime a decoder that (re)starts; null if none yet. */
    public byte[] latestVideoConfig() {
        byte[] config = videoConfig;
        return config == null ? null : config.clone();
    }

    /**
     * The newest key frame of this session (with its parameter sets in front when the sender
     * sent them together), or null. Senders send key frames rarely and the TV cannot ask for
     * one, so a decoder that starts after the first frames went by feeds this first.
     */
    public KeyFrame latestKeyFrame() {
        return keyFrame;
    }

    /** A copied key frame; {@link #data} must not be changed. */
    public static final class KeyFrame {
        public final byte[] data;
        public final int configSize;
        public final long ptsUs;
        public final int flags;

        KeyFrame(byte[] data, int configSize, long ptsUs, int flags) {
            this.data = data;
            this.configSize = configSize;
            this.ptsUs = ptsUs;
            this.flags = flags;
        }
    }

    /** Announces again after a network change. Main thread. */
    public void reannounce() {
        if (running) advertiser.reannounce();
    }

    /** The senders paired by PIN (empty before the first start). */
    public List<PairedSenders.Sender> pairedSenders() {
        PairedSenders p = paired;
        return p == null ? java.util.Collections.emptyList() : p.list();
    }

    /** Forgets every paired sender; they type a PIN again next time. Main thread. */
    public void forgetPairedSenders() {
        PairedSenders p = paired;
        if (p != null) io.execute(p::clear);
        if (running) MirrorNative.setPairedKeys(new String[0]);
    }

    /** For the stats overlay. */
    public String describe() {
        MirrorProfile profile = config == null ? null : config.profile;
        return (profile == null ? "" : profile.toString())
                + (advertiser.usesOwnResponder() ? " · own mDNS" : "")
                + (session.mirroring() ? (mirrorHevc ? " · H.265" : " · H.264") : "");
    }

    // ---- internals

    private void post(int gen, Runnable action) {
        main.post(() -> {
            if (gen == generation && running) action.run();
        });
    }

    private void clearVideoCache() {
        videoConfig = null;
        keyFrame = null;
    }

    /** Main thread. */
    private void report(MirrorSession.Ended ended) {
        if (ended.pinWasShown) listener.onPinDone();
        if (ended.wasMirroring) listener.onMirrorEnded(ended.lost);
    }

    private static void logProblems(String service, List<String> problems) {
        for (String problem : problems) Log.w(TAG, service + " TXT: " + problem);
    }

    /** Native events, bound to one start (a late callback from an old start is ignored). */
    private final class NativeEvents implements MirrorNative.Callbacks {
        private final int gen;
        /** The compression type SETUP announced; frames of another type are not passed on. */
        private volatile int audioCt;

        NativeEvents(int gen) {
            this.gen = gen;
        }

        private boolean current() {
            return gen == generation;
        }

        @Override
        public void onConnectionOpened() {
            if (current()) session.opened(SystemClock.uptimeMillis());
        }

        @Override
        public void onSessionEnded(boolean toreDown) {
            if (!current()) return;
            MirrorSession.Ended ended = session.ended(toreDown);
            if (ended != null) {
                clearVideoCache();
                Log.i(TAG, "Session ended: " + (toreDown ? "the sender stopped" : ended.lost ? "lost" : "closed"));
                post(gen, () -> report(ended));
            }
        }

        @Override
        public boolean onClientRequest(String deviceId, byte[] nameUtf8, byte[] modelUtf8) {
            Gate g = gate;
            if (g == null || !current()) return true;
            boolean admit;
            try {
                admit = g.admit(deviceId, new String(nameUtf8, StandardCharsets.UTF_8),
                        new String(modelUtf8, StandardCharsets.UTF_8));
            } catch (RuntimeException error) {
                Log.w(TAG, "Gate failed; admitting", error);
                admit = true;
            }
            if (!admit) post(gen, listener::onSenderRefused);
            return admit;
        }

        @Override
        public void onMirrorStarted(boolean hevc, int width, int height) {
            if (!current()) return;
            boolean pinWasShown = session.started(SystemClock.uptimeMillis());
            if (hevc != mirrorHevc) {
                videoConfig = null;
                keyFrame = null;
            }
            mirrorHevc = hevc;
            Log.i(TAG, "Mirroring " + (hevc ? "H.265 " : "H.264 ") + width + "x" + height);
            post(gen, () -> {
                if (pinWasShown) listener.onPinDone();
                listener.onMirrorStarted(width, height, hevc);
            });
        }

        @Override
        public void onMirrorRunning(boolean isRunning) {
            Log.i(TAG, "Mirror stream " + (isRunning ? "running" : "stopped"));
        }

        @Override
        public void onVideo(ByteBuffer data, int size, int configSize, long ptsUs, int flags) {
            if (!current() || !session.mirroring()) return;
            session.activity(SystemClock.uptimeMillis());
            data.clear();
            data.limit(size);
            if (configSize > 0) keepConfig(data, configSize);
            if ((flags & MirrorNative.FLAG_KEY) != 0) {
                byte[] copy = new byte[size];
                data.get(copy, 0, size);
                data.position(0);
                keyFrame = new KeyFrame(copy, configSize, ptsUs, flags);
            }
            listener.onMirrorFrame(data, size, configSize, ptsUs, flags);
        }

        /** Copies the parameter sets only when they changed (rare: start, rotation). */
        private void keepConfig(ByteBuffer data, int configSize) {
            byte[] old = videoConfig;
            if (old != null && old.length == configSize) {
                boolean same = true;
                for (int i = 0; i < configSize && same; i++) same = old[i] == data.get(i);
                if (same) return;
            }
            byte[] fresh = new byte[configSize];
            for (int i = 0; i < configSize; i++) fresh[i] = data.get(i);
            videoConfig = fresh;
        }

        @Override
        public void onVideoPaused(boolean paused) {
            if (current()) post(gen, () -> listener.onMirrorPaused(paused));
        }

        @Override
        public void onAudioFormat(int ct, int samplesPerFrame, boolean usingScreen, boolean isMedia) {
            if (!current()) return;
            audioCt = ct;
            byte[] asc = MirrorAudio.audioSpecificConfig(ct);
            if (asc == null) {
                Log.i(TAG, "Audio type " + ct + " is not played (audio-only streaming)");
                return;
            }
            listener.onMirrorAudioStarted(ct, asc);
        }

        @Override
        public void onAudio(ByteBuffer data, int size, int ct, long ptsUs) {
            if (!current() || ct != audioCt || !MirrorAudio.supported(ct)) return;
            data.clear();
            data.limit(size);
            listener.onMirrorAudio(data, size, ptsUs);
        }

        @Override
        public void onAudioFlush() {
            if (current()) listener.onMirrorAudioFlush();
        }

        @Override
        public void onVolume(float db) {
            if (current()) post(gen, () -> listener.onMirrorVolume(MirrorAudio.toGain(db)));
        }

        @Override
        public void onPinRequested(String pin) {
            if (!current()) return;
            session.pinRequested(SystemClock.uptimeMillis());
            post(gen, () -> listener.onPinRequested(pin));
        }

        @Override
        public void onSenderPaired(String publicKey, String deviceId, byte[] nameUtf8) {
            PairedSenders p = paired;
            if (!current() || p == null) return;
            String name = new String(nameUtf8, StandardCharsets.UTF_8);
            io.execute(() -> {
                if (!p.add(publicKey, deviceId, name)) Log.w(TAG, "Could not remember a paired sender");
            });
        }

        @Override
        public void onFeedback() {
            if (current()) session.activity(SystemClock.uptimeMillis());
        }
    }
}
