// SPDX-License-Identifier: GPL-3.0-only
// Copyright (c) 2026 Apadev
// Derived from CastBay app/.../service/MirroringProfile.kt (HevcSupport.detect) and
// HevcSelfTest.kt (https://github.com/weenas/castbay @ b56aeed, GPL-3.0, (c) CastBay
// contributors), ported to Java. The test picture assets/nimovo_mirror_hevc_selftest.h265 is
// CastBay's app/src/main/assets/hevc_selftest.h265 at the same commit (Main profile, 256x144 IDR).
package com.nimovo.tv.mirror;

import android.content.Context;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaCodecList;
import android.media.MediaFormat;
import android.os.Build;
import android.os.SystemClock;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Finds the hardware H.265 decoders and proves one works by decoding a small test picture with
 * the decoder MediaCodec would pick for mirroring. Blocking (a fraction of a second): call it
 * off the main thread. The result is cached for the process.
 */
public final class HevcProbe {
    private static final String TAG = "NimovoMirror";
    static final String ASSET = "nimovo_mirror_hevc_selftest.h265";
    private static final long TIMEOUT_MS = 3000;
    private static volatile HevcSupport cached;

    private HevcProbe() {}

    /** The TV's H.265 support; runs the probe once per process. */
    public static HevcSupport detect(Context context) {
        HevcSupport result = cached;
        if (result != null) return result;
        synchronized (HevcProbe.class) {
            if (cached == null) cached = probe(context.getApplicationContext());
            return cached;
        }
    }

    private static HevcSupport probe(Context context) {
        List<String> names = new ArrayList<>();
        boolean uhd = false;
        try {
            for (MediaCodecInfo info : new MediaCodecList(MediaCodecList.REGULAR_CODECS).getCodecInfos()) {
                if (info.isEncoder() || !supportsHevc(info) || !isHardware(info)) continue;
                names.add(info.getName());
                try {
                    MediaCodecInfo.VideoCapabilities video =
                            info.getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_HEVC).getVideoCapabilities();
                    if (video != null && video.areSizeAndRateSupported(3840, 2160, 30.0)) uhd = true;
                } catch (RuntimeException ignored) {
                }
            }
        } catch (RuntimeException error) {
            Log.w(TAG, "Could not list the decoders", error);
        }
        if (names.isEmpty()) {
            Log.i(TAG, "No hardware H.265 decoder: offering H.264 only");
            return HevcSupport.NONE;
        }
        boolean passed = selfTest(context);
        HevcSupport support = new HevcSupport(true, uhd, passed, names);
        Log.i(TAG, "H.265: " + support);
        return support;
    }

    private static boolean supportsHevc(MediaCodecInfo info) {
        for (String type : info.getSupportedTypes()) {
            if (type.equalsIgnoreCase(MediaFormat.MIMETYPE_VIDEO_HEVC)) return true;
        }
        return false;
    }

    private static boolean isHardware(MediaCodecInfo info) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) return info.isHardwareAccelerated();
        // Before API 29 there is no flag; Android's own software codecs have these prefixes.
        String name = info.getName().toLowerCase(Locale.ROOT);
        return !name.startsWith("omx.google.") && !name.startsWith("c2.android.");
    }

    /** Decodes the test picture; true when a picture came out within the timeout. */
    static boolean selfTest(Context context) {
        long started = SystemClock.elapsedRealtime();
        MediaCodec codec = null;
        try {
            byte[] unit = readAsset(context);
            MediaFormat format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_HEVC, 256, 144);
            codec = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_HEVC);
            codec.configure(format, null, null, 0);
            codec.start();
            boolean ok = decodes(codec, unit, started + TIMEOUT_MS);
            Log.i(TAG, "H.265 self-test with " + codec.getName() + ": " + (ok ? "a picture came out" : "no picture")
                    + " after " + (SystemClock.elapsedRealtime() - started) + " ms");
            return ok;
        } catch (Exception error) {
            Log.w(TAG, "H.265 self-test failed: " + error);
            return false;
        } finally {
            if (codec != null) {
                try {
                    codec.stop();
                } catch (RuntimeException ignored) {
                }
                codec.release();
            }
        }
    }

    private static byte[] readAsset(Context context) throws IOException {
        try (InputStream in = context.getAssets().open(ASSET)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[4096];
            int read;
            while ((read = in.read(buffer)) > 0) out.write(buffer, 0, read);
            return out.toByteArray();
        }
    }

    /** Queues the unit, then end of stream (so a decoder that holds pictures lets it go), and waits. */
    private static boolean decodes(MediaCodec codec, byte[] unit, long deadline) {
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        boolean unitQueued = false;
        boolean endQueued = false;
        while (SystemClock.elapsedRealtime() < deadline) {
            if (!unitQueued) {
                int index = codec.dequeueInputBuffer(20_000);
                if (index >= 0) {
                    ByteBuffer input = codec.getInputBuffer(index);
                    if (input != null) {
                        input.clear();
                        input.put(unit);
                    }
                    codec.queueInputBuffer(index, 0, unit.length, 0, MediaCodec.BUFFER_FLAG_KEY_FRAME);
                    unitQueued = true;
                }
            } else if (!endQueued) {
                int index = codec.dequeueInputBuffer(20_000);
                if (index >= 0) {
                    codec.queueInputBuffer(index, 0, 0, 33_000, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                    endQueued = true;
                }
            }
            int output = codec.dequeueOutputBuffer(info, 20_000);
            if (output >= 0) {
                boolean picture = info.size > 0;
                codec.releaseOutputBuffer(output, false);
                if (picture) return true;
                if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) return false;
            }
        }
        return false;
    }
}
