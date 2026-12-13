// SPDX-License-Identifier: GPL-3.0-only
// Copyright (c) 2026 Apadev
// Derived from CastBay app/.../service/MdnsResponder.kt (https://github.com/weenas/castbay
// @ b56aeed, GPL-3.0, (c) CastBay contributors), ported to Java. Changes: no diagnostics
// singleton; IPv4 interfaces only, as there.
package com.nimovo.tv.mirror;

import android.content.Context;
import android.net.wifi.WifiManager;
import android.util.Log;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.MulticastSocket;
import java.net.NetworkInterface;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Announces the receiver's DNS-SD services by itself, for TV boxes whose NsdManager answers
 * "internal error" or never answers (CastBay #214, #239). {@link MirrorAdvertiser} starts it
 * only after Android's own registration failed (or when forced), so the two never announce the
 * same names together.
 */
final class MdnsResponder {
    private static final String TAG = "NimovoMirror";
    private static final int PORT = 5353;
    private static final String GROUP_ADDRESS = "224.0.0.251";
    /** Many hosts ask at once; one answer per 100 ms is enough for all of them. */
    private static final long MIN_REPLY_GAP_MS = 100;

    private final Context appContext;
    private volatile MulticastSocket socket;
    private WifiManager.MulticastLock lock;
    private MdnsZone zone;

    MdnsResponder(Context context) {
        this.appContext = context.getApplicationContext();
    }

    boolean running() {
        return socket != null;
    }

    /** Starts answering for {@code services}; false when no multicast socket could be opened. */
    synchronized boolean start(String host, List<MdnsService> services) {
        if (socket != null) return true;
        try {
            InetAddress group = InetAddress.getByName(GROUP_ADDRESS);
            WifiManager wifi = (WifiManager) appContext.getSystemService(Context.WIFI_SERVICE);
            if (wifi != null) {
                lock = wifi.createMulticastLock("NimovoMirror-mDNS-own");
                lock.setReferenceCounted(false);
                lock.acquire();
            }
            MulticastSocket s = new MulticastSocket(null);
            s.setReuseAddress(true);
            s.bind(new InetSocketAddress(PORT));
            s.setTimeToLive(255);
            s.setSoTimeout(0);
            int joined = 0;
            for (NetworkInterface nic : interfaces()) {
                try {
                    s.joinGroup(new InetSocketAddress(group, PORT), nic);
                    joined++;
                } catch (IOException ignored) {
                    // another interface may work
                }
            }
            if (joined == 0) {
                s.close();
                throw new IOException("no network interface to announce on");
            }
            MdnsZone z = new MdnsZone(host, MdnsResponder::addresses, services);
            socket = s;
            zone = z;
            Thread listen = new Thread(() -> listen(s, z, group), "NimovoMirror-mDNS");
            listen.setDaemon(true);
            listen.start();
            Thread announce = new Thread(() -> announce(s, z, group), "NimovoMirror-mDNS-announce");
            announce.setDaemon(true);
            announce.start();
            Log.i(TAG, "Announcing " + services.size() + " services by itself (no NsdManager)");
            return true;
        } catch (Exception error) {
            Log.e(TAG, "Could not start the own mDNS responder", error);
            stop();
            return false;
        }
    }

    synchronized void stop() {
        MulticastSocket s = socket;
        MdnsZone z = zone;
        // Tell the network the services are gone, so phones drop them from their list.
        if (s != null && z != null) {
            try {
                send(s, z.announcement(0), InetAddress.getByName(GROUP_ADDRESS));
            } catch (Exception ignored) {
            }
        }
        socket = null;
        zone = null;
        if (s != null) s.close();
        if (lock != null && lock.isHeld()) lock.release();
        lock = null;
    }

    /** Announces again (the network changed): three times, as RFC 6762 §8.3 says. */
    void reannounce() {
        MulticastSocket s = socket;
        MdnsZone z = zone;
        if (s == null || z == null) return;
        Thread announce = new Thread(() -> {
            try {
                announce(s, z, InetAddress.getByName(GROUP_ADDRESS));
            } catch (IOException ignored) {
            }
        }, "NimovoMirror-mDNS-announce");
        announce.setDaemon(true);
        announce.start();
    }

    private void announce(MulticastSocket s, MdnsZone z, InetAddress group) {
        // Three times, one second apart, so one lost packet does not hide the receiver.
        for (long delayMs : new long[]{0, 1000, 2000}) {
            try {
                Thread.sleep(delayMs);
            } catch (InterruptedException e) {
                return;
            }
            if (socket != s) return;
            try {
                send(s, z.announcement(MdnsZone.TTL_RECORD), group);
            } catch (Exception ignored) {
            }
        }
    }

    private void listen(MulticastSocket s, MdnsZone z, InetAddress group) {
        byte[] buffer = new byte[9000];
        long lastReply = 0;
        while (socket == s) {
            try {
                DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
                s.receive(packet);
                byte[] query = new byte[packet.getLength()];
                System.arraycopy(packet.getData(), packet.getOffset(), query, 0, query.length);
                byte[] reply = z.answer(query);
                if (reply == null) continue;
                long now = System.nanoTime() / 1_000_000;
                if (now - lastReply < MIN_REPLY_GAP_MS) continue;
                lastReply = now;
                send(s, reply, group);
            } catch (Exception error) {
                if (socket != s) return;
                Log.w(TAG, "mDNS receive: " + error.getMessage());
            }
        }
    }

    /** Multicasts {@code data} on every interface that is up (usually one). */
    private static void send(MulticastSocket s, byte[] data, InetAddress group) {
        DatagramPacket packet = new DatagramPacket(data, data.length, group, PORT);
        for (NetworkInterface nic : interfaces()) {
            try {
                s.setNetworkInterface(nic);
                s.send(packet);
            } catch (IOException ignored) {
            }
        }
    }

    private static List<NetworkInterface> interfaces() {
        List<NetworkInterface> result = new ArrayList<>();
        try {
            for (NetworkInterface nic : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!nic.isUp() || nic.isLoopback() || !nic.supportsMulticast() || nic.isPointToPoint()) continue;
                for (InetAddress address : Collections.list(nic.getInetAddresses())) {
                    if (address instanceof Inet4Address && !address.isLinkLocalAddress()) {
                        result.add(nic);
                        break;
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return result;
    }

    private static List<byte[]> addresses() {
        List<byte[]> result = new ArrayList<>();
        for (NetworkInterface nic : interfaces()) {
            for (InetAddress address : Collections.list(nic.getInetAddresses())) {
                if (address instanceof Inet4Address && !address.isLinkLocalAddress()) {
                    result.add(address.getAddress());
                }
            }
        }
        return result;
    }
}
