// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 Apadev
package com.nimovo.tv.mirror;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class MirrorSessionTest {
    @Test
    public void infoProbeEndsWithoutBeingReported() {
        MirrorSession s = new MirrorSession();
        s.opened(0);
        assertEquals(MirrorSession.Phase.CONNECTED, s.phase());
        MirrorSession.Ended e = s.ended(false);
        assertNotNull(e);
        assertFalse(e.wasMirroring);
        assertFalse(e.lost);
        assertEquals(MirrorSession.Phase.IDLE, s.phase());
    }

    @Test
    public void senderStoppingIsNotLost() {
        MirrorSession s = new MirrorSession();
        s.opened(0);
        assertFalse(s.started(10));
        assertTrue(s.mirroring());
        MirrorSession.Ended e = s.ended(true);
        assertTrue(e.wasMirroring);
        assertFalse(e.lost);
        assertFalse(s.mirroring());
    }

    @Test
    public void connectionGoneWithoutTeardownIsLost() {
        MirrorSession s = new MirrorSession();
        s.opened(0);
        s.started(10);
        MirrorSession.Ended e = s.ended(false);
        assertTrue(e.wasMirroring);
        assertTrue(e.lost);
    }

    @Test
    public void endIsReportedOnce() {
        MirrorSession s = new MirrorSession();
        s.opened(0);
        s.started(0);
        assertNotNull(s.ended(false));
        assertNull(s.ended(false)); // conn_reset then conn_destroy
    }

    @Test
    public void tvDisconnectIsNeitherLostNorReportedAgain() {
        MirrorSession s = new MirrorSession();
        s.opened(0);
        s.started(0);
        MirrorSession.Ended e = s.disconnect();
        assertTrue(e.wasMirroring);
        assertFalse(e.lost);
        assertNull(s.ended(false));
        // the next sender starts clean
        s.opened(100);
        s.started(100);
        assertTrue(s.ended(false).lost);
    }

    @Test
    public void disconnectWhenIdleDoesNothing() {
        assertNull(new MirrorSession().disconnect());
    }

    @Test
    public void silenceWhileMirroringIsLost() {
        MirrorSession s = new MirrorSession();
        s.opened(0);
        s.started(1_000);
        s.activity(3_000);
        assertNull(s.checkStale(3_000 + MirrorSession.STALE_AFTER_MS));
        MirrorSession.Ended e = s.checkStale(3_001 + MirrorSession.STALE_AFTER_MS);
        assertNotNull(e);
        assertTrue(e.lost);
        assertFalse(s.mirroring());
        assertNull(s.ended(false)); // the native end that follows is not reported again
    }

    @Test
    public void silenceBeforeMirroringIsNotLost() {
        MirrorSession s = new MirrorSession();
        s.opened(0);
        s.pinRequested(0);
        assertNull(s.checkStale(60_000)); // typing a PIN takes time
    }

    @Test
    public void pinIsDoneWhenMirroringStarts() {
        MirrorSession s = new MirrorSession();
        s.opened(0);
        s.pinRequested(0);
        assertTrue(s.started(0));
        assertFalse(s.started(5)); // a later codec/size change
    }

    @Test
    public void pinIsDoneWhenTheSenderGivesUp() {
        MirrorSession s = new MirrorSession();
        s.pinRequested(0);
        MirrorSession.Ended e = s.ended(false);
        assertTrue(e.pinWasShown);
        assertFalse(e.wasMirroring);
    }
}
