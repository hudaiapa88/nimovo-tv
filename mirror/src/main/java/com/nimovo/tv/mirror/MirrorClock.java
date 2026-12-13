// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 Apadev
package com.nimovo.tv.mirror;

/**
 * How late a mirrored frame or audio packet arrives, without a shared clock. Timestamps are on
 * the sender's clock; the smallest (arrival − timestamp) seen recently is taken as "on time"
 * (the fastest packet had the least network delay), and lateness is measured from it. This is
 * what the player needs to keep sound from drifting behind (drop what is later than its bound)
 * and what the stats overlay shows. Pure Java (unit tested on the JVM); one instance per stream
 * per session; not thread-safe (call it from the one thread that feeds that stream).
 *
 * <p>The baseline is the minimum over the last {@link #WINDOW_US}, kept as two half-windows so a
 * sender clock step (rare) is forgotten within one window instead of never.
 */
public final class MirrorClock {
    /** The baseline follows the sender's clock over this long. */
    public static final long WINDOW_US = 10_000_000L;

    private long currentStartUs = Long.MIN_VALUE;
    private long currentMin = Long.MAX_VALUE;
    private long previousMin = Long.MAX_VALUE;

    /**
     * Notes one arrival and returns how late it is, in microseconds (0 = as early as the best
     * recent one; never negative).
     *
     * @param ptsUs     the sender's timestamp
     * @param arrivalUs the local monotonic time it arrived (e.g. elapsedRealtimeNanos / 1000)
     */
    public long lateUs(long ptsUs, long arrivalUs) {
        long offset = arrivalUs - ptsUs;
        if (currentStartUs == Long.MIN_VALUE || arrivalUs - currentStartUs >= WINDOW_US / 2) {
            previousMin = currentStartUs == Long.MIN_VALUE ? Long.MAX_VALUE : currentMin;
            currentMin = Long.MAX_VALUE;
            currentStartUs = arrivalUs;
        }
        if (offset < currentMin) currentMin = offset;
        long baseline = Math.min(currentMin, previousMin);
        return Math.max(0, offset - baseline);
    }

    /** Forgets the baseline (new session, or the sender flushed). */
    public void reset() {
        currentStartUs = Long.MIN_VALUE;
        currentMin = Long.MAX_VALUE;
        previousMin = Long.MAX_VALUE;
    }
}
