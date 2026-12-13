// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 Apadev
package com.nimovo.tv.mirror;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Random;

/**
 * The receiver's stable identity in one private directory (the app's filesDir/mirror):
 * <ul>
 *   <li>{@code device_id}: a random, locally administered 6-byte address made once. Senders
 *       key their pairing and cached port to it, so it must not change.</li>
 *   <li>{@code identity.key}: UxPlay's Ed25519 key file (UxPlay creates and reads it).</li>
 *   <li>{@code port}: the last TCP port, reused when free (iPhones cache it).</li>
 *   <li>{@code paired_senders}: {@link PairedSenders}.</li>
 * </ul>
 * Pure Java (unit tested on the JVM).
 */
public final class MirrorIdentity {
    private final File dir;
    private final byte[] hardwareAddress;

    private MirrorIdentity(File dir, byte[] hardwareAddress) {
        this.dir = dir;
        this.hardwareAddress = hardwareAddress;
    }

    /** Opens (and on first use creates) the identity in {@code dir}. */
    public static MirrorIdentity open(File dir) throws IOException {
        return open(dir, new SecureRandom());
    }

    static MirrorIdentity open(File dir, Random random) throws IOException {
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("cannot create " + dir);
        File idFile = new File(dir, "device_id");
        byte[] address = MirrorNames.parseHardwareAddress(readText(idFile));
        if (address == null) {
            address = MirrorNames.newHardwareAddress(random);
            writeText(idFile, MirrorNames.deviceIdText(address));
        }
        return new MirrorIdentity(dir, address);
    }

    public byte[] hardwareAddress() {
        return hardwareAddress.clone();
    }

    /** "02:AB:CD:EF:01:23". */
    public String deviceId() {
        return MirrorNames.deviceIdText(hardwareAddress);
    }

    public File keyFile() {
        return new File(dir, "identity.key");
    }

    public File pairedSendersFile() {
        return new File(dir, "paired_senders");
    }

    /** The last port, or 0. */
    public int preferredPort() {
        try {
            int port = Integer.parseInt(readText(new File(dir, "port")).trim());
            return port > 0 && port <= 65535 ? port : 0;
        } catch (RuntimeException e) {
            return 0;
        }
    }

    public void savePort(int port) {
        if (port <= 0 || port > 65535 || port == preferredPort()) return;
        try {
            writeText(new File(dir, "port"), Integer.toString(port));
        } catch (IOException ignored) {
            // only a convenience for senders with a cached port
        }
    }

    private static String readText(File file) {
        if (!file.isFile() || file.length() > 4096) return "";
        try (InputStream in = new FileInputStream(file)) {
            byte[] data = new byte[(int) file.length()];
            int read = 0;
            while (read < data.length) {
                int n = in.read(data, read, data.length - read);
                if (n < 0) break;
                read += n;
            }
            return new String(data, 0, read, StandardCharsets.UTF_8).trim();
        } catch (IOException e) {
            return "";
        }
    }

    private static void writeText(File file, String text) throws IOException {
        try (OutputStream out = new FileOutputStream(file)) {
            out.write(text.getBytes(StandardCharsets.UTF_8));
        }
    }
}
