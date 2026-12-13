// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 Apadev
package com.nimovo.tv.mirror;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A DNS-SD TXT record as an ordered key/value map. The native receiver builds the records (so
 * what senders discover matches GET /info and the handshake) and hands them over as "key=value"
 * strings ({@link MirrorNative#txtRecord}); this class turns them into NsdServiceInfo attributes
 * and into wire format for the own responder. Pure Java (unit tested on the JVM).
 */
public final class TxtRecord {
    /** One TXT entry is one length byte plus at most 255 bytes (RFC 6763 §6.1). */
    public static final int MAX_ENTRY_BYTES = 255;
    /**
     * Kept well below one 1500-byte Ethernet frame with both services, their PTR/SRV and A
     * records: an mDNS reply split over two packets loses the TV on some Android 14 boxes
     * (jqssun/android-airplay-server #101).
     */
    public static final int MAX_RECORD_BYTES = 400;

    private final Map<String, String> entries;

    private TxtRecord(Map<String, String> entries) {
        this.entries = Collections.unmodifiableMap(entries);
    }

    /**
     * Parses "key=value" entries. An entry without '=' is a boolean attribute with an empty
     * value; a repeated key keeps its first value (RFC 6763 §6.4). Empty keys are dropped.
     */
    public static TxtRecord parse(String[] items) {
        Map<String, String> map = new LinkedHashMap<>();
        if (items != null) {
            for (String item : items) {
                if (item == null || item.isEmpty()) continue;
                int eq = item.indexOf('=');
                String key = eq < 0 ? item : item.substring(0, eq);
                String value = eq < 0 ? "" : item.substring(eq + 1);
                if (key.isEmpty() || map.containsKey(key)) continue;
                map.put(key, value);
            }
        }
        return new TxtRecord(map);
    }

    public static TxtRecord of(Map<String, String> entries) {
        return new TxtRecord(new LinkedHashMap<>(entries));
    }

    public Map<String, String> entries() {
        return entries;
    }

    public String get(String key) {
        return entries.get(key);
    }

    public boolean isEmpty() {
        return entries.isEmpty();
    }

    /** Wire format: each entry "key=value" behind its length byte; an empty record is one 0. */
    public byte[] encode() {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (Map.Entry<String, String> e : entries.entrySet()) {
            byte[] entry = (e.getKey() + "=" + e.getValue()).getBytes(StandardCharsets.UTF_8);
            int length = Math.min(entry.length, MAX_ENTRY_BYTES);
            out.write(length);
            out.write(entry, 0, length);
        }
        if (entries.isEmpty()) out.write(0);
        return out.toByteArray();
    }

    /** What is wrong with this record for advertising; empty when it is fine. */
    public List<String> problems() {
        List<String> problems = new ArrayList<>();
        for (Map.Entry<String, String> e : entries.entrySet()) {
            int size = (e.getKey() + "=" + e.getValue()).getBytes(StandardCharsets.UTF_8).length;
            if (size > MAX_ENTRY_BYTES) problems.add("entry " + e.getKey() + " is " + size + " bytes");
            for (int i = 0; i < e.getKey().length(); i++) {
                char c = e.getKey().charAt(i);
                if (c < 0x20 || c > 0x7E) {
                    problems.add("key " + e.getKey() + " is not printable ASCII");
                    break;
                }
            }
        }
        int total = encode().length;
        if (total > MAX_RECORD_BYTES) problems.add("record is " + total + " bytes");
        return problems;
    }

    @Override
    public String toString() {
        return entries.toString();
    }
}
