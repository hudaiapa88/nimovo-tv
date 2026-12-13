// SPDX-License-Identifier: GPL-3.0-only
// Copyright (c) 2026 Apadev
// fitLabel/dropLastCodePoint derived from CastBay app/.../service/DeviceName.kt
// (https://github.com/weenas/castbay @ b56aeed, GPL-3.0, (c) CastBay contributors), ported to Java.
package com.nimovo.tv.mirror;

import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Random;
import java.util.regex.Pattern;

/**
 * Names and ids the receiver advertises. Pure Java (unit tested on the JVM).
 *
 * <p>The name senders list is the TV's own name ("Nimovo TV Salon"). It is one DNS label, so it
 * must fit 63 UTF-8 bytes; the {@code _raop._tcp} instance puts "<12 hex digits>@" in front of
 * it, so the name itself is kept to {@link #MAX_NAME_BYTES}. Protocol trademarks never reach a
 * name we advertise (ADR-062): the word is stripped whatever the owner typed.
 */
public final class MirrorNames {
    /** One DNS label (RFC 1035 §2.3.4). */
    public static final int MAX_LABEL_BYTES = 63;
    /** "<12 hex>@" in front of the name in the {@code _raop._tcp} instance. */
    public static final int RAOP_PREFIX_BYTES = 13;
    public static final int MAX_NAME_BYTES = MAX_LABEL_BYTES - RAOP_PREFIX_BYTES;
    /** Used when nothing usable is left of the name. */
    public static final String FALLBACK_NAME = "Nimovo TV";

    private static final Pattern TRADEMARK = Pattern.compile("(?i)air\\s*-?\\s*play");
    private static final Pattern CONTROL = Pattern.compile("[\\p{Cntrl}\\p{Zl}\\p{Zp}]");
    private static final Pattern SPACES = Pattern.compile("\\s+");
    /** Left over when a trademark is cut out of "Salon (AirPlay)" or "TV - AirPlay". */
    private static final Pattern EMPTY_BRACKETS = Pattern.compile("\\(\\s*\\)|\\[\\s*]");
    private static final Pattern EDGE_PUNCTUATION = Pattern.compile("^[\\s\\-–—:·|,]+|[\\s\\-–—:·|,]+$");

    private MirrorNames() {}

    /**
     * The name to advertise: control characters and the protocol trademark removed, spaces
     * collapsed, cut (whole code points) to {@link #MAX_NAME_BYTES} UTF-8 bytes; the fallback
     * name when nothing is left.
     */
    public static String displayName(String raw) {
        String name = raw == null ? "" : raw;
        name = CONTROL.matcher(name).replaceAll(" ");
        name = TRADEMARK.matcher(name).replaceAll(" ");
        name = EMPTY_BRACKETS.matcher(name).replaceAll(" ");
        name = SPACES.matcher(name).replaceAll(" ").trim();
        name = EDGE_PUNCTUATION.matcher(name).replaceAll("");
        name = fitBytes(name, MAX_NAME_BYTES);
        return name.isEmpty() ? FALLBACK_NAME : name;
    }

    /** {@code text} cut at whole code points to at most {@code maxBytes} UTF-8 bytes, trimmed. */
    public static String fitBytes(String text, int maxBytes) {
        String fitted = text;
        while (utf8Length(fitted) > Math.max(0, maxBytes)) {
            fitted = fitted.substring(0, fitted.offsetByCodePoints(fitted.length(), -1));
        }
        return fitted.trim();
    }

    public static int utf8Length(String text) {
        return text.getBytes(StandardCharsets.UTF_8).length;
    }

    /** The {@code _raop._tcp} instance name: "<12 uppercase hex>@<name>". */
    public static String raopInstance(byte[] hardwareAddress, String name) {
        return hex(hardwareAddress, "") + "@" + name;
    }

    /** "02:AB:CD:EF:01:23", as senders see the device id. */
    public static String deviceIdText(byte[] hardwareAddress) {
        return hex(hardwareAddress, ":");
    }

    /** The host label of the own mDNS responder: "nimovo-" and the last 6 hex digits. */
    public static String hostLabel(byte[] hardwareAddress) {
        String all = hex(hardwareAddress, "").toLowerCase(Locale.ROOT);
        return "nimovo-" + all.substring(Math.max(0, all.length() - 6));
    }

    /** A random unicast, locally administered 6-byte address (bit 1 set, bit 0 clear). */
    public static byte[] newHardwareAddress(Random random) {
        byte[] address = new byte[6];
        random.nextBytes(address);
        address[0] = (byte) ((address[0] & 0xFC) | 0x02);
        return address;
    }

    /** Parses "02:AB:CD:EF:01:23"; null unless it is a valid locally administered address. */
    public static byte[] parseHardwareAddress(String text) {
        if (text == null) return null;
        String[] parts = text.trim().split(":");
        if (parts.length != 6) return null;
        byte[] address = new byte[6];
        for (int i = 0; i < 6; i++) {
            if (parts[i].length() != 2) return null;
            try {
                address[i] = (byte) Integer.parseInt(parts[i], 16);
            } catch (NumberFormatException e) {
                return null;
            }
        }
        if ((address[0] & 0x03) != 0x02) return null;
        return address;
    }

    private static String hex(byte[] bytes, String separator) {
        StringBuilder out = new StringBuilder(bytes.length * 3);
        for (int i = 0; i < bytes.length; i++) {
            if (i > 0) out.append(separator);
            out.append(String.format(Locale.ROOT, "%02X", bytes[i] & 0xFF));
        }
        return out.toString();
    }
}
