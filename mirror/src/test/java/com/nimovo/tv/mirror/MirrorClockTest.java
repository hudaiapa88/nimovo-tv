// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 Apadev
package com.nimovo.tv.mirror;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class MirrorClockTest {
    private static final long SENDER_START = 5_000_000_000L; // sender clock is unrelated to ours
    private static final long LOCAL_START = 123_000_000L;

    @Test
    public void steadyStreamIsOnTime() {
        MirrorClock clock = new MirrorClock();
        for (int i = 0; i < 100; i++) {
            long pts = SENDER_START + i * 10_000L;
            assertEquals(0, clock.lateUs(pts, LOCAL_START + i * 10_000L));
        }
    }

    @Test
    public void aDelayedPacketShowsItsDelay() {
        MirrorClock clock = new MirrorClock();
        clock.lateUs(SENDER_START, LOCAL_START);
        clock.lateUs(SENDER_START + 10_000, LOCAL_START + 10_000);
        assertEquals(80_000, clock.lateUs(SENDER_START + 20_000, LOCAL_START + 100_000));
        assertEquals(0, clock.lateUs(SENDER_START + 30_000, LOCAL_START + 30_000));
    }

    @Test
    public void aFasterPacketBecomesTheNewBaseline() {
        MirrorClock clock = new MirrorClock();
        clock.lateUs(SENDER_START, LOCAL_START + 50_000);   // first one was 50 ms slow
        assertEquals(0, clock.lateUs(SENDER_START + 10_000, LOCAL_START + 10_000));
        assertEquals(50_000, clock.lateUs(SENDER_START + 20_000, LOCAL_START + 70_000));
    }

    @Test
    public void growingDelayIsSeen() {
        // a queue that keeps growing (the drift the player must stop by dropping)
        MirrorClock clock = new MirrorClock();
        long late = 0;
        for (int i = 0; i < 400; i++) {
            long pts = SENDER_START + i * 10_000L;
            late = clock.lateUs(pts, LOCAL_START + i * 10_000L + i * 500L);
        }
        assertEquals(399 * 500L, late); // 4 s in: still measured against the first packets
    }

    @Test
    public void aClockStepIsForgottenWithinOneWindow() {
        MirrorClock clock = new MirrorClock();
        clock.lateUs(SENDER_START, LOCAL_START);
        // the sender's clock jumps back by 1 s: everything now looks 1 s late
        long local = LOCAL_START;
        long late = 0;
        for (int i = 1; i <= 120; i++) {
            local += 100_000;
            late = clock.lateUs(SENDER_START - 1_000_000 + i * 100_000L, local);
        }
        assertEquals(0, late); // 12 s later the old baseline is gone
    }

    @Test
    public void resetForgets() {
        MirrorClock clock = new MirrorClock();
        clock.lateUs(SENDER_START, LOCAL_START);
        clock.reset();
        assertEquals(0, clock.lateUs(SENDER_START, LOCAL_START + 500_000));
    }
}
