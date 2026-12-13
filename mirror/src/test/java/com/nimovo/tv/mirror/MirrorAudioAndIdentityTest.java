// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 Apadev
package com.nimovo.tv.mirror;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.List;
import java.util.Random;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/** MirrorAudio, MirrorIdentity and MirrorAdvertiser's pure parts. */
public class MirrorAudioAndIdentityTest {
    @Rule
    public TemporaryFolder temp = new TemporaryFolder();

    @Test
    public void audioConfigPerCompressionType() {
        assertArrayEquals(new byte[]{(byte) 0xF8, (byte) 0xE8, 0x50, 0x00},
                MirrorAudio.audioSpecificConfig(MirrorNative.AUDIO_CT_AAC_ELD));
        assertArrayEquals(new byte[]{0x12, 0x10}, MirrorAudio.audioSpecificConfig(MirrorNative.AUDIO_CT_AAC_LC));
        assertNull(MirrorAudio.audioSpecificConfig(MirrorNative.AUDIO_CT_ALAC));
        assertFalse(MirrorAudio.supported(MirrorNative.AUDIO_CT_ALAC));
        assertEquals(480, MirrorAudio.samplesPerFrame(MirrorNative.AUDIO_CT_AAC_ELD));
        assertEquals(1024, MirrorAudio.samplesPerFrame(MirrorNative.AUDIO_CT_AAC_LC));
        // callers get their own copy
        MirrorAudio.audioSpecificConfig(MirrorNative.AUDIO_CT_AAC_ELD)[0] = 0;
        assertEquals((byte) 0xF8, MirrorAudio.audioSpecificConfig(MirrorNative.AUDIO_CT_AAC_ELD)[0]);
    }

    @Test
    public void volumeToGain() {
        assertEquals(1f, MirrorAudio.toGain(0f), 0f);
        assertEquals(1f, MirrorAudio.toGain(3f), 0f);
        assertEquals(0f, MirrorAudio.toGain(-30f), 0f);
        assertEquals(0f, MirrorAudio.toGain(-144f), 0f);
        assertEquals(0f, MirrorAudio.toGain(Float.NaN), 0f);
        // half the slider (-15 dB) is 10 dB down
        assertEquals(Math.pow(10, -10 / 20.0), MirrorAudio.toGain(-15f), 1e-4);
        float last = 0f;
        for (float db = -29.5f; db <= 0f; db += 0.5f) {
            float gain = MirrorAudio.toGain(db);
            assertTrue("rises at " + db, gain > last);
            last = gain;
        }
    }

    @Test
    public void identityIsCreatedOnceAndKept() throws IOException {
        File dir = new File(temp.getRoot(), "mirror");
        MirrorIdentity first = MirrorIdentity.open(dir, new Random(1));
        MirrorIdentity again = MirrorIdentity.open(dir, new Random(2));
        assertArrayEquals(first.hardwareAddress(), again.hardwareAddress());
        assertEquals(first.deviceId(), again.deviceId());
        assertEquals(0x02, first.hardwareAddress()[0] & 0x03);
        assertEquals(new File(dir, "identity.key"), first.keyFile());
        assertEquals(new File(dir, "paired_senders"), first.pairedSendersFile());
    }

    @Test
    public void damagedIdentityIsMadeAgain() throws IOException {
        File dir = temp.newFolder("mirror");
        try (FileOutputStream out = new FileOutputStream(new File(dir, "device_id"))) {
            out.write("garbage".getBytes());
        }
        MirrorIdentity identity = MirrorIdentity.open(dir, new Random(3));
        assertEquals(6, identity.hardwareAddress().length);
        assertEquals(identity.deviceId(), MirrorIdentity.open(dir, new Random(4)).deviceId());
    }

    @Test
    public void portIsRemembered() throws IOException {
        File dir = new File(temp.getRoot(), "mirror");
        MirrorIdentity identity = MirrorIdentity.open(dir, new Random(1));
        assertEquals(0, identity.preferredPort());
        identity.savePort(7000);
        assertEquals(7000, MirrorIdentity.open(dir).preferredPort());
        identity.savePort(70000);
        identity.savePort(-1);
        assertEquals(7000, identity.preferredPort());
    }

    @Test
    public void nsdFailuresRetryTwiceThenFallBack() {
        // NsdManager.FAILURE_INTERNAL_ERROR = 0, FAILURE_ALREADY_ACTIVE = 3, FAILURE_MAX_LIMIT = 4
        assertEquals(MirrorAdvertiser.Step.RETRY, MirrorAdvertiser.afterFailure(null, 0));
        assertEquals(MirrorAdvertiser.Step.RETRY, MirrorAdvertiser.afterFailure(0, 1));
        assertEquals(MirrorAdvertiser.Step.RETRY, MirrorAdvertiser.afterFailure(3, 0));
        assertEquals(MirrorAdvertiser.Step.OWN_RESPONDER, MirrorAdvertiser.afterFailure(0, 2));
        assertEquals(MirrorAdvertiser.Step.OWN_RESPONDER, MirrorAdvertiser.afterFailure(null, 2));
        assertEquals(MirrorAdvertiser.Step.OWN_RESPONDER, MirrorAdvertiser.afterFailure(4, 0));
    }

    @Test
    public void advertisedServices() {
        byte[] hw = {0x02, 0x00, 0x00, 0x00, 0x00, 0x01};
        List<MdnsService> services = MirrorAdvertiser.services("Nimovo TV", hw, 7100,
                TxtRecord.parse(TxtRecordTest.airplayRecord()), TxtRecord.parse(TxtRecordTest.raopRecord()));
        assertEquals(2, services.size());
        assertEquals("_airplay._tcp", services.get(0).type);
        assertEquals("Nimovo TV", services.get(0).instance);
        assertEquals("_raop._tcp", services.get(1).type);
        assertEquals("020000000001@Nimovo TV", services.get(1).instance);
        assertEquals("Nimovo TV._airplay._tcp.local", services.get(0).fullName());
        assertEquals(7100, services.get(1).port);
    }
}
