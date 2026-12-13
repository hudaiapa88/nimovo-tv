// SPDX-License-Identifier: GPL-3.0-only
// Copyright (c) 2026 Apadev
// Tables and the order of the low-latency options derived from jqssun/android-airplay-server
// app/src/main/kotlin/io/github/jqssun/airplay/renderer/DecoderSelector.kt
// (https://github.com/jqssun/android-airplay-server @ a46cca0, GPL-3.0), itself derived from
// moonlight-android MediaCodecHelper (GPL-3.0, (c) Moonlight Game Streaming Project). Ported to
// Java; the GL-renderer probes (Adreno/PowerVR) are left out (TV chips do not need them, and
// they need an EGL context).
package com.nimovo.tv.mirror;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Decoder chip workarounds for live video on TV boxes, as plain data so the app's
 * VideoDecoder can apply them and the JVM can test them:
 * <ul>
 *   <li>{@link #blacklisted}: decoders never used for live video (software, or known broken).</li>
 *   <li>{@link #lowLatencyKeys}: the MediaFormat integer keys for configure attempt
 *       {@code tryNum}, most to least risky. Attempt 0 sets everything; when configure() throws
 *       (Rockchip refuses unknown keys, CastBay #356) the decoder is recreated and configured
 *       with the next attempt's keys, down to an empty map (plain configure).</li>
 *   <li>{@link #adaptivePlaybackOk}: decoders whose adaptive playback breaks on a new SPS.</li>
 * </ul>
 */
public final class DecoderQuirks {
    /** Attempts that set keys; attempt {@code MAX_TRIES} and later set none. */
    public static final int MAX_TRIES = 5;

    public static final String KEY_LOW_LATENCY = "low-latency";
    public static final String KEY_PRIORITY = "priority";

    private static final String[] QTI = {"omx.qcom", "c2.qti"};
    private static final String[] NO_ADAPTIVE = {"omx.intel", "omx.mtk"};
    private static final String[][] VENDOR_PREFIXES = {
        {"omx.hisi", "c2.hisi"},
        {"omx.exynos", "c2.exynos"},
        {"omx.amlogic", "c2.amlogic"},
    };
    private static final Map<String, Integer> HISI = map(
            "vendor.hisi-ext-low-latency-video-dec.video-scene-for-low-latency-req", 1,
            "vendor.hisi-ext-low-latency-video-dec.video-scene-for-low-latency-rdy", -1);
    private static final Map<String, Integer> EXYNOS = map("vendor.rtc-ext-dec-low-latency.enable", 1);
    private static final Map<String, Integer> AMLOGIC = map("vendor.low-latency.enable", 1);

    private DecoderQuirks() {}

    /**
     * @param name     MediaCodecInfo.getName()
     * @param sdk      Build.VERSION.SDK_INT
     * @param emulator Build.HARDWARE is "ranchu" or "cheets" (software decoders are all it has)
     */
    public static boolean blacklisted(String name, int sdk, boolean emulator) {
        String n = name.toLowerCase(Locale.ROOT);
        if (!emulator) {
            if (n.startsWith("omx.google") || n.startsWith("avcdecoder")) return true;
            if (sdk < 29 && n.startsWith("omx.ffmpeg")) return true;
        }
        // software H.265 decoders that crash on live streams
        return n.startsWith("omx.qcom.video.decoder.hevcswvdec") || n.startsWith("omx.sec.hevc.sw.dec");
    }

    /** False for decoders whose adaptive playback misbehaves (set no max-width/height for them). */
    public static boolean adaptivePlaybackOk(String name) {
        return !startsWithAny(name, NO_ADAPTIVE);
    }

    /**
     * The integer keys for configure attempt {@code tryNum} (0 first). Empty when nothing is
     * left to try.
     *
     * @param standardLowLatency the decoder reports FEATURE_LowLatency (API 30+); then attempt 0
     *                           sets only the standard key
     */
    public static Map<String, Integer> lowLatencyKeys(String name, int sdk, int tryNum, boolean standardLowLatency) {
        Map<String, Integer> keys = new LinkedHashMap<>();
        if (tryNum < 1) {
            keys.put(KEY_LOW_LATENCY, 1);
            if (standardLowLatency) return keys;
        }
        if (tryNum < 2) keys.put("vdec-lowlatency", 1);
        if (tryNum < 3) keys.put(KEY_PRIORITY, 0);
        if (sdk >= 26) {
            if (startsWithAny(name, QTI)) {
                if (tryNum < 4) keys.put("vendor.qti-ext-dec-picture-order.enable", 1);
                if (tryNum < 5) keys.put("vendor.qti-ext-dec-low-latency.enable", 1);
            } else if (tryNum < 4) {
                Map<String, Integer> vendor = vendorKeys(name);
                if (vendor != null) keys.putAll(vendor);
            }
        }
        return keys;
    }

    private static Map<String, Integer> vendorKeys(String name) {
        if (startsWithAny(name, VENDOR_PREFIXES[0])) return HISI;
        if (startsWithAny(name, VENDOR_PREFIXES[1])) return EXYNOS;
        if (startsWithAny(name, VENDOR_PREFIXES[2])) return AMLOGIC;
        return null;
    }

    private static boolean startsWithAny(String name, String[] prefixes) {
        String n = name.toLowerCase(Locale.ROOT);
        for (String prefix : prefixes) {
            if (n.startsWith(prefix)) return true;
        }
        return false;
    }

    private static Map<String, Integer> map(Object... pairs) {
        Map<String, Integer> m = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) m.put((String) pairs[i], (Integer) pairs[i + 1]);
        return Collections.unmodifiableMap(m);
    }
}
