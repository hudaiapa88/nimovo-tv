// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 Apadev
package com.nimovo.tv;

import android.content.Context;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;

/**
 * The network half of the receiver: announces itself over NSD, takes one
 * phone at a time on a TCP control line, and puts the H.264 frames that
 * arrive over UDP back together. Protocol v1 is the phone's
 * (com.nimovo.display.StreamSender; docs/design/tv_connection.md §9.3).
 *
 * A frame missing a fragment is dropped; nothing more goes to the decoder
 * until a keyframe arrives, and a keyframe is asked for (IDR) at most every
 * KEY_REQUEST_GAP_MS.
 *
 * Discovery (ADR-048): the announcement's TXT record carries the protocol,
 * the TV's name and every IPv4 address it has, so a phone matches this app
 * to the TV's Google Cast entry by any of them; a failed announcement is
 * retried. A "WHO" line on the control port is answered with
 * "NIMOVO <protocol> <name>" and closed, so a phone can check a TV it
 * remembers when mDNS is filtered. A connection only replaces the phone
 * playing after a valid HELLO.
 *
 * A browser (ADR-058) connects to WEB_PORT with a WebSocket whose `t` query is a session token from nimovo.store; the
 * token check is TvLink's. Its first text message is the same HELLO, then binary messages carry what UDP carries for a
 * phone: [type: 1 video, 2 audio][flags: 1 key, 2 config][pts µs, 8 bytes][payload]. Text lines go both ways as on the
 * control port (PING/PONG, IDR, REMOTE, BYE). Either kind of client replaces the other.
 *
 * Lines the TV starts (IDR, REMOTE, BYE) go out on one sender thread: the UI thread may not
 * touch the network (Android throws NetworkOnMainThreadException, which used to be swallowed).
 * When another source takes the screen (SourceArbiter, ADR-062) {@link #dropClient} says BYE to
 * the current client and keeps listening.
 */
final class StreamReceiver {
	interface Listener {
		/** A phone connected and will stream width x height. */
		void onStreamStarted(int width, int height);

		/** A whole frame (Annex B), in order. `config`: SPS/PPS only. */
		void onFrame(byte[] data, int size, long ptsUs, boolean key, boolean config);

		/** One audio packet (ADR-051); `config`: the codec config (csd-0). */
		void onAudio(byte[] data, int offset, int size, long ptsUs, boolean config);

		/** The phone went away; `lost`: it did not say goodbye (Wi-Fi dropped, it froze). */
		void onStreamEnded(boolean lost);
	}

	/** Checks a browser's session token (TvLink.verify). */
	interface TokenCheck {
		boolean verify(String token);
	}

	static final String SERVICE_TYPE = "_nimovo._tcp.";
	private static final String TAG = "NimovoTv";
	private static final int PROTOCOL = 1;
	private static final int MAGIC = 0x4E56;
	private static final int HEADER = 20;
	private static final int MAX_PAYLOAD = 1200;
	private static final int FLAG_KEY = 1;
	private static final int FLAG_CONFIG = 2;
	private static final int MAX_FRAME = 4 << 20;
	/** Audio packets (com.nimovo.display.AudioSender): own magic, 16-byte header. */
	private static final int AUDIO_MAGIC = 0x4E41;
	private static final int AUDIO_HEADER = 16;
	private static final long KEY_REQUEST_GAP_MS = 250;
	private static final long PING_EVERY_MS = 1000;
	/**
	 * The phone answers every ping. This long without a line from it means it
	 * is gone (Wi-Fi dropped on either side): the stream ends and the waiting
	 * screen replaces the frozen last frame.
	 */
	private static final int PHONE_SILENT_MS = 3000;
	/** Fixed ports keep firewalls and emulator forwarding simple; a busy port falls back to any. */
	static final int CONTROL_PORT = 47800;
	static final int VIDEO_PORT = 47801;
	/** Browsers (ADR-058): WebSocket. Fixed, because nimovo.store hands it to the page. */
	static final int WEB_PORT = 47802;
	private static final int WEB_VIDEO = 1;
	private static final int WEB_AUDIO = 2;
	private static final int WEB_HEADER = 10;

	private static final long REGISTER_RETRY_MS = 2000;
	private static final int REGISTER_TRIES = 5;

	/** Every this many pings the TV reports its losses (LOSS lost total), so the phone can lower the bitrate. */
	private static final int LOSS_REPORT_EVERY = 2;

	private final Context context;
	private final Listener listener;
	private final String serviceName;
	private volatile boolean running;
	private ServerSocket server;
	private DatagramSocket udp;
	private NsdManager nsd;
	private NsdManager.RegistrationListener registration;
	private final Handler retry = new Handler(Looper.getMainLooper());
	/** Lines the TV starts, sent off the UI thread in order. */
	private final java.util.concurrent.ExecutorService sends = java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
		Thread t = new Thread(r, "NimovoTvSend");
		t.setDaemon(true);
		return t;
	});
	private volatile Socket client;
	private volatile InetAddress clientAddress;
	private OutputStream clientOut;
	/** The browser playing, when the client is one (lines go to it as WebSocket text). */
	private volatile WebSocketLink web;
	private ServerSocket webServer;
	private volatile TokenCheck tokens;
	private byte[] webFrame = new byte[256 << 10];

	// Reassembly (UDP thread only).
	private int frame = -1;
	private int fragmentCount;
	private int fragmentsHave;
	private boolean[] have = new boolean[0];
	private int lastLength;
	private int frameFlags;
	private long framePts;
	private final byte[] assembly = new byte[MAX_FRAME];
	private boolean needKey = true;
	private long lastKeyRequest;

	// Stats (read from the UI thread).
	private final Object statsLock = new Object();
	private long framesDone;
	private long framesLost;
	private long bytesDone;
	/** Phone clock minus TV clock (µs), from the ping with the shortest round trip. */
	private volatile long clockOffsetUs;
	private volatile boolean clockKnown;
	private long bestRttUs = Long.MAX_VALUE;
	private volatile long lastRttUs;

	StreamReceiver(Context context, Listener listener, String serviceName) {
		this.context = context;
		this.listener = listener;
		this.serviceName = serviceName;
	}

	void start() throws Exception {
		running = true;
		server = bindControl();
		udp = bindVideo();
		udp.setReceiveBufferSize(4 << 20);
		new Thread(this::acceptLoop, "NimovoTvAccept").start();
		new Thread(this::udpLoop, "NimovoTvVideo").start();
		register(server.getLocalPort());
		try {
			webServer = new ServerSocket();
			webServer.setReuseAddress(true);
			webServer.bind(new java.net.InetSocketAddress(WEB_PORT));
			new Thread(this::webAcceptLoop, "NimovoTvWebAccept").start();
		} catch (Exception error) {
			Log.w(TAG, "web port unavailable: browsers cannot connect", error);
			webServer = null;
		}
	}

	void setTokenCheck(TokenCheck check) {
		tokens = check;
	}

	void stop() {
		running = false;
		unregister();
		Socket last = client;
		sends.execute(() -> {
			sendLine("BYE");
			closeQuietly(last);
		});
		sends.shutdown();
		try {
			server.close();
		} catch (Exception ignored) {
		}
		if (webServer != null) {
			try {
				webServer.close();
			} catch (Exception ignored) {
			}
		}
		udp.close();
	}

	private static ServerSocket bindControl() throws Exception {
		try {
			ServerSocket socket = new ServerSocket();
			socket.setReuseAddress(true);
			socket.bind(new java.net.InetSocketAddress(CONTROL_PORT));
			return socket;
		} catch (java.net.BindException busy) {
			return new ServerSocket(0);
		}
	}

	private static DatagramSocket bindVideo() throws Exception {
		try {
			return new DatagramSocket(VIDEO_PORT);
		} catch (java.net.BindException busy) {
			return new DatagramSocket(0);
		}
	}

	boolean hasClient() {
		return client != null;
	}

	/**
	 * Another source took the screen: BYE to the phone or browser playing, then its connection is
	 * closed; the receiver keeps listening, and its end is not reported (the caller knows).
	 */
	void dropClient() {
		Socket target = client;
		if (target == null) {
			return;
		}
		send(() -> {
			WebSocketLink browser;
			synchronized (this) {
				if (client != target) {
					return; // it ended, or a newer client replaced it meanwhile
				}
				sendLine("BYE");
				browser = web;
				client = null;
				clientAddress = null;
				clientOut = null;
				web = null;
			}
			if (browser != null) {
				browser.close();
			}
			closeQuietly(target);
			Log.i(TAG, "client dropped: another source took the screen");
		});
	}

	private void send(Runnable task) {
		try {
			sends.execute(task);
		} catch (java.util.concurrent.RejectedExecutionException stopped) {
			// stop() came first
		}
	}

	/** Phone clock (µs) for a TV clock time, once a ping came back. */
	long toPhoneUs(long tvUs) {
		return tvUs + clockOffsetUs;
	}

	boolean clockKnown() {
		return clockKnown;
	}

	long rttMs() {
		return lastRttUs / 1000;
	}

	/** {frames, lost, bytes} since start. */
	long[] counters() {
		synchronized (statsLock) {
			return new long[]{framesDone, framesLost, bytesDone};
		}
	}

	/** The decoder fell behind or failed: start again from a keyframe. */
	void requestKeyFrame() {
		needKey = true;
		long now = SystemClock.uptimeMillis();
		if (now - lastKeyRequest >= KEY_REQUEST_GAP_MS) {
			lastKeyRequest = now;
			send(() -> sendLine("IDR"));
		}
	}

	/**
	 * Announces again: after the TV's Wi-Fi drops and comes back, the old
	 * announcement may be gone from the network (mDNS offload cleared it),
	 * and phones would not find this TV any more.
	 */
	synchronized void reannounce() {
		if (!running || server == null) {
			return;
		}
		unregister();
		register(server.getLocalPort());
		Log.i(TAG, "announced again after a network change");
	}

	/** A key on the TV remote meant for the game (protocol: TV "REMOTE <command>"). */
	void sendRemote(String command) {
		send(() -> sendLine("REMOTE " + command));
	}

	private synchronized void unregister() {
		if (nsd != null && registration != null) {
			try {
				nsd.unregisterService(registration);
			} catch (Exception ignored) {
			}
		}
		registration = null;
	}

	private synchronized void register(int port) {
		register(port, 1);
	}

	private synchronized void register(int port, int attempt) {
		nsd = (NsdManager) context.getSystemService(Context.NSD_SERVICE);
		if (nsd == null || !running) {
			return;
		}
		NsdServiceInfo info = new NsdServiceInfo();
		info.setServiceName("Nimovo TV " + serviceName);
		info.setServiceType(SERVICE_TYPE);
		info.setPort(port);
		String addresses = ipv4Addresses();
		info.setAttribute("v", String.valueOf(PROTOCOL));
		info.setAttribute("name", serviceName);
		info.setAttribute("ip", addresses);
		NsdManager.RegistrationListener listener = new NsdManager.RegistrationListener() {
			@Override
			public void onServiceRegistered(NsdServiceInfo service) {
				Log.i(TAG, "announced as " + service.getServiceName() + " on port " + port + " ip=" + addresses);
			}

			@Override
			public void onRegistrationFailed(NsdServiceInfo service, int errorCode) {
				Log.w(TAG, "NSD registration failed: " + errorCode + " (try " + attempt + ")");
				synchronized (StreamReceiver.this) {
					if (registration == this) {
						registration = null;
					}
				}
				if (attempt < REGISTER_TRIES) {
					retry.postDelayed(() -> {
						synchronized (StreamReceiver.this) {
							if (running && registration == null && server != null) {
								register(server.getLocalPort(), attempt + 1);
							}
						}
					}, REGISTER_RETRY_MS * attempt);
				}
			}

			@Override
			public void onServiceUnregistered(NsdServiceInfo service) {
			}

			@Override
			public void onUnregistrationFailed(NsdServiceInfo service, int errorCode) {
			}
		};
		registration = listener;
		nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, listener);
	}

	/** Every IPv4 address of the TV's up interfaces, comma separated (TXT "ip"). */
	static String ipv4Addresses() {
		StringBuilder out = new StringBuilder();
		try {
			for (NetworkInterface face : java.util.Collections.list(NetworkInterface.getNetworkInterfaces())) {
				if (!face.isUp() || face.isLoopback()) {
					continue;
				}
				for (InetAddress address : java.util.Collections.list(face.getInetAddresses())) {
					if (address instanceof Inet4Address) {
						if (out.length() > 0) {
							out.append(',');
						}
						out.append(address.getHostAddress());
					}
				}
			}
		} catch (Exception error) {
			Log.w(TAG, "no interface list", error);
		}
		return out.toString();
	}

	private void acceptLoop() {
		while (running) {
			try {
				Socket socket = server.accept();
				socket.setTcpNoDelay(true);
				// The phone playing is replaced only by a valid HELLO (serve).
				new Thread(() -> serve(socket), "NimovoTvControl").start();
			} catch (Exception error) {
				if (running) {
					Log.w(TAG, "accept failed", error);
				}
			}
		}
	}

	private void serve(Socket socket) {
		String reason = "phone_gone";
		try {
			BufferedReader reader = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.US_ASCII));
			socket.setSoTimeout(PHONE_SILENT_MS);  // a connection that says nothing is dropped
			String hello = reader.readLine();
			String[] parts = hello != null ? hello.trim().split(" ") : new String[0];
			if (parts.length == 1 && parts[0].equals("WHO")) {
				OutputStream out = socket.getOutputStream();
				out.write(("NIMOVO " + PROTOCOL + " " + serviceName + "\n").getBytes(StandardCharsets.UTF_8));
				out.flush();
				socket.close();
				return;
			}
			if (parts.length < 4 || !parts[0].equals("HELLO") || Integer.parseInt(parts[1]) != PROTOCOL) {
				socket.close();
				return;
			}
			int width = Integer.parseInt(parts[2]);
			int height = Integer.parseInt(parts[3]);
			synchronized (this) {
				closeQuietly(client);  // a new phone replaces the old one
				web = null;
				client = socket;
				clientAddress = socket.getInetAddress();
				clientOut = socket.getOutputStream();
				bestRttUs = Long.MAX_VALUE;
				clockKnown = false;
				needKey = true;
				frame = -1;
			}
			sendLine("OK " + udp.getLocalPort());
			if (AudioPlayer.supported()) {
				sendLine("CAPS audio");  // older phones ignore the line
			}
			Log.i(TAG, "phone " + socket.getInetAddress().getHostAddress() + " streams " + width + "x" + height);
			listener.onStreamStarted(width, height);
			socket.setSoTimeout(PHONE_SILENT_MS);
			Thread pinger = new Thread(() -> pingLoop(socket), "NimovoTvPing");
			pinger.start();
			String line;
			while (running && (line = reader.readLine()) != null) {
				if (line.startsWith("PONG ")) {
					onPong(line);
				} else if (line.equals("BYE")) {
					reason = "phone_closed";
					break;
				}
			}
		} catch (java.net.SocketTimeoutException silent) {
			reason = "phone_silent";
		} catch (Exception ignored) {
		}
		boolean ended;
		synchronized (this) {
			ended = client == socket;
			if (ended) {
				client = null;
				clientAddress = null;
				clientOut = null;
				web = null;
			}
		}
		closeQuietly(socket);
		if (ended && running) {
			long[] counts = counters();
			Log.i(TAG, "stream ended: " + reason + " frames=" + counts[0] + " lost=" + counts[1]);
			listener.onStreamEnded(!reason.equals("phone_closed"));
		}
	}

	private void pingLoop(Socket socket) {
		long[] last = counters();
		int pings = 0;
		while (running && client == socket) {
			sendLine("PING " + SystemClock.elapsedRealtimeNanos() / 1000);
			if (++pings % LOSS_REPORT_EVERY == 0) {
				long[] now = counters();
				long done = now[0] - last[0];
				long lost = now[1] - last[1];
				sendLine("LOSS " + lost + " " + (done + lost));
				last = now;
			}
			SystemClock.sleep(PING_EVERY_MS);
		}
	}

	/** PONG tvSent phoneNow: the phone's clock at the middle of the round trip. */
	private void onPong(String line) {
		String[] parts = line.split(" ");
		if (parts.length < 3) {
			return;
		}
		long sent = Long.parseLong(parts[1]);
		long phone = Long.parseLong(parts[2]);
		long now = SystemClock.elapsedRealtimeNanos() / 1000;
		long rtt = now - sent;
		lastRttUs = rtt;
		if (rtt <= bestRttUs) {
			bestRttUs = rtt;
			clockOffsetUs = phone - (sent + rtt / 2);
			clockKnown = true;
		}
	}

	private synchronized void sendLine(String line) {
		WebSocketLink browser = web;
		if (browser != null) {
			try {
				browser.sendText(line);
			} catch (Exception ignored) {
			}
			return;
		}
		if (clientOut == null) {
			return;
		}
		try {
			clientOut.write((line + "\n").getBytes(StandardCharsets.US_ASCII));
			clientOut.flush();
		} catch (Exception ignored) {
		}
	}

	// --- browsers (ADR-058) ---------------------------------------------------------

	private void webAcceptLoop() {
		while (running) {
			try {
				Socket socket = webServer.accept();
				socket.setTcpNoDelay(true);
				new Thread(() -> serveWeb(socket), "NimovoTvWeb").start();
			} catch (Exception error) {
				if (running) {
					Log.w(TAG, "web accept failed", error);
				}
			}
		}
	}

	/** Pages of nimovo.store (and a local dev server) only; the token is what really keeps others out. */
	static boolean allowedOrigin(String origin) {
		return origin != null && (origin.equals(TvLink.SITE) || origin.startsWith("http://localhost:")
				|| origin.startsWith("http://127.0.0.1:"));
	}

	private void serveWeb(Socket socket) {
		String reason = "phone_gone";
		WebSocketLink link = null;
		try {
			socket.setSoTimeout(PHONE_SILENT_MS);
			TokenCheck check = tokens;
			link = WebSocketLink.open(socket, (path, query, origin) -> path.equals("/v1") && allowedOrigin(origin)
					&& check != null && check.verify(query.get("t")));
			if (link == null) {
				return;
			}
			WebSocketLink.Message hello = link.read();
			String[] parts = hello != null && hello.text ? hello.asText().trim().split(" ") : new String[0];
			if (parts.length < 4 || !parts[0].equals("HELLO") || Integer.parseInt(parts[1]) != PROTOCOL) {
				link.close();
				return;
			}
			int width = Integer.parseInt(parts[2]);
			int height = Integer.parseInt(parts[3]);
			synchronized (this) {
				closeQuietly(client);  // a browser replaces the phone (or the browser) playing
				client = socket;
				clientAddress = null;  // no UDP from a browser
				clientOut = null;
				web = link;
				bestRttUs = Long.MAX_VALUE;
				clockKnown = false;
				needKey = true;
				frame = -1;
			}
			sendLine("OK 0");
			if (AudioPlayer.supported()) {
				sendLine("CAPS audio");
			}
			Log.i(TAG, "browser " + socket.getInetAddress().getHostAddress() + " streams " + width + "x" + height);
			listener.onStreamStarted(width, height);
			Thread pinger = new Thread(() -> pingLoop(socket), "NimovoTvPing");
			pinger.start();
			WebSocketLink.Message m;
			while (running && (m = link.read()) != null) {
				if (m.text) {
					String line = m.asText();
					if (line.startsWith("PONG ")) {
						onPong(line);
					} else if (line.equals("BYE")) {
						reason = "phone_closed";
						break;
					}
				} else if (m.length >= WEB_HEADER) {
					onWebMessage(m.data, m.length);
				}
			}
			reason = "phone_closed";  // BYE or a WebSocket close: the page said goodbye
		} catch (java.net.SocketTimeoutException silent) {
			reason = "phone_silent";
		} catch (Exception ignored) {
		}
		boolean ended;
		synchronized (this) {
			ended = client == socket;
			if (ended) {
				client = null;
				web = null;
			}
		}
		if (link != null) {
			link.close();
		}
		closeQuietly(socket);
		if (ended && running) {
			long[] counts = counters();
			Log.i(TAG, "browser stream ended: " + reason + " frames=" + counts[0] + " lost=" + counts[1]);
			listener.onStreamEnded(!reason.equals("phone_closed"));
		}
	}

	private void onWebMessage(byte[] data, int length) {
		int type = data[0] & 0xFF;
		int flags = data[1] & 0xFF;
		long pts = ByteBuffer.wrap(data, 2, 8).getLong();
		int size = length - WEB_HEADER;
		if (type == WEB_AUDIO) {
			listener.onAudio(data, WEB_HEADER, size, pts, (flags & FLAG_CONFIG) != 0);
			return;
		}
		if (type != WEB_VIDEO || size > MAX_FRAME) {
			return;
		}
		if (webFrame.length < size) {
			webFrame = new byte[Math.max(size, webFrame.length * 2)];
		}
		System.arraycopy(data, WEB_HEADER, webFrame, 0, size);
		boolean key = (flags & FLAG_KEY) != 0;
		boolean config = (flags & FLAG_CONFIG) != 0;
		if (needKey && !key && !config) {
			requestKeyFrame();
			return;
		}
		if (key) {
			needKey = false;
		}
		synchronized (statsLock) {
			framesDone++;
			bytesDone += size;
		}
		listener.onFrame(webFrame, size, pts, key, config);
	}

	private void udpLoop() {
		byte[] buffer = new byte[HEADER + MAX_PAYLOAD + 64];
		DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
		while (running) {
			try {
				packet.setLength(buffer.length);
				udp.receive(packet);
				InetAddress from = clientAddress;
				if (from == null || !from.equals(packet.getAddress()) || packet.getLength() < AUDIO_HEADER) {
					continue;
				}
				if (((buffer[0] & 0xFF) << 8 | (buffer[1] & 0xFF)) == AUDIO_MAGIC) {
					onAudioPacket(buffer, packet.getLength());
				} else if (packet.getLength() >= HEADER) {
					onPacket(buffer, packet.getLength());
				}
			} catch (Exception error) {
				if (running) {
					Log.w(TAG, "video receive failed", error);
				}
			}
		}
	}

	private void onPacket(byte[] buffer, int length) {
		ByteBuffer header = ByteBuffer.wrap(buffer, 0, HEADER);
		if ((header.getShort() & 0xFFFF) != MAGIC) {
			return;
		}
		int flags = header.get() & 0xFF;
		if ((header.get() & 0xFF) != PROTOCOL) {
			return;
		}
		int number = header.getInt();
		int index = header.getShort() & 0xFFFF;
		int count = header.getShort() & 0xFFFF;
		long pts = header.getLong();
		int payload = length - HEADER;
		if (count == 0 || index >= count || (long) count * MAX_PAYLOAD > MAX_FRAME) {
			return;
		}
		if (number != frame) {
			if (frame >= 0 && number - frame < 0) {
				return;  // late fragment of a frame already given up
			}
			boolean previousIncomplete = frame >= 0 && fragmentsHave < fragmentCount;
			boolean skipped = frame >= 0 && number - frame > 1;
			if (previousIncomplete || skipped) {
				synchronized (statsLock) {
					framesLost += (previousIncomplete ? 1 : 0) + Math.max(0, number - frame - 1);
				}
				requestKeyFrame();
			}
			frame = number;
			fragmentCount = count;
			fragmentsHave = 0;
			if (have.length < count) {
				have = new boolean[count];
			}
			java.util.Arrays.fill(have, 0, count, false);
			frameFlags = flags;
			framePts = pts;
			lastLength = 0;
		}
		if (have[index]) {
			return;
		}
		have[index] = true;
		fragmentsHave++;
		System.arraycopy(buffer, HEADER, assembly, index * MAX_PAYLOAD, payload);
		if (index == count - 1) {
			lastLength = payload;
		}
		if (fragmentsHave == fragmentCount) {
			deliver((count - 1) * MAX_PAYLOAD + lastLength);
		}
	}

	private void onAudioPacket(byte[] buffer, int length) {
		ByteBuffer header = ByteBuffer.wrap(buffer, 0, AUDIO_HEADER);
		header.getShort();
		int flags = header.get() & 0xFF;
		if ((header.get() & 0xFF) != PROTOCOL) {
			return;
		}
		header.getInt();  // sequence: a lost packet is simply a gap
		long pts = header.getLong();
		listener.onAudio(buffer, AUDIO_HEADER, length - AUDIO_HEADER, pts, (flags & FLAG_CONFIG) != 0);
	}

	private void deliver(int size) {
		boolean key = (frameFlags & FLAG_KEY) != 0;
		boolean config = (frameFlags & FLAG_CONFIG) != 0;
		if (needKey && !key && !config) {
			return;
		}
		if (key) {
			needKey = false;
		}
		synchronized (statsLock) {
			framesDone++;
			bytesDone += size;
		}
		listener.onFrame(assembly, size, framePts, key, config);
	}

	private static void closeQuietly(Socket socket) {
		if (socket == null) {
			return;
		}
		try {
			socket.close();
		} catch (Exception ignored) {
		}
	}
}
