// SPDX-License-Identifier: GPL-3.0-only
// Copyright (c) 2026 Apadev
// The decision follows CastBay app/.../service/MirroringProfile.kt (https://github.com/weenas/castbay
// @ b56aeed, GPL-3.0, (c) CastBay contributors), changed for ADR-062: H.265 is offered whenever a
// working hardware decoder exists (iOS 27 needs feature bit 42, UxPlay #535), not only with 4K.
package com.nimovo.tv.mirror;

import android.content.Context;
import android.hardware.display.DisplayManager;
import android.view.Display;

/**
 * What the receiver offers senders: whether H.265 may be used (feature bit 42) and the display
 * size and frame rate reported in GET /info, which senders encode to.
 *
 * <ul>
 *   <li>H.265: only with a hardware decoder that passed the self-test ({@link HevcSupport#usable}).
 *       iOS 27 senders need bit 42 (UxPlay #535); the native side refuses H.265 when it was not
 *       offered rather than show a black screen.</li>
 *   <li>Size: the panel in landscape, scaled down to fit 1920x1080 (lower latency on TV chips);
 *       3840x2160 only when asked for ({@code allowUhd}), H.265 is usable, the decoder does
 *       4K30 and the panel is 4K.</li>
 *   <li>Frame rate: the panel's refresh rate, 30 to 60; 60 when unknown.</li>
 * </ul>
 * {@link #decide} is pure (unit tested on the JVM); {@link #detect} reads the device.
 */
public final class MirrorProfile {
    public static final int FHD_WIDTH = 1920;
    public static final int FHD_HEIGHT = 1080;
    public static final int UHD_WIDTH = 3840;
    public static final int UHD_HEIGHT = 2160;
    public static final int MIN_FPS = 30;
    public static final int MAX_FPS = 60;

    public final boolean hevc;
    public final int width;
    public final int height;
    public final int maxFps;
    public final HevcSupport hevcSupport;

    private MirrorProfile(boolean hevc, int width, int height, int maxFps, HevcSupport hevcSupport) {
        this.hevc = hevc;
        this.width = width;
        this.height = height;
        this.maxFps = maxFps;
        this.hevcSupport = hevcSupport;
    }

    /**
     * @param panelWidth  the panel's largest mode (0 when unknown), either orientation
     * @param panelHeight likewise
     * @param refreshHz   the current mode's refresh rate (0 when unknown)
     * @param allowUhd    the owner allowed 4K mirroring (off by default: latency on cheap chips)
     */
    public static MirrorProfile decide(HevcSupport hevc, int panelWidth, int panelHeight, float refreshHz,
            boolean allowUhd) {
        HevcSupport support = hevc == null ? HevcSupport.NONE : hevc;
        boolean offerHevc = support.usable();
        int w = Math.max(panelWidth, panelHeight);
        int h = Math.min(panelWidth, panelHeight);
        int width;
        int height;
        if (w <= 0 || h <= 0) {
            width = FHD_WIDTH;
            height = FHD_HEIGHT;
        } else if (allowUhd && offerHevc && support.uhd && w >= UHD_WIDTH && h >= UHD_HEIGHT) {
            width = UHD_WIDTH;
            height = UHD_HEIGHT;
        } else if (w <= FHD_WIDTH && h <= FHD_HEIGHT) {
            width = even(w);
            height = even(h);
        } else {
            // Integer math, so the limiting side lands exactly on 1920 or 1080.
            if ((long) w * FHD_HEIGHT >= (long) h * FHD_WIDTH) {
                width = FHD_WIDTH;
                height = even((int) ((long) h * FHD_WIDTH / w));
            } else {
                width = even((int) ((long) w * FHD_HEIGHT / h));
                height = FHD_HEIGHT;
            }
        }
        int fps = refreshHz <= 0 ? MAX_FPS : Math.round(refreshHz);
        fps = Math.max(MIN_FPS, Math.min(MAX_FPS, fps));
        return new MirrorProfile(offerHevc, width, height, fps, support);
    }

    /**
     * Probes H.265 ({@link HevcProbe}, blocking: call off the main thread) and reads the default
     * display's largest mode and current refresh rate.
     */
    public static MirrorProfile detect(Context context, boolean allowUhd) {
        HevcSupport hevc = HevcProbe.detect(context);
        int panelWidth = 0;
        int panelHeight = 0;
        float refresh = 0;
        DisplayManager displays = (DisplayManager) context.getSystemService(Context.DISPLAY_SERVICE);
        Display display = displays == null ? null : displays.getDisplay(Display.DEFAULT_DISPLAY);
        if (display != null) {
            Display.Mode current = display.getMode();
            refresh = current.getRefreshRate();
            panelWidth = current.getPhysicalWidth();
            panelHeight = current.getPhysicalHeight();
            for (Display.Mode mode : display.getSupportedModes()) {
                // The UI mode is often 1080p on a 4K panel; the largest mode is the panel.
                if ((long) mode.getPhysicalWidth() * mode.getPhysicalHeight() > (long) panelWidth * panelHeight) {
                    panelWidth = mode.getPhysicalWidth();
                    panelHeight = mode.getPhysicalHeight();
                }
            }
        }
        return decide(hevc, panelWidth, panelHeight, refresh, allowUhd);
    }

    /**
     * This profile with H.265 not offered (and at most 1080p): for a TV whose decoder passed
     * the self-test but failed a real H.265 session.
     */
    public MirrorProfile withoutHevc() {
        if (!hevc) return this;
        int w = width;
        int h = height;
        if (h > FHD_HEIGHT) {
            w = FHD_WIDTH;
            h = FHD_HEIGHT;
        }
        return new MirrorProfile(false, w, h, maxFps, hevcSupport);
    }

    private static int even(int value) {
        return value & ~1;
    }

    /** For logs and the stats overlay, e.g. "H.265 offered · 1920x1080 · 60 fps". */
    @Override
    public String toString() {
        return (hevc ? "H.265 offered" : "H.264 only") + " · " + width + "x" + height + " · " + maxFps + " fps";
    }
}
