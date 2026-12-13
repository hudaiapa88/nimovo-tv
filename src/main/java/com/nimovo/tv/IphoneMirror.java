// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 Apadev
package com.nimovo.tv;

import java.nio.ByteBuffer;
import java.util.List;

/**
 * iPhone screen mirroring as the app sees it (ADR-062, mirror/INTEGRATION.md). The real
 * receiver lives in the GPL {@code :mirror} module, which only debug builds link until design
 * step 5; {@code IphoneMirrors.create} gives the real one there (src/debug) and a stand-in
 * that is never available in release builds (src/release). Nothing in src/main names a
 * {@code com.nimovo.tv.mirror} class, so release builds compile without it.
 *
 * <p>Threads: every method is called on the main thread. Listener methods marked "main" arrive
 * on the main thread; the hot-path ones run on the protocol threads and must copy the data
 * before they return (the buffer is reused).
 */
interface IphoneMirror {
	/** Access: a 4-digit PIN on the first connection of an iPhone (remembered), or anyone. */
	int ACCESS_PIN = 1;
	int ACCESS_OPEN = 0;

	interface Listener {
		/** Main. Mirroring started, or its codec or picture size changed (rotation). */
		void onIphoneStarted(int width, int height, boolean hevc);

		/** Protocol thread, hot path. One Annex B access unit in data[0, size). */
		void onIphoneFrame(ByteBuffer data, int size, long ptsUs, boolean key, boolean configOnly);

		/** Main. The iPhone stopped ({@code lost} false) or vanished ({@code lost} true). Not for disconnect/stop. */
		void onIphoneEnded(boolean lost);

		/** Main. Show this 4-digit PIN. */
		void onIphonePin(String pin);

		/** Main. The PIN screen can go. */
		void onIphonePinDone();

		/** Main. The iPhone locked its screen (keep the last frame) or came back. */
		void onIphonePaused(boolean paused);

		/** Main. The sender's volume as a linear gain (0 = mute). */
		void onIphoneVolume(float gain);

		/** Protocol thread. Sound starts: AAC-ELD ({@code eld}) or AAC-LC, 44.1 kHz stereo, with this csd-0. */
		void onIphoneAudioStarted(boolean eld, byte[] audioSpecificConfig);

		/** Protocol thread, hot path. One AAC frame in data[0, size). */
		void onIphoneAudio(ByteBuffer data, int size, long ptsUs);

		/** Protocol thread. Drop the sound not yet played. */
		void onIphoneAudioFlush();

		/** Main. iPhones can see the TV (or, {@code false}, it could not be announced). */
		void onIphoneDiscoverable(boolean discoverable);
	}

	/** A copied key frame to prime a decoder that starts late (iPhones send key frames rarely). */
	final class KeyFrame {
		final byte[] data;
		final long ptsUs;
		final boolean configOnly;

		KeyFrame(byte[] data, long ptsUs, boolean configOnly) {
			this.data = data;
			this.ptsUs = ptsUs;
			this.configOnly = configOnly;
		}
	}

	/** This build has the receiver and the device can load it. */
	boolean available();

	/**
	 * Starts listening and announcing as {@code name} (probes the decoder off the main thread
	 * first; the listener reports when iPhones can see the TV). Restarts when running.
	 */
	void start(String name, int access, boolean ownMdns);

	void stop();

	boolean isRunning();

	/** Ends the current iPhone's session from the TV; the receiver keeps listening. Not reported back. */
	void disconnect();

	/** Announce again after a network change. */
	void reannounce();

	/** The newest key frame of this session, or null. */
	KeyFrame latestKeyFrame();

	/** For the stats overlay. */
	String describe();

	/** The decoder chip workarounds this build knows. */
	DecoderTuning decoderTuning();

	/** A fresh lateness clock for the iPhone's audio (one per session). */
	LatenessClock newClock();

	/** The components to list in About besides the ones every build ships (empty without the module). */
	List<Licences.Entry> licences();
}
