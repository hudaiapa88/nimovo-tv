// SPDX-License-Identifier: GPL-3.0-only
// Copyright (c) 2026 Apadev
// toGain() follows CastBay app/.../service/AirPlayVolume.kt (https://github.com/weenas/castbay
// @ b56aeed, GPL-3.0, (c) CastBay contributors), which follows UxPlay's "taper" volume option.
package com.nimovo.tv.mirror;

/**
 * Mirroring audio facts the player needs. Pure Java (unit tested on the JVM).
 *
 * <p>Senders do not send an AudioSpecificConfig; it is fixed by the compression type (ct) in
 * SETUP. Mirroring uses AAC-ELD (ct 8), 44.1 kHz stereo, 480 samples per frame; some senders use
 * AAC-LC (ct 4), 1024 samples. ALAC (ct 2) is audio-only streaming, which this receiver does not
 * decode.
 */
public final class MirrorAudio {
    public static final int SAMPLE_RATE = 44_100;
    public static final int CHANNELS = 2;
    /** The sender's volume slider bottom and its "mute" value, in dB. */
    public static final float MIN_DB = -30f;
    public static final float MUTE_DB = -144f;

    /** AAC-ELD, 44.1 kHz, stereo, 480-sample frames (as UxPlay and RPiPlay configure it). */
    private static final byte[] ELD_CONFIG = {(byte) 0xF8, (byte) 0xE8, 0x50, 0x00};
    /** AAC-LC, 44.1 kHz (index 4), stereo: 00010 0100 0010 000. */
    private static final byte[] LC_CONFIG = {0x12, 0x10};

    private MirrorAudio() {}

    /** True for the compression types this receiver plays (AAC-ELD, AAC-LC). */
    public static boolean supported(int ct) {
        return ct == MirrorNative.AUDIO_CT_AAC_ELD || ct == MirrorNative.AUDIO_CT_AAC_LC;
    }

    /** The decoder's csd-0 for {@code ct}, or null when it is not supported. A new array each call. */
    public static byte[] audioSpecificConfig(int ct) {
        if (ct == MirrorNative.AUDIO_CT_AAC_ELD) return ELD_CONFIG.clone();
        if (ct == MirrorNative.AUDIO_CT_AAC_LC) return LC_CONFIG.clone();
        return null;
    }

    /** Samples per channel in one frame of {@code ct} (0 when unsupported). */
    public static int samplesPerFrame(int ct) {
        if (ct == MirrorNative.AUDIO_CT_AAC_ELD) return 480;
        if (ct == MirrorNative.AUDIO_CT_AAC_LC) return 1024;
        return 0;
    }

    /**
     * The sender's volume (-30..0 dB, -144 mute) as a linear AudioTrack gain. Each halving of
     * the slider costs 10 dB so the slider feels even; the plain dB value is used where it is
     * louder, near the bottom.
     */
    public static float toGain(float db) {
        if (Float.isNaN(db) || db <= MIN_DB) return 0f;
        if (db >= 0f) return 1f;
        double slider = (db - MIN_DB) / -MIN_DB;
        double tapered = 10.0 * Math.log(slider) / Math.log(2.0);
        double gainDb = Math.max(tapered, db);
        return (float) Math.pow(10.0, gainDb / 20.0);
    }
}
