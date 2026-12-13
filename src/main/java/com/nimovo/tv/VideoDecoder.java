// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 Apadev
package com.nimovo.tv;

import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaCodecList;
import android.media.MediaFormat;
import android.os.Build;
import android.os.Process;
import android.util.Log;
import android.view.Surface;

import java.nio.ByteBuffer;
import java.util.Map;

/**
 * Hardware H.264 / H.265 decoding straight to the screen with the least lag: low latency
 * keys from {@link DecoderTuning} (a decoder that refuses them is configured again with fewer),
 * every decoded frame shown at once, and a picture size that follows the stream (an iPhone
 * turning sideways changes it mid-stream; mirror/INTEGRATION.md §3).
 */
final class VideoDecoder {
	interface Listener {
		/** A frame went to the screen; {@code ptsUs} is the sender's clock. */
		void onRendered(long ptsUs);

		/** Input could not be queued or the codec failed: restart from a keyframe. */
		void onTrouble();

		/** The decoded picture's visible size changed (decoder thread). */
		void onPictureSize(int width, int height);
	}

	private static final String TAG = "NimovoTv";
	private static final long INPUT_WAIT_US = 20_000;
	private static final int LATENCY_RING = 64;

	private final Listener listener;
	private final Object input = new Object();
	private MediaCodec codec;
	private Thread output;
	private volatile boolean running;
	/** After start or flush, units without a key frame or parameter sets are dropped (ByteBuffer path). */
	private volatile boolean awaitKey;
	private String description = "";
	private DecoderTuning tuning = DecoderTuning.BASIC;

	// Decoder latency: input queued -> output released (for the stats overlay).
	private final long[] ringPts = new long[LATENCY_RING];
	private final long[] ringNanos = new long[LATENCY_RING];
	private int ringNext;
	private volatile double latencyMsAverage = -1;

	VideoDecoder(Listener listener) {
		this.listener = listener;
	}

	void setTuning(DecoderTuning value) {
		tuning = value != null ? value : DecoderTuning.BASIC;
	}

	/** H.264 (the phone and browser stream). */
	void start(Surface surface, int width, int height, boolean lowLatency) throws Exception {
		start(surface, MediaFormat.MIMETYPE_VIDEO_AVC, width, height, lowLatency);
	}

	/** {@code lowLatency} false leaves every latency switch off (to compare on a device). */
	synchronized void start(Surface surface, String mime, int width, int height, boolean lowLatency) throws Exception {
		stop();
		String name = pickDecoder(mime);
		boolean standard = false;
		int tryNum = 0;
		MediaCodec created;
		for (; ; tryNum++) {
			created = name != null ? MediaCodec.createByCodecName(name) : MediaCodec.createDecoderByType(mime);
			String actual = created.getName();
			MediaCodecInfo.CodecCapabilities caps = created.getCodecInfo().getCapabilitiesForType(mime);
			standard = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
					&& caps.isFeatureSupported(MediaCodecInfo.CodecCapabilities.FEATURE_LowLatency);
			MediaFormat format = MediaFormat.createVideoFormat(mime, width, height);
			if (lowLatency) {
				for (Map.Entry<String, Integer> key : tuning.lowLatencyKeys(actual, Build.VERSION.SDK_INT, tryNum, standard).entrySet()) {
					format.setInteger(key.getKey(), key.getValue());
				}
			}
			if (tuning.adaptivePlaybackOk(actual)
					&& caps.isFeatureSupported(MediaCodecInfo.CodecCapabilities.FEATURE_AdaptivePlayback)) {
				int side = Math.max(width, height);  // rotation without a new codec
				format.setInteger(MediaFormat.KEY_MAX_WIDTH, side);
				format.setInteger(MediaFormat.KEY_MAX_HEIGHT, side);
			}
			try {
				created.configure(format, surface, null, 0);
				break;
			} catch (Exception error) {
				created.release();
				if (!lowLatency || tryNum >= tuning.maxTries()) {
					throw error;
				}
				Log.w(TAG, "decoder configure try " + tryNum + " failed, retrying with fewer keys", error);
			}
		}
		created.setVideoScalingMode(MediaCodec.VIDEO_SCALING_MODE_SCALE_TO_FIT);
		created.start();
		synchronized (input) {
			codec = created;
		}
		description = created.getName() + (lowLatency ? (standard ? " · low latency" : " · vendor low latency") : " · normal")
				+ (tryNum > 0 ? " · try " + tryNum : "");
		Log.i(TAG, "decoder " + description + " " + mime + " " + width + "x" + height);
		latencyMsAverage = -1;
		awaitKey = true;
		running = true;
		output = new Thread(this::drain, "NimovoTvDecode");
		output.start();
	}

	/** The first suitable decoder by name (hardware first on Android 10+), or null for the platform default. */
	private String pickDecoder(String mime) {
		boolean emulator = "ranchu".equals(Build.HARDWARE) || "cheets".equals(Build.HARDWARE);
		String fallback = null;
		try {
			for (MediaCodecInfo info : new MediaCodecList(MediaCodecList.REGULAR_CODECS).getCodecInfos()) {
				if (info.isEncoder() || !supports(info, mime)) {
					continue;
				}
				if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && info.isAlias()) {
					continue;
				}
				if (tuning.blacklisted(info.getName(), Build.VERSION.SDK_INT, emulator)) {
					continue;
				}
				if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q || info.isHardwareAccelerated()) {
					return info.getName();
				}
				if (fallback == null) {
					fallback = info.getName();
				}
			}
		} catch (Exception error) {
			Log.w(TAG, "decoder list failed", error);
		}
		return fallback;
	}

	private static boolean supports(MediaCodecInfo info, String mime) {
		for (String type : info.getSupportedTypes()) {
			if (type.equalsIgnoreCase(mime)) {
				return true;
			}
		}
		return false;
	}

	synchronized void stop() {
		running = false;
		if (output != null) {
			try {
				output.join(500);
			} catch (InterruptedException ignored) {
			}
			output = null;
		}
		synchronized (input) {
			if (codec != null) {
				try {
					codec.stop();
				} catch (Exception ignored) {
				}
				codec.release();
				codec = null;
			}
		}
	}

	boolean isRunning() {
		return running;
	}

	/** Drops everything queued (recovery); the next unit must be a key frame. */
	void flush() {
		synchronized (input) {
			MediaCodec current = codec;
			if (!running || current == null) {
				return;
			}
			try {
				current.flush();
				// After flush() a codec running with a Surface resumes by itself (no start() needed).
				awaitKey = true;
			} catch (Exception error) {
				Log.w(TAG, "decoder flush failed", error);
			}
		}
	}

	String describe() {
		return description;
	}

	/** Moving average of input queued -> frame released, ms; -1 until known. */
	double latencyMs() {
		return latencyMsAverage;
	}

	/** One whole frame (phone stream); false when the decoder had no room (the frame is dropped). */
	boolean submit(byte[] data, int size, long ptsUs, boolean config) {
		synchronized (input) {
			MediaCodec current = codec;
			if (!running || current == null) {
				return false;
			}
			try {
				int index = current.dequeueInputBuffer(INPUT_WAIT_US);
				if (index < 0) {
					listener.onTrouble();
					return false;
				}
				ByteBuffer buffer = current.getInputBuffer(index);
				if (buffer == null || buffer.capacity() < size) {
					current.queueInputBuffer(index, 0, 0, ptsUs, 0);
					listener.onTrouble();
					return false;
				}
				buffer.clear();
				buffer.put(data, 0, size);
				current.queueInputBuffer(index, 0, size, ptsUs, config ? MediaCodec.BUFFER_FLAG_CODEC_CONFIG : 0);
				noteQueued(ptsUs);
				return true;
			} catch (Exception error) {
				Log.w(TAG, "decoder input failed", error);
				listener.onTrouble();
				return false;
			}
		}
	}

	/**
	 * One Annex B access unit from {@code data}'s position to {@code size} (iPhone stream; parameter
	 * sets may lead a key frame inline). {@code configOnly}: the unit is parameter sets alone.
	 */
	boolean submit(ByteBuffer data, int size, long ptsUs, boolean key, boolean configOnly) {
		synchronized (input) {
			MediaCodec current = codec;
			if (!running || current == null) {
				return false;
			}
			if (awaitKey && !key && !configOnly) {
				return true; // not an error: the decoder waits for a key frame
			}
			try {
				int index = current.dequeueInputBuffer(INPUT_WAIT_US);
				if (index < 0) {
					listener.onTrouble();
					return false;
				}
				ByteBuffer buffer = current.getInputBuffer(index);
				if (buffer == null || buffer.capacity() < size) {
					current.queueInputBuffer(index, 0, 0, ptsUs, 0);
					listener.onTrouble();
					return false;
				}
				buffer.clear();
				ByteBuffer view = data.duplicate();
				view.limit(view.position() + size);
				buffer.put(view);
				int flags = configOnly ? MediaCodec.BUFFER_FLAG_CODEC_CONFIG : key ? MediaCodec.BUFFER_FLAG_KEY_FRAME : 0;
				current.queueInputBuffer(index, 0, size, ptsUs, flags);
				if (key) {
					awaitKey = false;
				}
				if (!configOnly) {
					noteQueued(ptsUs);
				}
				return true;
			} catch (Exception error) {
				Log.w(TAG, "decoder input failed", error);
				listener.onTrouble();
				return false;
			}
		}
	}

	private void noteQueued(long ptsUs) {
		synchronized (ringPts) {
			ringPts[ringNext] = ptsUs;
			ringNanos[ringNext] = System.nanoTime();
			ringNext = (ringNext + 1) % LATENCY_RING;
		}
	}

	private void noteReleased(long ptsUs) {
		long queuedAt = -1;
		synchronized (ringPts) {
			for (int i = 0; i < LATENCY_RING; i++) {
				if (ringPts[i] == ptsUs && ringNanos[i] != 0) {
					queuedAt = ringNanos[i];
					ringNanos[i] = 0;
					break;
				}
			}
		}
		if (queuedAt < 0) {
			return;
		}
		double ms = (System.nanoTime() - queuedAt) / 1e6;
		latencyMsAverage = latencyMsAverage < 0 ? ms : latencyMsAverage * 0.9 + ms * 0.1;
	}

	private void drain() {
		Process.setThreadPriority(Process.THREAD_PRIORITY_DISPLAY);
		MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
		MediaCodec current = codec;
		while (running) {
			try {
				int index = current.dequeueOutputBuffer(info, 50_000);
				if (index >= 0) {
					current.releaseOutputBuffer(index, true);
					noteReleased(info.presentationTimeUs);
					listener.onRendered(info.presentationTimeUs);
				} else if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
					onFormatChanged(current);
				}
			} catch (IllegalStateException error) {
				if (!running) {
					return;
				}
				if (error instanceof MediaCodec.CodecException && !((MediaCodec.CodecException) error).isTransient()) {
					Log.w(TAG, "decoder output failed", error);
					listener.onTrouble();
					return;
				}
				// a flush() from the input side raced this dequeue: go on with the flushed codec
				android.os.SystemClock.sleep(5);
			} catch (Exception error) {
				if (running) {
					Log.w(TAG, "decoder output failed", error);
					listener.onTrouble();
				}
				return;
			}
		}
	}

	/** The visible size from the crop rectangle (some MTK chips show only a corner without it). */
	private void onFormatChanged(MediaCodec current) {
		MediaFormat out = current.getOutputFormat();
		int width = out.containsKey("crop-right") && out.containsKey("crop-left")
				? out.getInteger("crop-right") - out.getInteger("crop-left") + 1
				: out.getInteger(MediaFormat.KEY_WIDTH);
		int height = out.containsKey("crop-bottom") && out.containsKey("crop-top")
				? out.getInteger("crop-bottom") - out.getInteger("crop-top") + 1
				: out.getInteger(MediaFormat.KEY_HEIGHT);
		current.setVideoScalingMode(MediaCodec.VIDEO_SCALING_MODE_SCALE_TO_FIT);  // MTK forgets it
		Log.i(TAG, "decoder picture " + width + "x" + height);
		if (width > 0 && height > 0) {
			listener.onPictureSize(width, height);
		}
	}
}
