// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 Apadev
package com.nimovo.tv.mirror;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.Map;

import org.junit.Test;

public class DecoderQuirksTest {
    @Test
    public void softwareAndBrokenDecodersAreBlacklisted() {
        assertTrue(DecoderQuirks.blacklisted("OMX.google.h264.decoder", 30, false));
        assertFalse(DecoderQuirks.blacklisted("OMX.google.h264.decoder", 30, true));
        assertTrue(DecoderQuirks.blacklisted("OMX.ffmpeg.h264.decoder", 28, false));
        assertFalse(DecoderQuirks.blacklisted("OMX.ffmpeg.h264.decoder", 29, false));
        assertTrue(DecoderQuirks.blacklisted("OMX.qcom.video.decoder.hevcswvdec", 30, true));
        assertTrue(DecoderQuirks.blacklisted("OMX.SEC.hevc.sw.dec", 30, false));
        assertFalse(DecoderQuirks.blacklisted("OMX.amlogic.avc.decoder.awesome2", 30, false));
        assertFalse(DecoderQuirks.blacklisted("c2.mtk.hevc.decoder", 33, false));
    }

    @Test
    public void standardLowLatencyNeedsNothingElse() {
        Map<String, Integer> keys = DecoderQuirks.lowLatencyKeys("c2.mtk.avc.decoder", 33, 0, true);
        assertEquals(1, keys.size());
        assertEquals(Integer.valueOf(1), keys.get(DecoderQuirks.KEY_LOW_LATENCY));
    }

    @Test
    public void amlogicGetsItsVendorKeyUntilAttempt4() {
        Map<String, Integer> first = DecoderQuirks.lowLatencyKeys("OMX.amlogic.avc.decoder.awesome2", 28, 0, false);
        assertEquals(Integer.valueOf(1), first.get("low-latency"));
        assertEquals(Integer.valueOf(1), first.get("vdec-lowlatency"));
        assertEquals(Integer.valueOf(0), first.get("priority"));
        assertEquals(Integer.valueOf(1), first.get("vendor.low-latency.enable"));
        Map<String, Integer> third = DecoderQuirks.lowLatencyKeys("OMX.amlogic.avc.decoder.awesome2", 28, 3, false);
        assertEquals(1, third.size());
        assertTrue(third.containsKey("vendor.low-latency.enable"));
        assertTrue(DecoderQuirks.lowLatencyKeys("OMX.amlogic.avc.decoder.awesome2", 28, 4, false).isEmpty());
    }

    @Test
    public void attemptsGetSaferUntilNothingIsSet() {
        String rockchip = "OMX.rk.video_decoder.avc";
        int last = Integer.MAX_VALUE;
        for (int attempt = 0; attempt <= DecoderQuirks.MAX_TRIES; attempt++) {
            int size = DecoderQuirks.lowLatencyKeys(rockchip, 30, attempt, false).size();
            assertTrue(size <= last);
            last = size;
        }
        assertTrue(DecoderQuirks.lowLatencyKeys(rockchip, 30, DecoderQuirks.MAX_TRIES, false).isEmpty());
        assertFalse(DecoderQuirks.lowLatencyKeys(rockchip, 30, 0, false).containsKey("vendor.low-latency.enable"));
    }

    @Test
    public void qtiKeysLastLongest() {
        Map<String, Integer> fourth = DecoderQuirks.lowLatencyKeys("c2.qti.avc.decoder", 31, 4, false);
        assertEquals(1, fourth.size());
        assertTrue(fourth.containsKey("vendor.qti-ext-dec-low-latency.enable"));
        assertTrue(DecoderQuirks.lowLatencyKeys("c2.qti.avc.decoder", 25, 3, false).isEmpty());
    }

    @Test
    public void hisiAndExynosKeys() {
        assertEquals(Integer.valueOf(-1), DecoderQuirks.lowLatencyKeys("OMX.hisi.video.decoder.avc", 28, 0, false)
                .get("vendor.hisi-ext-low-latency-video-dec.video-scene-for-low-latency-rdy"));
        assertTrue(DecoderQuirks.lowLatencyKeys("c2.exynos.h264.decoder", 31, 0, false)
                .containsKey("vendor.rtc-ext-dec-low-latency.enable"));
    }

    @Test
    public void adaptivePlayback() {
        assertFalse(DecoderQuirks.adaptivePlaybackOk("OMX.MTK.VIDEO.DECODER.AVC"));
        assertTrue(DecoderQuirks.adaptivePlaybackOk("c2.mtk.avc.decoder"));
        assertTrue(DecoderQuirks.adaptivePlaybackOk("OMX.amlogic.avc.decoder.awesome2"));
    }
}
