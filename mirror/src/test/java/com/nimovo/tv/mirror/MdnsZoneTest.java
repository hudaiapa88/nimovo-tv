// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 Apadev
package com.nimovo.tv.mirror;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import org.junit.Test;

public class MdnsZoneTest {
    private static final byte[] HW = {0x02, (byte) 0xAB, (byte) 0xCD, (byte) 0xEF, 0x01, 0x23};
    private static final byte[] IP = {(byte) 192, (byte) 168, 1, 40};

    /** One parsed resource record. */
    static final class Rr {
        String name;
        int type;
        int cls;
        long ttl;
        byte[] data;
        int dataAt;
    }

    static final class Packet {
        int flags;
        List<Rr> answers = new ArrayList<>();
        List<Rr> additional = new ArrayList<>();
        byte[] raw;
    }

    private static MdnsZone zone(String name) {
        List<MdnsService> services = MirrorAdvertiser.services(name, HW, 7000,
                TxtRecord.parse(TxtRecordTest.airplayRecord()), TxtRecord.parse(TxtRecordTest.raopRecord()));
        return new MdnsZone(MirrorNames.hostLabel(HW), () -> Collections.singletonList(IP), services);
    }

    private static byte[] query(String name, int type) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(0); out.write(0);       // id
        out.write(0); out.write(0);       // flags: query
        out.write(0); out.write(1);       // one question
        for (int i = 0; i < 6; i++) out.write(0);
        byte[] qname = MdnsZone.name(name);
        out.write(qname, 0, qname.length);
        out.write(type >> 8); out.write(type & 0xFF);
        out.write(0); out.write(1);       // class IN
        return out.toByteArray();
    }

    static Packet parse(byte[] data) {
        Packet p = new Packet();
        p.raw = data;
        p.flags = u16(data, 2);
        assertEquals("questions", 0, u16(data, 4));
        int answers = u16(data, 6);
        assertEquals("authority", 0, u16(data, 8));
        int additional = u16(data, 10);
        int at = 12;
        for (int i = 0; i < answers + additional; i++) {
            int[] after = new int[1];
            Rr rr = new Rr();
            rr.name = MdnsZone.readName(data, at, after);
            assertNotNull(rr.name);
            at = after[0];
            rr.type = u16(data, at);
            rr.cls = u16(data, at + 2);
            rr.ttl = ((long) u16(data, at + 4) << 16) | u16(data, at + 6);
            int length = u16(data, at + 8);
            at += 10;
            rr.dataAt = at;
            rr.data = new byte[length];
            System.arraycopy(data, at, rr.data, 0, length);
            at += length;
            (i < answers ? p.answers : p.additional).add(rr);
        }
        assertEquals("packet fully parsed", data.length, at);
        return p;
    }

    private static int u16(byte[] data, int at) {
        return ((data[at] & 0xFF) << 8) | (data[at + 1] & 0xFF);
    }

    private static Rr find(List<Rr> list, int type, String name) {
        for (Rr rr : list) {
            if (rr.type == type && rr.name.equalsIgnoreCase(name)) return rr;
        }
        return null;
    }

    @Test
    public void ptrQueryGetsPtrWithSrvTxtAndAddress() {
        byte[] reply = zone("Nimovo TV Salon").answer(query("_airplay._tcp.local", MdnsZone.TYPE_PTR));
        assertNotNull(reply);
        Packet p = parse(reply);
        assertEquals(0x8400, p.flags);
        assertEquals(1, p.answers.size());
        Rr ptr = p.answers.get(0);
        assertEquals("_airplay._tcp.local", ptr.name);
        int[] after = new int[1];
        assertEquals("Nimovo TV Salon._airplay._tcp.local", MdnsZone.readName(reply, ptr.dataAt, after));
        assertEquals(MdnsZone.TTL_RECORD, ptr.ttl);

        Rr srv = find(p.additional, MdnsZone.TYPE_SRV, "Nimovo TV Salon._airplay._tcp.local");
        assertNotNull(srv);
        assertEquals(7000, u16(srv.data, 4));
        assertEquals("nimovo-ef0123.local", MdnsZone.readName(reply, srv.dataAt + 6, after));
        assertEquals(MdnsZone.CLASS_IN | MdnsZone.CACHE_FLUSH, srv.cls);

        Rr txt = find(p.additional, MdnsZone.TYPE_TXT, "Nimovo TV Salon._airplay._tcp.local");
        assertNotNull(txt);
        assertArrayEquals(TxtRecord.parse(TxtRecordTest.airplayRecord()).encode(), txt.data);

        Rr a = find(p.additional, MdnsZone.TYPE_A, "nimovo-ef0123.local");
        assertNotNull(a);
        assertArrayEquals(IP, a.data);
        assertTrue("one Ethernet frame", reply.length < 1400);
    }

    @Test
    public void raopInstanceHasTheHexPrefix() {
        byte[] reply = zone("Nimovo TV").answer(query("_raop._tcp.local", MdnsZone.TYPE_PTR));
        Packet p = parse(reply);
        int[] after = new int[1];
        assertEquals("02ABCDEF0123@Nimovo TV._raop._tcp.local",
                MdnsZone.readName(reply, p.answers.get(0).dataAt, after));
    }

    @Test
    public void instanceWithDotsStaysOneLabel() {
        MdnsZone z = zone("TV v1.2");
        byte[] reply = z.answer(query("_airplay._tcp.local", MdnsZone.TYPE_PTR));
        Packet p = parse(reply);
        byte[] data = p.answers.get(0).data;
        // first label is the whole instance: length byte 7 then "TV v1.2"
        assertEquals(7, data[0]);
        assertEquals("TV v1.2", new String(data, 1, 7, StandardCharsets.UTF_8));
    }

    @Test
    public void srvAndTxtQueriesForTheInstance() {
        MdnsZone z = zone("Nimovo TV");
        Packet srv = parse(z.answer(query("Nimovo TV._airplay._tcp.local", MdnsZone.TYPE_SRV)));
        assertEquals(1, srv.answers.size());
        assertEquals(MdnsZone.TYPE_SRV, srv.answers.get(0).type);
        Packet txt = parse(z.answer(query("nimovo tv._AIRPLAY._tcp.local", MdnsZone.TYPE_TXT)));
        assertEquals(MdnsZone.TYPE_TXT, txt.answers.get(0).type);
        Packet any = parse(z.answer(query("Nimovo TV._airplay._tcp.local", MdnsZone.TYPE_ANY)));
        assertEquals(2, any.answers.size());
    }

    @Test
    public void hostAndMetaQueries() {
        MdnsZone z = zone("Nimovo TV");
        Packet host = parse(z.answer(query("nimovo-ef0123.local", MdnsZone.TYPE_A)));
        assertArrayEquals(IP, host.answers.get(0).data);
        Packet meta = parse(z.answer(query("_services._dns-sd._udp.local", MdnsZone.TYPE_PTR)));
        assertEquals(2, meta.answers.size());
    }

    @Test
    public void unknownNamesResponsesAndJunkGetNoAnswer() {
        MdnsZone z = zone("Nimovo TV");
        assertNull(z.answer(query("_googlecast._tcp.local", MdnsZone.TYPE_PTR)));
        byte[] response = query("_airplay._tcp.local", MdnsZone.TYPE_PTR);
        response[2] = (byte) 0x84;
        assertNull(z.answer(response));
        assertNull(z.answer(new byte[5]));
        assertNull(z.answer(null));
        byte[] truncated = query("_airplay._tcp.local", MdnsZone.TYPE_PTR);
        assertNull(z.answer(java.util.Arrays.copyOf(truncated, truncated.length - 3)));
        // a compression pointer that loops on itself
        byte[] loop = {0, 0, 0, 0, 0, 1, 0, 0, 0, 0, 0, 0, (byte) 0xC0, 12, 0, 12, 0, 1};
        assertNull(z.answer(loop));
    }

    @Test
    public void compressedQuestionNamesAreRead() {
        // two questions; the second points back into the first ("_raop" + pointer to "_tcp.local")
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] header = {0, 0, 0, 0, 0, 2, 0, 0, 0, 0, 0, 0};
        out.write(header, 0, header.length);
        byte[] first = MdnsZone.name("_airplay._tcp.local");
        out.write(first, 0, first.length);
        out.write(0); out.write(MdnsZone.TYPE_PTR); out.write(0); out.write(1);
        byte[] raop = "_raop".getBytes(StandardCharsets.US_ASCII);
        out.write(raop.length);
        out.write(raop, 0, raop.length);
        out.write(0xC0); out.write(12 + 1 + "_airplay".length());
        out.write(0); out.write(MdnsZone.TYPE_PTR); out.write(0); out.write(1);
        Packet p = parse(zone("Nimovo TV").answer(out.toByteArray()));
        assertEquals(2, p.answers.size());
    }

    @Test
    public void goodbyeAnnouncementHasZeroTtl() {
        Packet hello = parse(zone("Nimovo TV").announcement(MdnsZone.TTL_RECORD));
        Packet bye = parse(zone("Nimovo TV").announcement(0));
        // per service: PTR, SRV, TXT, meta PTR; then the A record
        assertEquals(2 * 4 + 1, hello.answers.size());
        for (Rr rr : bye.answers) assertEquals(0, rr.ttl);
    }
}
