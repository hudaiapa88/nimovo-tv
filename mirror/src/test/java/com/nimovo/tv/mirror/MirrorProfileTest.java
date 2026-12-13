// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 Apadev
package com.nimovo.tv.mirror;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.Collections;

import org.junit.Test;

public class MirrorProfileTest {
    private static final HevcSupport WORKING_4K =
            new HevcSupport(true, true, true, Collections.singletonList("c2.vendor.hevc.decoder"));
    private static final HevcSupport WORKING_1080 =
            new HevcSupport(true, false, true, Collections.singletonList("OMX.vendor.hevc"));
    private static final HevcSupport LISTED_BUT_BROKEN =
            new HevcSupport(true, true, false, Collections.singletonList("OMX.broken.hevc"));

    @Test
    public void noHevcMeansH264At1080p() {
        MirrorProfile p = MirrorProfile.decide(HevcSupport.NONE, 1920, 1080, 60f, false);
        assertFalse(p.hevc);
        assertEquals(1920, p.width);
        assertEquals(1080, p.height);
        assertEquals(60, p.maxFps);
        assertFalse(MirrorProfile.decide(null, 1920, 1080, 60f, false).hevc);
    }

    @Test
    public void workingHardwareHevcIsOfferedEvenAt1080p() {
        // iOS 27 needs feature bit 42 whatever the size (UxPlay #535).
        assertTrue(MirrorProfile.decide(WORKING_1080, 1920, 1080, 60f, false).hevc);
        assertTrue(MirrorProfile.decide(WORKING_4K, 1280, 720, 60f, false).hevc);
    }

    @Test
    public void aDecoderThatFailedTheSelfTestIsNotOffered() {
        assertFalse(MirrorProfile.decide(LISTED_BUT_BROKEN, 3840, 2160, 60f, true).hevc);
        assertEquals(1920, MirrorProfile.decide(LISTED_BUT_BROKEN, 3840, 2160, 60f, true).width);
    }

    @Test
    public void a4kPanelIsCappedTo1080pUnless4kIsAllowedAndPossible() {
        MirrorProfile capped = MirrorProfile.decide(WORKING_4K, 3840, 2160, 60f, false);
        assertEquals(1920, capped.width);
        assertEquals(1080, capped.height);
        MirrorProfile uhd = MirrorProfile.decide(WORKING_4K, 3840, 2160, 60f, true);
        assertEquals(3840, uhd.width);
        assertEquals(2160, uhd.height);
        assertTrue(uhd.hevc);
        // decoder cannot do 4K30
        assertEquals(1080, MirrorProfile.decide(WORKING_1080, 3840, 2160, 60f, true).height);
        // panel is not 4K
        assertEquals(1080, MirrorProfile.decide(WORKING_4K, 1920, 1080, 60f, true).height);
    }

    @Test
    public void smallerPanelsKeepTheirSize() {
        MirrorProfile hd = MirrorProfile.decide(HevcSupport.NONE, 1280, 720, 60f, false);
        assertEquals(1280, hd.width);
        assertEquals(720, hd.height);
        MirrorProfile odd = MirrorProfile.decide(HevcSupport.NONE, 1366, 767, 60f, false);
        assertEquals(1366, odd.width);
        assertEquals(766, odd.height);
    }

    @Test
    public void portraitReportIsTurnedLandscape() {
        MirrorProfile p = MirrorProfile.decide(HevcSupport.NONE, 1080, 1920, 60f, false);
        assertEquals(1920, p.width);
        assertEquals(1080, p.height);
    }

    @Test
    public void widerPanelsAreScaledToFit1080p() {
        MirrorProfile cinema = MirrorProfile.decide(WORKING_4K, 4096, 2160, 24f, false);
        assertEquals(1920, cinema.width);
        assertEquals(1012, cinema.height);
        MirrorProfile ultrawide = MirrorProfile.decide(HevcSupport.NONE, 3440, 1440, 60f, false);
        assertEquals(1920, ultrawide.width);
        assertEquals(802, ultrawide.height);
        assertEquals(0, ultrawide.width % 2);
    }

    @Test
    public void unknownPanelFallsBackTo1080p60() {
        MirrorProfile p = MirrorProfile.decide(HevcSupport.NONE, 0, 0, 0f, false);
        assertEquals(1920, p.width);
        assertEquals(1080, p.height);
        assertEquals(60, p.maxFps);
    }

    @Test
    public void frameRateFollowsThePanelWithin30To60() {
        assertEquals(60, MirrorProfile.decide(HevcSupport.NONE, 1920, 1080, 59.94f, false).maxFps);
        assertEquals(50, MirrorProfile.decide(HevcSupport.NONE, 1920, 1080, 50f, false).maxFps);
        assertEquals(60, MirrorProfile.decide(HevcSupport.NONE, 1920, 1080, 120f, false).maxFps);
        assertEquals(30, MirrorProfile.decide(HevcSupport.NONE, 1920, 1080, 24f, false).maxFps);
        assertEquals(30, MirrorProfile.decide(HevcSupport.NONE, 1920, 1080, 29.97f, false).maxFps);
    }

    @Test
    public void withoutHevcDropsH265And4k() {
        MirrorProfile uhd = MirrorProfile.decide(WORKING_4K, 3840, 2160, 60f, true);
        MirrorProfile plain = uhd.withoutHevc();
        assertFalse(plain.hevc);
        assertEquals(1920, plain.width);
        assertEquals(1080, plain.height);
        MirrorProfile h264 = MirrorProfile.decide(HevcSupport.NONE, 1280, 720, 50f, false);
        assertTrue(h264 == h264.withoutHevc());
    }

    @Test
    public void describesItself() {
        assertEquals("H.265 offered · 1920x1080 · 60 fps",
                MirrorProfile.decide(WORKING_4K, 3840, 2160, 60f, false).toString());
        assertEquals("H.264 only · 1280x720 · 50 fps",
                MirrorProfile.decide(HevcSupport.NONE, 1280, 720, 50f, false).toString());
    }
}
