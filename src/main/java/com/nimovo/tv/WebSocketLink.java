// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 Apadev
package com.nimovo.tv;

import android.util.Base64;

import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * The server half of one WebSocket (RFC 6455) a browser opens to this TV (ADR-058): the HTTP upgrade, then frames.
 * Only what the web stream needs: masked client frames, text and binary messages (fragmented ones joined), ping,
 * close; no extensions. No library, like the rest of the app.
 */
final class WebSocketLink {
	interface Handshake {
		/** The upgrade's path (with its query) and Origin header; false refuses the connection. */
		boolean accept(String path, Map<String, String> query, String origin);
	}

	/** One whole message. */
	static final class Message {
		final boolean text;
		final byte[] data;
		final int length;

		Message(boolean text, byte[] data, int length) {
			this.text = text;
			this.data = data;
			this.length = length;
		}

		String asText() {
			return new String(data, 0, length, StandardCharsets.UTF_8);
		}
	}

	private static final String GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11";
	private static final int MAX_HEADER = 8192;
	/** A video frame is a few hundred kB at most; anything larger is a broken peer. */
	private static final int MAX_MESSAGE = 4 << 20;

	private final Socket socket;
	private final InputStream in;
	private final OutputStream out;
	private byte[] buffer = new byte[256 << 10];

	private WebSocketLink(Socket socket) throws IOException {
		this.socket = socket;
		this.in = socket.getInputStream();
		this.out = socket.getOutputStream();
	}

	/** Reads the upgrade and answers it; null (connection closed) when it is not a WebSocket or is refused. */
	static WebSocketLink open(Socket socket, Handshake check) throws IOException {
		WebSocketLink link = new WebSocketLink(socket);
		String request = link.readHeader();
		String[] lines = request.split("\r\n");
		String[] first = lines.length > 0 ? lines[0].split(" ") : new String[0];
		Map<String, String> headers = new HashMap<>();
		for (int i = 1; i < lines.length; i++) {
			int colon = lines[i].indexOf(':');
			if (colon > 0) {
				headers.put(lines[i].substring(0, colon).trim().toLowerCase(Locale.ROOT), lines[i].substring(colon + 1).trim());
			}
		}
		String key = headers.get("sec-websocket-key");
		boolean upgrade = first.length >= 2 && first[0].equals("GET")
				&& "websocket".equalsIgnoreCase(headers.get("upgrade")) && key != null;
		String target = first.length >= 2 ? first[1] : "";
		int q = target.indexOf('?');
		String path = q >= 0 ? target.substring(0, q) : target;
		Map<String, String> query = parseQuery(q >= 0 ? target.substring(q + 1) : "");
		if (!upgrade || !check.accept(path, query, headers.get("origin"))) {
			link.out.write("HTTP/1.1 403 Forbidden\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
					.getBytes(StandardCharsets.US_ASCII));
			link.out.flush();
			socket.close();
			return null;
		}
		String accept = acceptKey(key);
		link.out.write(("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n"
				+ "Sec-WebSocket-Accept: " + accept + "\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
		link.out.flush();
		return link;
	}

	static String acceptKey(String key) {
		try {
			MessageDigest sha1 = MessageDigest.getInstance("SHA-1");
			// android.util.Base64: java.util.Base64 needs API 26, the app runs from 24
			return Base64.encodeToString(sha1.digest((key + GUID).getBytes(StandardCharsets.US_ASCII)), Base64.NO_WRAP);
		} catch (Exception error) {
			throw new IllegalStateException(error);
		}
	}

	static Map<String, String> parseQuery(String raw) {
		Map<String, String> out = new HashMap<>();
		for (String pair : raw.split("&")) {
			int eq = pair.indexOf('=');
			if (eq <= 0) {
				continue;
			}
			try {
				out.put(URLDecoder.decode(pair.substring(0, eq), "UTF-8"), URLDecoder.decode(pair.substring(eq + 1), "UTF-8"));
			} catch (Exception ignored) {
			}
		}
		return out;
	}

	private String readHeader() throws IOException {
		ByteArrayOutputStream header = new ByteArrayOutputStream();
		int last4 = 0;
		while (last4 != 0x0D0A0D0A) {  // "\r\n\r\n" ends the request head
			int b = in.read();
			if (b < 0) {
				throw new EOFException();
			}
			header.write(b);
			if (header.size() > MAX_HEADER) {
				throw new IOException("header too large");
			}
			last4 = (last4 << 8) | b;
		}
		return header.toString("ISO-8859-1");
	}

	/**
	 * The next text or binary message; control frames are handled here (ping answered, close returns null). The
	 * returned data array is reused by the next call.
	 */
	Message read() throws IOException {
		int length = 0;
		boolean text = false;
		boolean started = false;
		while (true) {
			int b0 = readByte();
			int b1 = readByte();
			boolean fin = (b0 & 0x80) != 0;
			int opcode = b0 & 0x0F;
			boolean masked = (b1 & 0x80) != 0;
			long size = b1 & 0x7F;
			if (size == 126) {
				size = (readByte() << 8) | readByte();
			} else if (size == 127) {
				size = 0;
				for (int i = 0; i < 8; i++) {
					size = (size << 8) | readByte();
				}
			}
			if (!masked || size < 0 || size > MAX_MESSAGE) {
				throw new IOException("bad frame");  // browsers always mask; anything else is not one
			}
			byte[] mask = new byte[4];
			readFully(mask, 0, 4);
			if (opcode >= 0x8) {  // control: at most 125 bytes, never fragmented
				byte[] payload = new byte[(int) size];
				readFully(payload, 0, payload.length);
				unmask(payload, 0, payload.length, mask);
				if (opcode == 0x8) {
					send(0x8, payload, 0, Math.min(payload.length, 2));
					return null;
				}
				if (opcode == 0x9) {
					send(0xA, payload, 0, payload.length);
				}
				continue;
			}
			if (!started) {
				if (opcode == 0x0) {
					throw new IOException("continuation without a start");
				}
				text = opcode == 0x1;
				started = true;
			}
			if (length + size > MAX_MESSAGE) {
				throw new IOException("message too large");
			}
			ensure(length + (int) size);
			readFully(buffer, length, (int) size);
			unmask(buffer, length, (int) size, mask);
			length += (int) size;
			if (fin) {
				return new Message(text, buffer, length);
			}
		}
	}

	void sendText(String line) throws IOException {
		byte[] data = line.getBytes(StandardCharsets.UTF_8);
		send(0x1, data, 0, data.length);
	}

	synchronized void close() {
		try {
			send(0x8, new byte[]{0x03, (byte) 0xE8}, 0, 2);  // 1000: normal closure
		} catch (Exception ignored) {
		}
		try {
			socket.close();
		} catch (Exception ignored) {
		}
	}

	private synchronized void send(int opcode, byte[] data, int offset, int length) throws IOException {
		ByteArrayOutputStream frame = new ByteArrayOutputStream(length + 10);
		frame.write(0x80 | opcode);
		if (length < 126) {
			frame.write(length);
		} else if (length <= 0xFFFF) {
			frame.write(126);
			frame.write(length >> 8);
			frame.write(length & 0xFF);
		} else {
			frame.write(127);
			for (int i = 7; i >= 0; i--) {
				frame.write((int) ((long) length >> (8 * i)) & 0xFF);
			}
		}
		frame.write(data, offset, length);
		out.write(frame.toByteArray());
		out.flush();
	}

	private void ensure(int size) {
		if (buffer.length < size) {
			byte[] bigger = new byte[Math.max(size, buffer.length * 2)];
			System.arraycopy(buffer, 0, bigger, 0, buffer.length);
			buffer = bigger;
		}
	}

	private int readByte() throws IOException {
		int b = in.read();
		if (b < 0) {
			throw new EOFException();
		}
		return b;
	}

	private void readFully(byte[] into, int offset, int length) throws IOException {
		int done = 0;
		while (done < length) {
			int n = in.read(into, offset + done, length - done);
			if (n < 0) {
				throw new EOFException();
			}
			done += n;
		}
	}

	private static void unmask(byte[] data, int offset, int length, byte[] mask) {
		for (int i = 0; i < length; i++) {
			data[offset + i] ^= mask[i & 3];
		}
	}
}
