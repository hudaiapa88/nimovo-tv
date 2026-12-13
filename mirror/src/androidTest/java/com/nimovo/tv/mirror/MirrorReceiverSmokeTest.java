// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 Apadev
package com.nimovo.tv.mirror;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.app.Instrumentation;
import android.content.Context;

import androidx.test.platform.app.InstrumentationRegistry;

import java.io.File;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.Test;

/**
 * On a device or emulator: the receiver starts, answers GET /info, NSD (or the own responder)
 * announces it, and it stops cleanly, also when started and stopped several times in a row.
 * No iPhone needed. Run: gradlew :mirror:connectedDebugAndroidTest (ANDROID_SERIAL picks the
 * device).
 */
public class MirrorReceiverSmokeTest {
    private final Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();
    private final Context context = instrumentation.getTargetContext();

    private static final class Events implements MirrorReceiver.Listener {
        final CountDownLatch advertised = new CountDownLatch(1);
        final AtomicReference<String> failure = new AtomicReference<>();
        final AtomicBoolean own = new AtomicBoolean();

        @Override
        public void onMirrorStarted(int width, int height, boolean hevc) {
        }

        @Override
        public void onMirrorFrame(ByteBuffer data, int size, int configSize, long ptsUs, int flags) {
        }

        @Override
        public void onMirrorEnded(boolean lost) {
        }

        @Override
        public void onAdvertised(boolean ownResponder) {
            own.set(ownResponder);
            advertised.countDown();
        }

        @Override
        public void onReceiverFailed(String reason) {
            failure.set(reason);
            advertised.countDown();
        }
    }

    private static int threadCount() {
        String[] tasks = new File("/proc/self/task").list();
        return tasks == null ? -1 : tasks.length;
    }

    @Test
    public void nativeLibraryLoadsAndThreadsDetach() {
        assertTrue("libnimovo_mirror.so", MirrorReceiver.available());
        MirrorNative.testThreadExit();
    }

    @Test
    public void hevcProbeRuns() {
        HevcSupport support = HevcProbe.detect(context);
        assertNotNull(support);
        MirrorProfile profile = MirrorProfile.detect(context, false);
        assertTrue(profile.width >= 640 && profile.height >= 360);
        assertTrue(profile.maxFps >= MirrorProfile.MIN_FPS && profile.maxFps <= MirrorProfile.MAX_FPS);
    }

    @Test
    public void receiverStartsAnswersAnnouncesAndStops() throws Exception {
        assertTrue(MirrorReceiver.available());
        int threadsBefore = threadCount();
        Events events = new Events();
        MirrorReceiver receiver = new MirrorReceiver(context, events);
        MirrorProfile profile = MirrorProfile.decide(HevcSupport.NONE, 1920, 1080, 60f, false);
        AtomicBoolean started = new AtomicBoolean();
        instrumentation.runOnMainSync(() -> started.set(receiver.start(new MirrorReceiver.Config()
                .name("Nimovo TV Smoke AirPlay").access(MirrorNative.ACCESS_PIN).profile(profile))));
        try {
            assertTrue("started", started.get());
            assertEquals("Nimovo TV Smoke", receiver.advertisedName());
            int port = receiver.port();
            assertTrue("port " + port, port > 0);

            TxtRecord airplay = TxtRecord.parse(MirrorNative.txtRecord(MirrorNative.SERVICE_AIRPLAY));
            TxtRecord raop = TxtRecord.parse(MirrorNative.txtRecord(MirrorNative.SERVICE_RAOP));
            assertNotNull(airplay.get("deviceid"));
            assertNotNull(airplay.get("features"));
            assertEquals(64, airplay.get("pk").length());
            assertEquals(airplay.get("pk"), raop.get("pk"));
            assertEquals("true", airplay.get("pw"));
            assertTrue(airplay.problems().toString(), airplay.problems().isEmpty());
            assertTrue(raop.problems().toString(), raop.problems().isEmpty());

            // GET /info over RTSP, as an iPhone does before it lists the TV.
            try (Socket socket = new Socket()) {
                socket.connect(new InetSocketAddress("127.0.0.1", port), 3000);
                socket.setSoTimeout(5000);
                OutputStream out = socket.getOutputStream();
                out.write("GET /info RTSP/1.0\r\nCSeq: 1\r\nContent-Length: 0\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
                out.flush();
                InputStream in = socket.getInputStream();
                byte[] head = new byte[15];
                int read = 0;
                while (read < head.length) {
                    int n = in.read(head, read, head.length - read);
                    if (n < 0) break;
                    read += n;
                }
                assertEquals("RTSP/1.0 200 OK", new String(head, 0, read, StandardCharsets.US_ASCII));
            }

            assertTrue("announced within 30 s", events.advertised.await(30, TimeUnit.SECONDS));
            assertEquals(null, events.failure.get());
        } finally {
            instrumentation.runOnMainSync(receiver::stop);
        }
        assertFalse(MirrorNative.isRunning());
        assertEquals(0, receiver.port());

        // Five quick restarts must not leak threads or ports.
        for (int i = 0; i < 5; i++) {
            AtomicBoolean ok = new AtomicBoolean();
            instrumentation.runOnMainSync(() -> ok.set(receiver.start(new MirrorReceiver.Config()
                    .name("Nimovo TV Smoke").access(MirrorNative.ACCESS_OPEN).profile(profile))));
            assertTrue("restart " + i, ok.get());
            instrumentation.runOnMainSync(receiver::stop);
        }
        Thread.sleep(1000);
        int threadsAfter = threadCount();
        // The io executor and the NSD binder threads may stay; protocol threads must not pile up.
        assertTrue("threads " + threadsBefore + " -> " + threadsAfter, threadsAfter <= threadsBefore + 6);
    }
}
