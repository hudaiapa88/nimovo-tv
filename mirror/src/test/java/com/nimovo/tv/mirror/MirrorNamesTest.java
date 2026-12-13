// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 Apadev
package com.nimovo.tv.mirror;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.Locale;
import java.util.Random;

import org.junit.Test;

public class MirrorNamesTest {
    private static String repeat(String text, int times) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < times; i++) out.append(text);
        return out.toString();
    }

    @Test
    public void keepsAnOrdinaryName() {
        assertEquals("Nimovo TV Salon", MirrorNames.displayName("Nimovo TV Salon"));
        assertEquals("Nimovo TV Çocuk Odası", MirrorNames.displayName("  Nimovo TV   Çocuk Odası "));
    }

    @Test
    public void stripsTheProtocolTrademarkInAnySpelling() {
        String[] inputs = {
            "Nimovo TV AirPlay", "AirPlay Nimovo TV", "Nimovo TV (AirPlay)", "Nimovo TV - Airplay",
            "Nimovo TV airplay", "Nimovo TV AIR PLAY", "Nimovo TV Air-Play", "Nimovo TV [AirPlay]",
        };
        for (String input : inputs) {
            String name = MirrorNames.displayName(input);
            assertEquals(input, "Nimovo TV", name);
            assertFalse(name.toLowerCase(Locale.ROOT).replace(" ", "").contains("airplay"));
        }
        assertEquals("Salon TV", MirrorNames.displayName("Salon AirPlay TV"));
    }

    @Test
    public void nameMadeOnlyOfTheTrademarkFallsBack() {
        assertEquals(MirrorNames.FALLBACK_NAME, MirrorNames.displayName("AirPlay"));
        assertEquals(MirrorNames.FALLBACK_NAME, MirrorNames.displayName(""));
        assertEquals(MirrorNames.FALLBACK_NAME, MirrorNames.displayName(null));
        assertEquals(MirrorNames.FALLBACK_NAME, MirrorNames.displayName(" \t\n "));
    }

    @Test
    public void controlCharactersBecomeSpaces() {
        assertEquals("Nimovo TV Salon", MirrorNames.displayName("Nimovo\u0000TV\nSalon "));
    }

    @Test
    public void longNamesFitOneLabelWithTheRaopPrefix() {
        String longAscii = "Nimovo TV " + repeat("x", 100);
        String name = MirrorNames.displayName(longAscii);
        assertEquals(MirrorNames.MAX_NAME_BYTES, MirrorNames.utf8Length(name));
        byte[] address = {0x02, 0x11, 0x22, 0x33, 0x44, 0x55};
        assertTrue(MirrorNames.utf8Length(MirrorNames.raopInstance(address, name)) <= MirrorNames.MAX_LABEL_BYTES);
    }

    @Test
    public void cuttingNeverSplitsACodePoint() {
        // "ş" is 2 bytes, the emoji 4 (a surrogate pair in Java).
        String turkish = "Nimovo TV " + repeat("ş", 40);
        String cut = MirrorNames.displayName(turkish);
        assertTrue(MirrorNames.utf8Length(cut) <= MirrorNames.MAX_NAME_BYTES);
        assertTrue(cut.endsWith("ş"));
        String emoji = "Nimovo TV " + repeat("📺", 20);
        String cutEmoji = MirrorNames.displayName(emoji);
        assertTrue(MirrorNames.utf8Length(cutEmoji) <= MirrorNames.MAX_NAME_BYTES);
        assertFalse(Character.isHighSurrogate(cutEmoji.charAt(cutEmoji.length() - 1)));
        assertEquals(0, (MirrorNames.utf8Length(cutEmoji) - "Nimovo TV ".length()) % 4);
    }

    @Test
    public void raopInstanceIsHexAtName() {
        byte[] address = {0x02, (byte) 0xAB, (byte) 0xCD, (byte) 0xEF, 0x01, 0x23};
        assertEquals("02ABCDEF0123@Nimovo TV", MirrorNames.raopInstance(address, "Nimovo TV"));
        assertEquals("02:AB:CD:EF:01:23", MirrorNames.deviceIdText(address));
        assertEquals("nimovo-ef0123", MirrorNames.hostLabel(address));
    }

    @Test
    public void newAddressesAreLocallyAdministeredUnicast() {
        Random random = new Random(7);
        for (int i = 0; i < 200; i++) {
            byte[] address = MirrorNames.newHardwareAddress(random);
            assertEquals(6, address.length);
            assertEquals(0x02, address[0] & 0x03);
            byte[] parsed = MirrorNames.parseHardwareAddress(MirrorNames.deviceIdText(address));
            assertNotNull(parsed);
            assertArrayEquals(address, parsed);
        }
    }

    @Test
    public void parseRejectsBadAddresses() {
        assertNull(MirrorNames.parseHardwareAddress(null));
        assertNull(MirrorNames.parseHardwareAddress(""));
        assertNull(MirrorNames.parseHardwareAddress("02:AB:CD:EF:01"));
        assertNull(MirrorNames.parseHardwareAddress("02:AB:CD:EF:01:ZZ"));
        assertNull(MirrorNames.parseHardwareAddress("02:AB:CD:EF:01:2"));
        // a real (universally administered) vendor address is never ours
        assertNull(MirrorNames.parseHardwareAddress("00:1A:2B:3C:4D:5E"));
        // multicast bit set
        assertNull(MirrorNames.parseHardwareAddress("03:1A:2B:3C:4D:5E"));
    }
}
