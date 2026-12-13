// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 Apadev
package com.nimovo.tv.mirror;

/**
 * The state of the one sender session, from the native events to what the app is told. Pure
 * Java (unit tested on the JVM); thread-safe (native threads and the main thread both call it).
 *
 * <ul>
 *   <li>A session opens with the sender's first connection; iPhones also open short sessions
 *       just to read GET /info, so nothing is shown until mirroring starts.</li>
 *   <li>It ends when its last connection closes. It ended "lost" only if mirroring had started,
 *       the sender did not tear the stream down and the TV did not disconnect it: the picture
 *       went away without a goodbye (Wi-Fi dropped, the phone froze).</li>
 *   <li>While mirroring, no heartbeat or frame for {@link #STALE_AFTER_MS} means lost too: a
 *       dead TCP connection takes UxPlay 60 s to notice.</li>
 * </ul>
 */
final class MirrorSession {
    /** The sender's heartbeat comes about every 2 s while it mirrors. */
    static final long STALE_AFTER_MS = 8_000;

    enum Phase { IDLE, CONNECTED, MIRRORING }

    /** How a session ended. */
    static final class Ended {
        /** Mirroring had started, so the app showed (or was about to show) the picture. */
        final boolean wasMirroring;
        /** It went away without a goodbye. */
        final boolean lost;
        /** A PIN was on the screen and must be hidden. */
        final boolean pinWasShown;

        Ended(boolean wasMirroring, boolean lost, boolean pinWasShown) {
            this.wasMirroring = wasMirroring;
            this.lost = lost;
            this.pinWasShown = pinWasShown;
        }
    }

    private Phase phase = Phase.IDLE;
    private boolean pinShown;
    private boolean disconnecting;
    private volatile long lastActivityMs;
    /** {@code phase == MIRRORING}, readable without the lock (per-frame check). */
    private volatile boolean mirroring;

    synchronized Phase phase() {
        return phase;
    }

    boolean mirroring() {
        return mirroring;
    }

    /** The sender's first connection opened. */
    synchronized void opened(long nowMs) {
        if (phase == Phase.IDLE) {
            phase = Phase.CONNECTED;
            disconnecting = false;
            pinShown = false;
        }
        lastActivityMs = nowMs;
    }

    /** A PIN is shown for the sender to type. */
    synchronized void pinRequested(long nowMs) {
        if (phase == Phase.IDLE) opened(nowMs);
        pinShown = true;
    }

    /**
     * Mirroring started (or its codec/size changed). Returns true when a PIN was shown, which
     * is done now.
     */
    synchronized boolean started(long nowMs) {
        if (phase == Phase.IDLE) {
            disconnecting = false;
        }
        phase = Phase.MIRRORING;
        mirroring = true;
        lastActivityMs = nowMs;
        boolean pin = pinShown;
        pinShown = false;
        return pin;
    }

    /** A heartbeat or frame arrived (hot path: one volatile write). */
    void activity(long nowMs) {
        lastActivityMs = nowMs;
    }

    /** The TV ends the session itself: its end is not "lost" and is not reported again. */
    synchronized Ended disconnect() {
        if (phase == Phase.IDLE) return null;
        Ended ended = new Ended(phase == Phase.MIRRORING, false, pinShown);
        reset();
        disconnecting = true;
        return ended;
    }

    /** The native receiver says the session ended; null when there was none (already reported). */
    synchronized Ended ended(boolean senderToreDown) {
        if (phase == Phase.IDLE) {
            disconnecting = false;
            return null;
        }
        boolean wasMirroring = phase == Phase.MIRRORING;
        Ended ended = new Ended(wasMirroring, wasMirroring && !senderToreDown && !disconnecting, pinShown);
        reset();
        return ended;
    }

    /** While mirroring with no sign of the sender for {@link #STALE_AFTER_MS}: the session is lost. */
    synchronized Ended checkStale(long nowMs) {
        if (phase != Phase.MIRRORING || nowMs - lastActivityMs <= STALE_AFTER_MS) return null;
        Ended ended = new Ended(true, true, pinShown);
        reset();
        disconnecting = true;
        return ended;
    }

    private void reset() {
        phase = Phase.IDLE;
        mirroring = false;
        pinShown = false;
    }
}
