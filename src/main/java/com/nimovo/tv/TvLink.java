// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 Apadev
package com.nimovo.tv;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.HandlerThread;
import android.util.Base64;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * This TV's place on nimovo.store (ADR-058): it registers once (id, secret and stream key kept on the TV), reports
 * its addresses every 30 s (every 4 s while the screen shows a pairing code, so a family's pairing shows within
 * seconds), shows the pairing code and QR the server gives an unpaired TV, and checks the session tokens a
 * browser brings (HMAC-SHA256 under the stream key, the same bytes as the server's TvRules). Network calls run on
 * its own thread; the listener hears on that thread.
 */
final class TvLink {
	interface Listener {
		/** Whether a family has this TV; an unpaired TV also gets the code and QR link to show (empty when paired). */
		void onPairing(boolean paired, String code, String qrUrl);

		/** "Remove from the family" finished: removed, or the server could not be reached. */
		void onUnpaired(boolean removed);
	}

	static final String SITE = "https://nimovo.store";
	private static final String TAG = "NimovoTv";
	private static final String PREFS = "nimovo_tv_link";
	private static final long BEAT_MS = 30_000;
	/** While a code is on screen (ADR-058 amendment 1). */
	private static final long WAITING_BEAT_MS = 4_000;
	private static final long RETRY_MS = 15_000;

	private final Context context;
	private final Listener listener;
	private final String name;
	private final int port;
	private HandlerThread thread;
	private Handler work;
	private volatile String id;
	private volatile String secret;
	private volatile byte[] streamKey;
	private volatile boolean paired;
	private volatile boolean codeShown;
	private final Runnable beatTask = this::beat;

	TvLink(Context context, Listener listener, String name, int port) {
		this.context = context;
		this.listener = listener;
		this.name = name;
		this.port = port;
		SharedPreferences prefs = prefs();
		id = prefs.getString("id", null);
		secret = prefs.getString("secret", null);
		String key = prefs.getString("key", null);
		streamKey = key == null ? null : Base64.decode(key, Base64.NO_WRAP);
	}

	void start() {
		thread = new HandlerThread("NimovoTvLink");
		thread.start();
		work = new Handler(thread.getLooper());
		work.post(beatTask);
	}

	void stop() {
		if (thread != null) {
			thread.quitSafely();
			thread = null;
			work = null;
		}
	}

	/** Report now (the network came back). */
	void beatNow() {
		Handler h = work;
		if (h != null) {
			h.removeCallbacks(beatTask);
			h.post(beatTask);
		}
	}

	/** The waiting screen shows the code (or stopped showing it): poll fast only meanwhile. */
	void setCodeShown(boolean shown) {
		boolean was = codeShown;
		codeShown = shown;
		Handler h = work;
		if (shown && !was && !paired && h != null) {
			h.removeCallbacks(beatTask);
			h.postDelayed(beatTask, WAITING_BEAT_MS);
		}
	}

	/** "Remove from the family" from the TV's menu, after the viewer confirmed it. */
	void forget() {
		Handler h = work;
		if (h == null || id == null) {
			listener.onUnpaired(false);
			return;
		}
		h.post(() -> {
			boolean removed;
			try {
				call("DELETE", "/api/tv/devices/" + id + "/pairing", null);
				removed = true;
			} catch (Exception error) {
				Log.w(TAG, "unpair failed", error);
				removed = false;
			}
			listener.onUnpaired(removed);
			if (removed) {
				// the new code at once, not at the next 30 s beat
				h.removeCallbacks(beatTask);
				h.post(beatTask);
			}
		});
	}

	/** True when a browser's token is for this TV, unexpired and signed with its key. */
	boolean verify(String token) {
		return verify(token, id, streamKey, System.currentTimeMillis() / 1000);
	}

	static boolean verify(String token, String tvId, byte[] key, long nowSeconds) {
		if (token == null || tvId == null || key == null) {
			return false;
		}
		String[] parts = token.split("\\.");
		if (parts.length != 4 || !parts[0].equals(tvId)) {
			return false;
		}
		try {
			if (nowSeconds > Long.parseLong(parts[1])) {
				return false;
			}
			byte[] sig = Base64.decode(parts[3], Base64.URL_SAFE | Base64.NO_PADDING | Base64.NO_WRAP);
			Mac mac = Mac.getInstance("HmacSHA256");
			mac.init(new SecretKeySpec(key, "HmacSHA256"));
			byte[] expected = mac.doFinal((parts[0] + "." + parts[1] + "." + parts[2]).getBytes(StandardCharsets.UTF_8));
			return MessageDigest.isEqual(sig, expected);
		} catch (Exception error) {
			return false;
		}
	}

	private void beat() {
		long next = BEAT_MS;
		try {
			JSONObject pairing;
			if (id == null || secret == null) {
				JSONObject made = call("POST", "/api/tv/devices", body());
				id = made.getString("id");
				secret = made.getString("secret");
				streamKey = Base64.decode(made.getString("stream_key"), Base64.NO_WRAP);
				prefs().edit().putString("id", id).putString("secret", secret)
						.putString("key", made.getString("stream_key")).apply();
				pairing = made.getJSONObject("pairing");
			} else {
				pairing = call("POST", "/api/tv/devices/" + id + "/heartbeat", body());
			}
			paired = pairing.optBoolean("paired");
			if (paired) {
				listener.onPairing(true, "", "");
			} else {
				String token = text(pairing, "token");
				listener.onPairing(false, text(pairing, "code"),
						token.isEmpty() ? SITE + "/tv" : SITE + "/tv?k=" + token);
				next = codeShown ? WAITING_BEAT_MS : BEAT_MS;
			}
		} catch (Unauthorized gone) {
			// the server forgot this TV (or its secret changed): register again
			prefs().edit().clear().apply();
			id = null;
			secret = null;
			streamKey = null;
			next = 1000;
		} catch (Exception error) {
			Log.w(TAG, "nimovo.store unreachable: " + error);
			next = RETRY_MS;
		}
		Handler h = work;
		if (h != null) {
			h.removeCallbacks(beatTask);
			h.postDelayed(beatTask, next);
		}
	}

	/** A JSON string field, "" when missing or null (optString would turn null into "null"). */
	private static String text(JSONObject json, String key) {
		return json.isNull(key) ? "" : json.optString(key, "");
	}

	private JSONObject body() throws Exception {
		JSONObject body = new JSONObject();
		body.put("name", name);
		JSONArray addresses = new JSONArray();
		for (String a : StreamReceiver.ipv4Addresses().split(",")) {
			if (!a.isEmpty()) {
				addresses.put(a);
			}
		}
		body.put("addresses", addresses);
		body.put("port", port);
		return body;
	}

	private static final class Unauthorized extends Exception {
	}

	private JSONObject call(String method, String path, JSONObject body) throws Exception {
		HttpURLConnection http = (HttpURLConnection) new URL(SITE + path).openConnection();
		http.setRequestMethod(method);
		http.setConnectTimeout(8000);
		http.setReadTimeout(8000);
		http.setRequestProperty("Accept", "application/json");
		if (secret != null) {
			http.setRequestProperty("X-Tv-Secret", secret);
		}
		if (body != null) {
			http.setDoOutput(true);
			http.setRequestProperty("Content-Type", "application/json");
			try (OutputStream out = http.getOutputStream()) {
				out.write(body.toString().getBytes(StandardCharsets.UTF_8));
			}
		}
		int status = http.getResponseCode();
		if (status == 401) {
			throw new Unauthorized();
		}
		if (status >= 300) {
			throw new IllegalStateException("HTTP " + status + " " + path);
		}
		if (status == 204) {
			return new JSONObject();
		}
		try (InputStream in = http.getInputStream()) {
			ByteArrayOutputStream all = new ByteArrayOutputStream();
			byte[] chunk = new byte[4096];
			int n;
			while ((n = in.read(chunk)) > 0) {
				all.write(chunk, 0, n);
			}
			return new JSONObject(all.toString("UTF-8"));
		} finally {
			http.disconnect();
		}
	}

	private SharedPreferences prefs() {
		return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
	}
}
