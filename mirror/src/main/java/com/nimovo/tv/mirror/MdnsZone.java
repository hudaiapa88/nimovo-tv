// SPDX-License-Identifier: GPL-3.0-only
// Copyright (c) 2026 Apadev
// Derived from CastBay app/.../service/MdnsZone.kt (https://github.com/weenas/castbay @ b56aeed,
// GPL-3.0, (c) CastBay contributors), ported to Java. Changes: TXT bytes come from TxtRecord;
// the instance label is kept whole (never split at dots) by building names from parts.
package com.nimovo.tv.mirror;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Supplier;

/**
 * The multicast DNS records of this receiver and the packets that announce them or answer a
 * question. Used only when Android's NsdManager does not register the services (some TV boxes
 * answer "internal error" or never answer), see {@link MdnsResponder}. Pure: no sockets here
 * (unit tested on the JVM).
 *
 * <p>Only what DNS-SD browsing needs is answered: the service type's PTR, the instance's SRV
 * and TXT, the host's A records (IPv4 only, which also keeps replies inside one packet) and the
 * {@code _services._dns-sd._udp} meta query.
 */
public final class MdnsZone {
    public static final int TYPE_A = 1;
    public static final int TYPE_PTR = 12;
    public static final int TYPE_TXT = 16;
    public static final int TYPE_SRV = 33;
    public static final int TYPE_ANY = 255;
    static final int CLASS_IN = 1;
    static final int CACHE_FLUSH = 0x8000;
    /** Records about the host (A, SRV) live 2 minutes, the others 75 minutes (RFC 6762 §10). */
    static final int TTL_HOST = 120;
    public static final int TTL_RECORD = 4500;
    private static final String META_NAME = "_services._dns-sd._udp.local";

    private final String host;
    private final Supplier<List<byte[]>> addresses;
    private final List<MdnsService> services;

    /**
     * @param host the host label without ".local"
     * @param addresses this device's IPv4 addresses (4 bytes each), read when a packet is made
     */
    public MdnsZone(String host, Supplier<List<byte[]>> addresses, List<MdnsService> services) {
        this.host = host;
        this.addresses = addresses;
        this.services = Collections.unmodifiableList(new ArrayList<>(services));
    }

    private String hostName() {
        return host + ".local";
    }

    /** An unsolicited response with every record: sent when starting (TTL &gt; 0) and stopping (0). */
    public byte[] announcement(int ttlSeconds) {
        List<Record> records = new ArrayList<>();
        for (MdnsService service : services) {
            records.add(ptr(service, ttlSeconds));
            records.add(srv(service, ttlSeconds));
            records.add(txt(service, ttlSeconds));
            records.add(new Record(name(META_NAME), TYPE_PTR, CLASS_IN, ttlSeconds, name(service.type + ".local")));
        }
        records.addAll(aRecords(ttlSeconds));
        return packet(records, Collections.emptyList());
    }

    /** The answer to a query packet, or null when it asks nothing this receiver knows. */
    public byte[] answer(byte[] query) {
        List<Question> questions = parseQuestions(query);
        if (questions == null) return null;
        Set<Record> answers = new LinkedHashSet<>();
        Set<Record> extra = new LinkedHashSet<>();
        for (Question q : questions) {
            String wanted = q.name.toLowerCase(Locale.ROOT);
            for (MdnsService service : services) {
                String typeName = (service.type + ".local").toLowerCase(Locale.ROOT);
                String fullName = service.fullName().toLowerCase(Locale.ROOT);
                if (wanted.equals(typeName) && (q.type == TYPE_PTR || q.type == TYPE_ANY)) {
                    answers.add(ptr(service, TTL_RECORD));
                    extra.add(srv(service, TTL_RECORD));
                    extra.add(txt(service, TTL_RECORD));
                    extra.addAll(aRecords(TTL_HOST));
                } else if (wanted.equals(fullName)
                        && (q.type == TYPE_SRV || q.type == TYPE_TXT || q.type == TYPE_ANY)) {
                    if (q.type == TYPE_SRV || q.type == TYPE_ANY) answers.add(srv(service, TTL_HOST));
                    if (q.type == TYPE_TXT || q.type == TYPE_ANY) answers.add(txt(service, TTL_RECORD));
                    extra.addAll(aRecords(TTL_HOST));
                }
            }
            if (wanted.equals(META_NAME) && (q.type == TYPE_PTR || q.type == TYPE_ANY)) {
                for (MdnsService service : services) {
                    answers.add(new Record(name(META_NAME), TYPE_PTR, CLASS_IN, TTL_RECORD, name(service.type + ".local")));
                }
            }
            if (wanted.equals(hostName().toLowerCase(Locale.ROOT)) && (q.type == TYPE_A || q.type == TYPE_ANY)) {
                answers.addAll(aRecords(TTL_HOST));
            }
        }
        if (answers.isEmpty()) return null;
        extra.removeAll(answers);
        return packet(new ArrayList<>(answers), new ArrayList<>(extra));
    }

    // ---- records

    private static final class Record {
        final byte[] owner;
        final int type;
        final int cls;
        final int ttl;
        final byte[] data;

        Record(byte[] owner, int type, int cls, int ttl, byte[] data) {
            this.owner = owner;
            this.type = type;
            this.cls = cls;
            this.ttl = ttl;
            this.data = data;
        }

        @Override
        public boolean equals(Object other) {
            if (!(other instanceof Record)) return false;
            Record r = (Record) other;
            return Arrays.equals(owner, r.owner) && type == r.type && Arrays.equals(data, r.data);
        }

        @Override
        public int hashCode() {
            return 31 * (31 * Arrays.hashCode(owner) + type) + Arrays.hashCode(data);
        }
    }

    private Record ptr(MdnsService service, int ttl) {
        return new Record(name(service.type + ".local"), TYPE_PTR, CLASS_IN, ttl, instanceName(service));
    }

    private Record srv(MdnsService service, int ttl) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(0); // priority
        out.write(0);
        out.write(0); // weight
        out.write(0);
        out.write((service.port >> 8) & 0xFF);
        out.write(service.port & 0xFF);
        byte[] target = name(hostName());
        out.write(target, 0, target.length);
        return new Record(instanceName(service), TYPE_SRV, CLASS_IN | CACHE_FLUSH, ttl, out.toByteArray());
    }

    private Record txt(MdnsService service, int ttl) {
        return new Record(instanceName(service), TYPE_TXT, CLASS_IN | CACHE_FLUSH, ttl, service.txt.encode());
    }

    private List<Record> aRecords(int ttl) {
        List<Record> records = new ArrayList<>();
        List<byte[]> list = addresses.get();
        if (list == null) return records;
        for (byte[] address : list) {
            if (address != null && address.length == 4) {
                records.add(new Record(name(hostName()), TYPE_A, CLASS_IN | CACHE_FLUSH, ttl, address));
            }
        }
        return records;
    }

    // ---- wire format

    private static byte[] packet(List<Record> answers, List<Record> additional) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        // id 0, flags 0x8400 (response, authoritative), no questions, no authority records
        writeShort(out, 0);
        writeShort(out, 0x8400);
        writeShort(out, 0);
        writeShort(out, answers.size());
        writeShort(out, 0);
        writeShort(out, additional.size());
        List<Record> all = new ArrayList<>(answers);
        all.addAll(additional);
        for (Record record : all) {
            out.write(record.owner, 0, record.owner.length);
            writeShort(out, record.type);
            writeShort(out, record.cls);
            writeShort(out, (record.ttl >> 16) & 0xFFFF);
            writeShort(out, record.ttl & 0xFFFF);
            writeShort(out, record.data.length);
            out.write(record.data, 0, record.data.length);
        }
        return out.toByteArray();
    }

    private static void writeShort(ByteArrayOutputStream out, int value) {
        out.write((value >> 8) & 0xFF);
        out.write(value & 0xFF);
    }

    private static final class Question {
        final String name;
        final int type;

        Question(String name, int type) {
            this.name = name;
            this.type = type;
        }
    }

    private static List<Question> parseQuestions(byte[] data) {
        if (data == null || data.length < 12) return null;
        // Queries only (QR bit clear): a response from another host is not for us.
        if ((data[2] & 0x80) != 0) return null;
        int count = u16(data, 4);
        if (count == 0 || count > 32) return null;
        int pos = 12;
        List<Question> questions = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            int[] after = new int[1];
            String qname = readName(data, pos, after);
            if (qname == null || after[0] + 4 > data.length) return null;
            questions.add(new Question(qname, u16(data, after[0])));
            pos = after[0] + 4;
        }
        return questions;
    }

    /**
     * Reads a (possibly compressed) name at {@code start}; {@code after[0]} gets the position
     * after it in the packet. Null when the name is malformed.
     */
    static String readName(byte[] data, int start, int[] after) {
        List<String> labels = new ArrayList<>();
        int pos = start;
        int end = -1;
        int jumps = 0;
        while (true) {
            if (pos >= data.length) return null;
            int length = data[pos] & 0xFF;
            if (length == 0) {
                if (end < 0) end = pos + 1;
                after[0] = end;
                StringBuilder joined = new StringBuilder();
                for (String label : labels) {
                    if (joined.length() > 0) joined.append('.');
                    joined.append(label);
                }
                return joined.toString(); // not String.join: API 26
            } else if ((length & 0xC0) == 0xC0) {
                if (pos + 1 >= data.length || ++jumps > 8) return null;
                if (end < 0) end = pos + 2;
                pos = ((length & 0x3F) << 8) | (data[pos + 1] & 0xFF);
            } else if (length > 63) {
                return null;
            } else {
                if (pos + 1 + length > data.length) return null;
                labels.add(new String(data, pos + 1, length, StandardCharsets.UTF_8));
                pos += 1 + length;
            }
        }
    }

    private static int u16(byte[] data, int at) {
        return ((data[at] & 0xFF) << 8) | (data[at + 1] & 0xFF);
    }

    /** The instance's full name: the instance label kept whole (it may hold dots), then the type. */
    private static byte[] instanceName(MdnsService service) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeLabel(out, service.instance);
        for (String label : (service.type + ".local").split("\\.")) writeLabel(out, label);
        out.write(0);
        return out.toByteArray();
    }

    /** A dotted name as DNS labels, without compression. */
    static byte[] name(String dotted) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (String label : dotted.split("\\.")) {
            if (!label.isEmpty()) writeLabel(out, label);
        }
        out.write(0);
        return out.toByteArray();
    }

    private static void writeLabel(ByteArrayOutputStream out, String label) {
        String fitted = MirrorNames.fitBytes(label, MirrorNames.MAX_LABEL_BYTES);
        byte[] bytes = fitted.getBytes(StandardCharsets.UTF_8);
        out.write(bytes.length);
        out.write(bytes, 0, bytes.length);
    }
}
