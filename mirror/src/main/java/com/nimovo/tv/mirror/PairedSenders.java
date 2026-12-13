// SPDX-License-Identifier: GPL-3.0-only
// Copyright (c) 2026 Apadev
// The replace-by-key-or-id rule follows CastBay app/.../service/PairedDevices.kt
// (https://github.com/weenas/castbay @ b56aeed, GPL-3.0, (c) CastBay contributors).
package com.nimovo.tv.mirror;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Senders that typed the TV's PIN once and may connect again without it (ACCESS_PIN). Only
 * their public keys skip the PIN; the native receiver refuses any other client that claims to be
 * paired. Stored in one small text file in the app's private files; pure Java (unit tested on
 * the JVM). Thread-safe.
 *
 * <p>File format, UTF-8: the line {@code nimovo-mirror-paired 1}, then one line per sender,
 * oldest first: {@code <public key>\t<device id>\t<name as UTF-8 hex>}. The key is the
 * receiver's base64 text (no tabs or newlines); the name is hex so any emoji survives.
 */
public final class PairedSenders {
    static final String HEADER = "nimovo-mirror-paired 1";
    /** The oldest pairing is forgotten beyond this many. */
    public static final int MAX_SENDERS = 32;

    /** One remembered sender. */
    public static final class Sender {
        public final String publicKey;
        public final String deviceId;
        public final String name;

        public Sender(String publicKey, String deviceId, String name) {
            this.publicKey = publicKey;
            this.deviceId = deviceId == null ? "" : deviceId;
            this.name = name == null ? "" : name;
        }
    }

    private final File file;

    public PairedSenders(File file) {
        this.file = file;
    }

    /** The remembered senders, oldest first; empty when the file is missing or unreadable. */
    public synchronized List<Sender> load() {
        List<Sender> senders = new ArrayList<>();
        if (!file.exists()) return senders;
        try (BufferedReader in = new BufferedReader(
                new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8))) {
            String header = in.readLine();
            if (!HEADER.equals(header)) return senders;
            String line;
            while ((line = in.readLine()) != null) {
                String[] parts = line.split("\t", -1);
                if (parts.length != 3 || !validKey(parts[0])) continue;
                String name = fromHex(parts[2]);
                senders.add(new Sender(parts[0], parts[1], name == null ? "" : name));
            }
        } catch (IOException e) {
            return new ArrayList<>();
        }
        return senders;
    }

    /** The public keys to hand to the native receiver. */
    public synchronized String[] keys() {
        List<Sender> senders = load();
        String[] keys = new String[senders.size()];
        for (int i = 0; i < keys.length; i++) keys[i] = senders.get(i).publicKey;
        return keys;
    }

    /**
     * Remembers a sender. One that paired again (same key, or a new key under the same device
     * id) replaces its old entry. Returns false when the key is not valid or the file could not
     * be written.
     */
    public synchronized boolean add(String publicKey, String deviceId, String name) {
        if (!validKey(publicKey)) return false;
        String id = clean(deviceId);
        List<Sender> senders = load();
        List<Sender> kept = new ArrayList<>();
        for (Sender s : senders) {
            if (s.publicKey.equals(publicKey)) continue;
            if (!id.isEmpty() && s.deviceId.equals(id)) continue;
            kept.add(s);
        }
        kept.add(new Sender(publicKey, id, name));
        while (kept.size() > MAX_SENDERS) kept.remove(0);
        return save(kept);
    }

    /** Forgets one sender by its key; true when it was remembered. */
    public synchronized boolean remove(String publicKey) {
        List<Sender> senders = load();
        List<Sender> kept = new ArrayList<>();
        for (Sender s : senders) {
            if (!s.publicKey.equals(publicKey)) kept.add(s);
        }
        if (kept.size() == senders.size()) return false;
        return save(kept);
    }

    /** Forgets every sender ("forget iPhones" in the menu). */
    public synchronized void clear() {
        //noinspection ResultOfMethodCallIgnored
        file.delete();
    }

    private boolean save(List<Sender> senders) {
        File dir = file.getAbsoluteFile().getParentFile();
        if (dir != null && !dir.isDirectory() && !dir.mkdirs()) return false;
        File temp = new File(file.getPath() + ".tmp");
        try (Writer out = new OutputStreamWriter(new FileOutputStream(temp), StandardCharsets.UTF_8)) {
            out.write(HEADER);
            out.write('\n');
            for (Sender s : senders) {
                out.write(s.publicKey);
                out.write('\t');
                out.write(clean(s.deviceId));
                out.write('\t');
                out.write(toHex(s.name));
                out.write('\n');
            }
        } catch (IOException e) {
            //noinspection ResultOfMethodCallIgnored
            temp.delete();
            return false;
        }
        // rename() replaces the old file atomically on Android (one filesystem).
        if (!temp.renameTo(file)) {
            //noinspection ResultOfMethodCallIgnored
            file.delete();
            if (!temp.renameTo(file)) return false;
        }
        return true;
    }

    static boolean validKey(String key) {
        if (key == null || key.isEmpty() || key.length() > 512) return false;
        for (int i = 0; i < key.length(); i++) {
            char c = key.charAt(i);
            if (c <= 0x20 || c > 0x7E) return false;
        }
        return true;
    }

    private static String clean(String text) {
        if (text == null) return "";
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c > 0x20 && c <= 0x7E) out.append(c);
        }
        return out.toString();
    }

    static String toHex(String text) {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        StringBuilder out = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            out.append(Character.forDigit((b >> 4) & 0xF, 16)).append(Character.forDigit(b & 0xF, 16));
        }
        return out.toString();
    }

    static String fromHex(String hex) {
        if (hex.length() % 2 != 0) return null;
        byte[] bytes = new byte[hex.length() / 2];
        for (int i = 0; i < bytes.length; i++) {
            int hi = Character.digit(hex.charAt(2 * i), 16);
            int lo = Character.digit(hex.charAt(2 * i + 1), 16);
            if (hi < 0 || lo < 0) return null;
            bytes[i] = (byte) ((hi << 4) | lo);
        }
        return new String(bytes, StandardCharsets.UTF_8);
    }

    /** Unmodifiable view for callers that only list. */
    public List<Sender> list() {
        return Collections.unmodifiableList(load());
    }
}
