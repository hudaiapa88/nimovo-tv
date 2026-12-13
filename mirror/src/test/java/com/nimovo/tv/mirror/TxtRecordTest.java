// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 Apadev
package com.nimovo.tv.mirror;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.Test;

public class TxtRecordTest {
    private static final String PK = "b07727d6f6cd6e08b58ede525ec3cdeaa252ad9f683feb212ef8a205246554e7";

    /** What dnssd_android.c builds for _airplay._tcp at UxPlay 6bcf38e (PIN mode, H.265 offered). */
    static String[] airplayRecord() {
        return new String[]{
            "deviceid=02:AB:CD:EF:01:23", "features=0x5A7FFEE6,0x8400", "pw=true", "flags=0x4",
            "model=AppleTV3,2", "pk=" + PK, "pi=2e388006-13ba-4041-9a67-25dd4a43d536", "srcvers=220.68", "vv=2",
        };
    }

    /** What dnssd_android.c builds for _raop._tcp at UxPlay 6bcf38e (PIN mode). */
    static String[] raopRecord() {
        return new String[]{
            "ch=2", "cn=0,1,2,3", "da=true", "et=0,3,5", "vv=2", "ft=0x5A7FFEE6,0x8400", "am=AppleTV3,2",
            "md=0,1,2", "rhd=5.6.0.0", "pw=true", "sf=0x8c", "sr=44100", "ss=16", "sv=false", "tp=UDP",
            "txtvers=1", "vs=220.68", "vn=65537", "pk=" + PK,
        };
    }

    @Test
    public void parseKeepsOrderAndValues() {
        TxtRecord txt = TxtRecord.parse(airplayRecord());
        List<String> keys = new ArrayList<>(txt.entries().keySet());
        assertEquals("deviceid", keys.get(0));
        assertEquals("vv", keys.get(keys.size() - 1));
        assertEquals(9, keys.size());
        assertEquals("0x5A7FFEE6,0x8400", txt.get("features"));
        assertEquals(PK, txt.get("pk"));
    }

    @Test
    public void valueMayHoldEqualsSigns() {
        TxtRecord txt = TxtRecord.parse(new String[]{"a=b=c"});
        assertEquals("b=c", txt.get("a"));
    }

    @Test
    public void firstValueWinsAndBadEntriesAreDropped() {
        TxtRecord txt = TxtRecord.parse(new String[]{"pw=false", "pw=true", "=x", "", null, "flag"});
        assertEquals("false", txt.get("pw"));
        assertEquals("", txt.get("flag"));
        assertEquals(2, txt.entries().size());
        assertTrue(TxtRecord.parse(null).isEmpty());
    }

    @Test
    public void encodeIsLengthPrefixed() {
        Map<String, String> map = new LinkedHashMap<>();
        map.put("vv", "2");
        map.put("pw", "false");
        byte[] wire = TxtRecord.of(map).encode();
        byte[] expected = concat(new byte[]{4}, ascii("vv=2"), new byte[]{8}, ascii("pw=false"));
        assertArrayEquals(expected, wire);
        assertArrayEquals(new byte[]{0}, TxtRecord.parse(new String[0]).encode());
    }

    @Test
    public void encodedRecordRoundTripsThroughTheNativeSplit() {
        // mirror_jni.cpp txtToStringArray splits the same wire format back into "key=value".
        byte[] wire = TxtRecord.parse(raopRecord()).encode();
        List<String> items = new ArrayList<>();
        for (int at = 0; at < wire.length; ) {
            int length = wire[at++] & 0xFF;
            items.add(new String(wire, at, length, StandardCharsets.UTF_8));
            at += length;
        }
        assertArrayEquals(raopRecord(), items.toArray(new String[0]));
    }

    @Test
    public void realRecordsAreValidAndSmall() {
        TxtRecord airplay = TxtRecord.parse(airplayRecord());
        TxtRecord raop = TxtRecord.parse(raopRecord());
        assertTrue(airplay.problems().toString(), airplay.problems().isEmpty());
        assertTrue(raop.problems().toString(), raop.problems().isEmpty());
        assertTrue(airplay.encode().length + raop.encode().length < 600);
    }

    @Test
    public void problemsNameOversizedEntries() {
        StringBuilder big = new StringBuilder();
        for (int i = 0; i < 300; i++) big.append('x');
        TxtRecord txt = TxtRecord.parse(new String[]{"big=" + big});
        assertEquals(1, txt.problems().size());
        assertEquals(256, txt.encode().length); // cut to 255 behind its length byte
        String part = big.substring(0, 200);
        TxtRecord large = TxtRecord.parse(new String[]{"a=" + part, "b=" + part, "c=" + part});
        assertEquals(1, large.problems().size()); // the whole record is over MAX_RECORD_BYTES
        assertEquals(1, TxtRecord.parse(new String[]{"kéy=1"}).problems().size());
    }

    private static byte[] ascii(String text) {
        return text.getBytes(StandardCharsets.US_ASCII);
    }

    static byte[] concat(byte[]... parts) {
        int length = 0;
        for (byte[] p : parts) length += p.length;
        byte[] out = new byte[length];
        int at = 0;
        for (byte[] p : parts) {
            System.arraycopy(p, 0, out, at, p.length);
            at += p.length;
        }
        return out;
    }
}
