// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 Apadev
package com.nimovo.tv.mirror;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import android.app.Instrumentation;
import android.content.Context;

import androidx.test.platform.app.InstrumentationRegistry;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

import org.junit.After;
import org.junit.Test;

/**
 * On a device or emulator: in PIN mode a LAN client that never paired by PIN cannot get past
 * pairing (patches/0004-pin-access-requires-verified-pairing.patch). It speaks the RTSP requests
 * a custom client could send: legacy pair-setup, SETUP with no pairing, and pair-verify with an
 * unknown key, twice on one connection (the second attempt used to skip the check). Open mode
 * is the control: there legacy pair-setup is answered. No iPhone needed.
 * Run: gradlew :mirror:connectedDebugAndroidTest
 */
public class MirrorPinAccessTest {
    private final Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();
    private final Context context = instrumentation.getTargetContext();
    private MirrorReceiver receiver;

    private static final class Quiet implements MirrorReceiver.Listener {
        @Override
        public void onMirrorStarted(int width, int height, boolean hevc) {
        }

        @Override
        public void onMirrorFrame(ByteBuffer data, int size, int configSize, long ptsUs, int flags) {
        }

        @Override
        public void onMirrorEnded(boolean lost) {
        }
    }

    private static final class Reply {
        final int status;
        final byte[] body;

        Reply(int status, byte[] body) {
            this.status = status;
            this.body = body;
        }
    }

    private int start(int access) {
        assertTrue(MirrorReceiver.available());
        receiver = new MirrorReceiver(context, new Quiet());
        MirrorProfile profile = MirrorProfile.decide(HevcSupport.NONE, 1920, 1080, 60f, false);
        AtomicBoolean started = new AtomicBoolean();
        instrumentation.runOnMainSync(() -> started.set(receiver.start(new MirrorReceiver.Config()
                .name("Nimovo TV Pin Test").access(access).profile(profile))));
        assertTrue("started", started.get());
        return receiver.port();
    }

    @After
    public void stop() {
        if (receiver != null) instrumentation.runOnMainSync(receiver::stop);
    }

    private static Socket connect(int port) throws IOException {
        Socket socket = new Socket();
        socket.connect(new InetSocketAddress("127.0.0.1", port), 3000);
        socket.setSoTimeout(5000);
        return socket;
    }

    private static Reply request(Socket socket, String method, String url, int cseq, String type, byte[] body)
            throws IOException {
        String head = String.format(Locale.ROOT, "%s %s RTSP/1.0\r\nCSeq: %d\r\nContent-Type: %s\r\n"
                + "Content-Length: %d\r\nUser-Agent: NimovoPinTest/1.0\r\n\r\n", method, url, cseq, type, body.length);
        OutputStream out = socket.getOutputStream();
        out.write(head.getBytes(StandardCharsets.US_ASCII));
        out.write(body);
        out.flush();
        InputStream in = socket.getInputStream();
        ByteArrayOutputStream headBytes = new ByteArrayOutputStream();
        int last4 = 0;
        while (last4 != 0x0d0a0d0a) { // "\r\n\r\n" ends the header
            int b = in.read();
            if (b < 0) throw new IOException("closed before the reply ended: " + headBytes);
            headBytes.write(b);
            last4 = (last4 << 8) | b;
        }
        String[] lines = headBytes.toString("US-ASCII").split("\r\n");
        int status = Integer.parseInt(lines[0].split(" ")[1]);
        int length = 0;
        for (String line : lines) {
            if (line.toLowerCase(Locale.ROOT).startsWith("content-length:")) {
                length = Integer.parseInt(line.substring(15).trim());
            }
        }
        byte[] reply = new byte[length];
        int read = 0;
        while (read < length) {
            int n = in.read(reply, read, length - read);
            if (n < 0) throw new IOException("closed in the body");
            read += n;
        }
        return new Reply(status, reply);
    }

    private static byte[] random(int size) {
        byte[] bytes = new byte[size];
        new SecureRandom().nextBytes(bytes);
        return bytes;
    }

    /** pair-verify step 1: flag 1, three zero bytes, an X25519 key and an Ed25519 key. */
    private static byte[] verifyStep1() {
        byte[] data = random(4 + 32 + 32);
        data[0] = 1;
        data[1] = data[2] = data[3] = 0;
        return data;
    }

    @Test
    public void pinModeRefusesLegacyPairSetup() throws Exception {
        int port = start(MirrorNative.ACCESS_PIN);
        try (Socket socket = connect(port)) {
            Reply reply = request(socket, "POST", "/pair-setup", 1, "application/octet-stream", random(32));
            assertEquals(403, reply.status);
            assertEquals(0, reply.body.length);
        }
    }

    @Test
    public void pinModeRefusesSetupWithoutPairing() throws Exception {
        int port = start(MirrorNative.ACCESS_PIN);
        try (Socket socket = connect(port)) {
            Reply reply = request(socket, "SETUP", "rtsp://127.0.0.1/1234567890", 1,
                    "application/x-apple-binary-plist", new byte[0]);
            assertEquals(403, reply.status);
        }
    }

    @Test
    public void pinModeRefusesUnknownKeyOnEveryPairVerify() throws Exception {
        int port = start(MirrorNative.ACCESS_PIN);
        try (Socket socket = connect(port)) {
            // An admitted key gets 32 + 64 bytes (our key and signature); a refused one nothing.
            Reply first = request(socket, "POST", "/pair-verify", 1, "application/octet-stream", verifyStep1());
            assertEquals(0, first.body.length);
            Reply second = request(socket, "POST", "/pair-verify", 2, "application/octet-stream", verifyStep1());
            assertEquals("a second attempt must not skip the check", 0, second.body.length);
            Reply setup = request(socket, "SETUP", "rtsp://127.0.0.1/1234567890", 3,
                    "application/x-apple-binary-plist", new byte[0]);
            assertEquals(403, setup.status);
        }
    }

    @Test
    public void openModeStillAnswersLegacyPairSetup() throws Exception {
        int port = start(MirrorNative.ACCESS_OPEN);
        try (Socket socket = connect(port)) {
            Reply reply = request(socket, "POST", "/pair-setup", 1, "application/octet-stream", random(32));
            assertEquals(200, reply.status);
            assertEquals(32, reply.body.length);
            Reply verify = request(socket, "POST", "/pair-verify", 2, "application/octet-stream", verifyStep1());
            assertEquals(96, verify.body.length);
        }
    }
}
