// SPDX-License-Identifier: GPL-3.0-only
// Copyright (c) 2026 Apadev
// Derived from CastBay app/.../service/AirPlayDiscoveryAdvertiser.kt and DiscoveryRecovery.kt
// (https://github.com/weenas/castbay @ b56aeed, GPL-3.0, (c) CastBay contributors), ported to
// Java. Changes: the TXT records come from the native receiver (deviceid included there), no
// discovery-only probe socket, no diagnostics singleton, reannounce() for network changes.
package com.nimovo.tv.mirror;

import android.content.Context;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Publishes the receiver's two DNS-SD services, {@code _airplay._tcp} ("<name>") and
 * {@code _raop._tcp} ("<12 hex>@<name>"), with NsdManager. When NsdManager fails or never
 * answers it retries twice, then announces the services with the own responder
 * ({@link MdnsResponder}); {@code forceOwnResponder} skips NsdManager (the hidden discovery
 * mode for boxes where it misbehaves without failing, jq #101).
 *
 * <p>Main thread only. The listener is called on the main thread.
 */
public final class MirrorAdvertiser {
    public static final String TYPE_AIRPLAY = "_airplay._tcp";
    public static final String TYPE_RAOP = "_raop._tcp";
    /** NsdManager did not confirm both registrations in this time: retry or fall back. */
    static final long REGISTER_TIMEOUT_MS = 8_000;
    static final long RETRY_DELAY_MS = 1_500;
    static final int MAX_RETRIES = 2;

    private static final String TAG = "NimovoMirror";

    public interface Listener {
        /** Both services are announced; {@code ownResponder}: by the app's own responder. */
        void onAdvertised(boolean ownResponder);

        /** Neither NsdManager nor the own responder could announce the services. */
        void onAdvertiseFailed(String reason);
    }

    /** What to do after a failed or unanswered registration. */
    enum Step { RETRY, OWN_RESPONDER }

    /**
     * @param errorCode NsdManager's, or null when it did not answer in time
     * @param retries retries made so far
     */
    static Step afterFailure(Integer errorCode, int retries) {
        boolean retryable = errorCode == null
                || errorCode == NsdManager.FAILURE_INTERNAL_ERROR
                || errorCode == NsdManager.FAILURE_ALREADY_ACTIVE;
        return retries < MAX_RETRIES && retryable ? Step.RETRY : Step.OWN_RESPONDER;
    }

    private final Context appContext;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final MdnsResponder responder;
    private final List<NsdManager.RegistrationListener> registrations = new ArrayList<>();
    private final Set<String> registered = new HashSet<>();
    private NsdManager nsd;
    private Listener listener;
    private List<MdnsService> services;
    private String host;
    private boolean running;
    private boolean ownActive;
    private boolean ready;
    private int retries;
    /** Bumped by every start and stop; a fallback posted by an older start then does nothing. */
    private int startGen;

    /** NsdManager sometimes never answers when the same names were withdrawn a moment ago. */
    private final Runnable watchdog = this::onRegisterTimeout;

    public MirrorAdvertiser(Context context) {
        appContext = context.getApplicationContext();
        responder = new MdnsResponder(appContext);
    }

    /** The two services for a receiver listening on {@code port}. */
    public static List<MdnsService> services(String name, byte[] hardwareAddress, int port,
            TxtRecord airplay, TxtRecord raop) {
        List<MdnsService> list = new ArrayList<>();
        list.add(new MdnsService(TYPE_AIRPLAY, name, port, airplay));
        list.add(new MdnsService(TYPE_RAOP, MirrorNames.raopInstance(hardwareAddress, name), port, raop));
        return list;
    }

    public boolean isRunning() {
        return running;
    }

    public boolean usesOwnResponder() {
        return ownActive;
    }

    /**
     * Starts announcing. {@code name} must already be a valid label ({@link MirrorNames}).
     * Returns false when nothing could be started (the listener is not called then).
     */
    public boolean start(String name, byte[] hardwareAddress, int port, TxtRecord airplay, TxtRecord raop,
            boolean forceOwnResponder, Listener listener) {
        stop();
        final int gen = ++startGen;
        this.listener = listener;
        this.services = services(name, hardwareAddress, port, airplay, raop);
        this.host = MirrorNames.hostLabel(hardwareAddress);
        running = true;
        retries = 0;
        ready = false;
        if (forceOwnResponder) {
            main.post(() -> {
                if (gen == startGen) startOwnResponder("forced (discovery mode)");
            });
            return true;
        }
        nsd = (NsdManager) appContext.getSystemService(Context.NSD_SERVICE);
        if (nsd == null) {
            main.post(() -> {
                if (gen == startGen) startOwnResponder("no NsdManager");
            });
            return true;
        }
        registerAll();
        return true;
    }

    /** Withdraws the services. Safe to call when not running. */
    public void stop() {
        startGen++;
        running = false;
        main.removeCallbacks(watchdog);
        responder.stop();
        ownActive = false;
        unregisterAll();
        listener = null;
        services = null;
        ready = false;
    }

    /**
     * Announces again after a network change: the old announcement may be gone from the network
     * (mDNS offload cleared it) and iPhones would not find the TV.
     */
    public void reannounce() {
        if (!running || services == null) return;
        if (ownActive) {
            responder.reannounce();
            return;
        }
        main.removeCallbacks(watchdog);
        unregisterAll();
        retries = 0;
        ready = false;
        registerAll();
    }

    private void registerAll() {
        for (MdnsService service : services) register(service);
        main.postDelayed(watchdog, REGISTER_TIMEOUT_MS);
    }

    private void onRegisterTimeout() {
        if (!running || ownActive || registered.size() == services.size()) return;
        if (afterFailure(null, retries) == Step.OWN_RESPONDER) {
            startOwnResponder("NsdManager did not answer after " + retries + " retries");
            return;
        }
        retries++;
        Log.i(TAG, "Registering is slow, trying again (" + retries + ")");
        unregisterAll();
        registerAll();
    }

    private void register(MdnsService service) {
        NsdServiceInfo info = new NsdServiceInfo();
        info.setServiceName(service.instance);
        info.setServiceType(service.type);
        info.setPort(service.port);
        for (Map.Entry<String, String> e : service.txt.entries().entrySet()) {
            try {
                info.setAttribute(e.getKey(), e.getValue());
            } catch (IllegalArgumentException error) {
                Log.w(TAG, "TXT " + e.getKey() + " refused by NsdServiceInfo: " + error.getMessage());
            }
        }
        NsdManager.RegistrationListener registration = new NsdManager.RegistrationListener() {
            @Override
            public void onServiceRegistered(NsdServiceInfo serviceInfo) {
                main.post(() -> {
                    if (!running || ownActive || !registrations.contains(this)) return;
                    Log.i(TAG, "Registered " + service.type + " as " + serviceInfo.getServiceName()
                            + " on port " + service.port);
                    registered.add(service.type);
                    if (registered.size() == services.size() && !ready) {
                        ready = true;
                        main.removeCallbacks(watchdog);
                        if (listener != null) listener.onAdvertised(false);
                    }
                });
            }

            @Override
            public void onRegistrationFailed(NsdServiceInfo serviceInfo, int errorCode) {
                main.post(() -> {
                    if (!running || ownActive || !registrations.contains(this)) return;
                    if (afterFailure(errorCode, retries) == Step.RETRY) {
                        Log.i(TAG, "Registering " + service.type + " failed (NsdManager code " + errorCode
                                + "), will try again");
                        main.removeCallbacks(watchdog);
                        main.postDelayed(watchdog, RETRY_DELAY_MS);
                        return;
                    }
                    startOwnResponder("NsdManager failed (" + service.type + ", code " + errorCode + ")");
                });
            }

            @Override
            public void onServiceUnregistered(NsdServiceInfo serviceInfo) {
            }

            @Override
            public void onUnregistrationFailed(NsdServiceInfo serviceInfo, int errorCode) {
                Log.w(TAG, "Could not unregister " + service.type + ": " + errorCode);
            }
        };
        registrations.add(registration);
        try {
            nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, registration);
        } catch (RuntimeException error) {
            Log.w(TAG, "registerService threw for " + service.type, error);
            registrations.remove(registration);
            final int gen = startGen;
            main.post(() -> {
                if (gen == startGen && running && !ownActive) startOwnResponder("registerService threw: " + error.getMessage());
            });
        }
    }

    private void unregisterAll() {
        if (nsd != null) {
            for (NsdManager.RegistrationListener registration : registrations) {
                try {
                    nsd.unregisterService(registration);
                } catch (RuntimeException ignored) {
                    // not registered (yet): nothing to withdraw
                }
            }
        }
        registrations.clear();
        registered.clear();
    }

    private void startOwnResponder(String reason) {
        if (!running || ownActive || services == null) return;
        main.removeCallbacks(watchdog);
        unregisterAll();
        Log.i(TAG, "Announcing as " + host + ".local by itself because: " + reason);
        if (!responder.start(host, services)) {
            Listener l = listener;
            running = false;
            if (l != null) l.onAdvertiseFailed("own responder failed after: " + reason);
            return;
        }
        ownActive = true;
        ready = true;
        if (listener != null) listener.onAdvertised(true);
    }
}
