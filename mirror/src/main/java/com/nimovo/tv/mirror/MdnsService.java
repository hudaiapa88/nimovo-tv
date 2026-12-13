// SPDX-License-Identifier: GPL-3.0-only
// Copyright (c) 2026 Apadev
// Derived from CastBay app/.../service/MdnsZone.kt (data class MdnsService)
// (https://github.com/weenas/castbay @ b56aeed, GPL-3.0, (c) CastBay contributors), ported to Java.
package com.nimovo.tv.mirror;

/** One DNS-SD service to announce: an instance of a type ("_airplay._tcp") on a port. */
public final class MdnsService {
    /** "_airplay._tcp" (no trailing dot, no ".local"). */
    public final String type;
    /** The instance label, e.g. "Nimovo TV Salon". */
    public final String instance;
    public final int port;
    public final TxtRecord txt;

    public MdnsService(String type, String instance, int port, TxtRecord txt) {
        this.type = type;
        this.instance = instance;
        this.port = port;
        this.txt = txt;
    }

    /** "Nimovo TV Salon._airplay._tcp.local". */
    public String fullName() {
        return instance + "." + type + ".local";
    }
}
