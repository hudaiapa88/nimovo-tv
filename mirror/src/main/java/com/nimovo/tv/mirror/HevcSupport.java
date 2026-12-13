// SPDX-License-Identifier: GPL-3.0-only
// Copyright (c) 2026 Apadev
// Derived from CastBay app/.../service/MirroringProfile.kt (data class HevcSupport)
// (https://github.com/weenas/castbay @ b56aeed, GPL-3.0, (c) CastBay contributors), ported to Java.
package com.nimovo.tv.mirror;

import java.util.Collections;
import java.util.List;

/** The TV's H.265 decoding ability, as far as mirroring needs it ({@link HevcProbe} measures it). */
public final class HevcSupport {
    public static final HevcSupport NONE = new HevcSupport(false, false, false, Collections.emptyList());

    /** A hardware H.265 decoder is listed; software ones cannot keep up with live mirroring. */
    public final boolean hardware;
    /** That decoder says it handles 3840x2160 at 30 fps. */
    public final boolean uhd;
    /** It decoded the bundled test picture (some TVs list a decoder that then gives none). */
    public final boolean selfTestPassed;
    /** The hardware H.265 decoders found, for the log. */
    public final List<String> decoders;

    public HevcSupport(boolean hardware, boolean uhd, boolean selfTestPassed, List<String> decoders) {
        this.hardware = hardware;
        this.uhd = uhd;
        this.selfTestPassed = selfTestPassed;
        this.decoders = Collections.unmodifiableList(decoders);
    }

    /** H.265 may be offered to senders (feature bit 42). */
    public boolean usable() {
        return hardware && selfTestPassed;
    }

    @Override
    public String toString() {
        return "HevcSupport{hardware=" + hardware + ", uhd=" + uhd + ", selfTest=" + selfTestPassed
                + ", decoders=" + decoders + "}";
    }
}
