// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 Apadev
package com.nimovo.tv.mirror;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class PairedSendersTest {
    @Rule
    public TemporaryFolder temp = new TemporaryFolder();

    private PairedSenders senders() throws IOException {
        return new PairedSenders(new File(temp.newFolder(), "mirror/paired_senders"));
    }

    @Test
    public void emptyWhenMissing() throws IOException {
        PairedSenders p = senders();
        assertTrue(p.load().isEmpty());
        assertEquals(0, p.keys().length);
    }

    @Test
    public void remembersAndReloads() throws IOException {
        File file = new File(temp.newFolder(), "paired_senders");
        PairedSenders p = new PairedSenders(file);
        assertTrue(p.add("KEYa+/=", "AA:BB:CC:DD:EE:01", "Ayşe'nin iPhone'u 📱"));
        assertTrue(p.add("KEYb", "AA:BB:CC:DD:EE:02", "iPad"));
        List<PairedSenders.Sender> loaded = new PairedSenders(file).load();
        assertEquals(2, loaded.size());
        assertEquals("KEYa+/=", loaded.get(0).publicKey);
        assertEquals("AA:BB:CC:DD:EE:01", loaded.get(0).deviceId);
        assertEquals("Ayşe'nin iPhone'u 📱", loaded.get(0).name);
        assertArrayEquals(new String[]{"KEYa+/=", "KEYb"}, new PairedSenders(file).keys());
    }

    @Test
    public void namesWithTabsAndNewlinesCannotBreakTheFile() throws IOException {
        PairedSenders p = senders();
        assertTrue(p.add("K1", "id\tx\n", "bad\tname\nline"));
        List<PairedSenders.Sender> loaded = p.load();
        assertEquals(1, loaded.size());
        assertEquals("bad\tname\nline", loaded.get(0).name);
        assertEquals("idx", loaded.get(0).deviceId);
    }

    @Test
    public void pairingAgainReplacesTheOldEntry() throws IOException {
        PairedSenders p = senders();
        p.add("K1", "ID1", "phone");
        p.add("K2", "ID2", "tablet");
        p.add("K1", "ID1", "phone renamed");      // same key
        p.add("K3", "ID2", "tablet new key");     // same device, new key
        List<PairedSenders.Sender> loaded = p.load();
        assertEquals(2, loaded.size());
        assertEquals("K1", loaded.get(0).publicKey);
        assertEquals("phone renamed", loaded.get(0).name);
        assertEquals("K3", loaded.get(1).publicKey);
    }

    @Test
    public void emptyDeviceIdDoesNotReplaceOthers() throws IOException {
        PairedSenders p = senders();
        p.add("K1", "", "a");
        p.add("K2", "", "b");
        assertEquals(2, p.load().size());
    }

    @Test
    public void keepsOnlyTheNewestSenders() throws IOException {
        PairedSenders p = senders();
        for (int i = 0; i < PairedSenders.MAX_SENDERS + 5; i++) p.add("K" + i, "ID" + i, "n" + i);
        List<PairedSenders.Sender> loaded = p.load();
        assertEquals(PairedSenders.MAX_SENDERS, loaded.size());
        assertEquals("K5", loaded.get(0).publicKey);
        assertEquals("K" + (PairedSenders.MAX_SENDERS + 4), loaded.get(loaded.size() - 1).publicKey);
    }

    @Test
    public void invalidKeysAreRefused() throws IOException {
        PairedSenders p = senders();
        assertFalse(p.add(null, "ID", "n"));
        assertFalse(p.add("", "ID", "n"));
        assertFalse(p.add("has space", "ID", "n"));
        assertFalse(p.add("tab\tkey", "ID", "n"));
        assertTrue(p.load().isEmpty());
    }

    @Test
    public void removeAndClear() throws IOException {
        PairedSenders p = senders();
        p.add("K1", "ID1", "a");
        p.add("K2", "ID2", "b");
        assertTrue(p.remove("K1"));
        assertFalse(p.remove("K1"));
        assertArrayEquals(new String[]{"K2"}, p.keys());
        p.clear();
        assertEquals(0, p.keys().length);
        assertTrue(p.add("K9", "ID9", "again"));
        assertEquals(1, p.keys().length);
    }

    @Test
    public void corruptOrForeignFilesReadAsEmptyOrSkipBadLines() throws IOException {
        File file = new File(temp.newFolder(), "paired_senders");
        write(file, "something else\nK1\tID\t61\n");
        assertTrue(new PairedSenders(file).load().isEmpty());
        write(file, PairedSenders.HEADER + "\nK1\tID1\t61\nbroken line\nK2\tID2\tzz\nK3\tID3\t\n");
        List<PairedSenders.Sender> loaded = new PairedSenders(file).load();
        assertEquals(3, loaded.size()); // K2's name is not hex: kept with an empty name
        assertEquals("a", loaded.get(0).name);
        assertEquals("", loaded.get(1).name);
        assertEquals("", loaded.get(2).name);
    }

    @Test
    public void hexRoundTrip() {
        String text = "Çağrı'nın iPhone'u 🌟";
        assertEquals(text, PairedSenders.fromHex(PairedSenders.toHex(text)));
    }

    private static void write(File file, String text) throws IOException {
        try (FileOutputStream out = new FileOutputStream(file)) {
            out.write(text.getBytes(StandardCharsets.UTF_8));
        }
    }
}
