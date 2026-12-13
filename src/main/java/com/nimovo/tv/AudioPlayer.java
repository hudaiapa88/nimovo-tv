// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 Apadev
package com.nimovo.tv;

import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.util.Log;

import java.nio.ByteBuffer;

/**
 * Plays the game's sound the phone sends with the picture (ADR-051): Opus
 * packets into a MediaCodec decoder, its PCM into a low-latency AudioTrack.
 *
 * Latency stays bounded: the decoder gets each packet as it arrives, and
 * decoded audio that would sit more than MAX_QUEUED_MS in the track is
 * dropped instead (a Wi-Fi burst then costs a click, not a growing delay).
 * The codec config comes from the phone first and again now and then;
 * nothing plays before it (see opusCsd).
 *
 * iPhone screen mirroring (ADR-062) uses the same path with AAC-ELD or AAC-LC at 44.1 kHz
 * (startAac / onAac): a media stream (USAGE_MEDIA), its lateness measured on the iPhone's own
 * clock (LatenessClock) since the TV cannot ping it, and the iPhone's volume applied as gain.
 */
final class AudioPlayer {
	/** The system Opus decoder takes the phone encoder's config from Android 10 on. */
	static boolean supported() {
		return android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q;
	}

	private static final String TAG = "NimovoTv";
	private static final int OPUS_RATE = 48000;
	/** iPhone mirroring audio (AAC-ELD / AAC-LC): 44.1 kHz stereo. */
	static final int AAC_RATE = 44_100;
	private static final int CHANNELS = 2;
	private static final int MAX_QUEUED_MS = 120;
	/**
	 * A packet this late on the phone's clock is not played: the sound can
	 * never fall behind the picture by more. The phone's encoder sometimes
	 * fell behind and the sound drifted to 2 s late (2026-11-05); like
	 * scrcpy's audio regulator, latency is bounded by dropping, not grown.
	 */
	private static final long MAX_LATE_US = 150_000;
	private long late;
	/** Opus seek pre-roll when the phone sends none: 80 ms (androidx/media OpusUtil, 3840 samples). */
	private static final long DEFAULT_PRE_ROLL_NS = 80_000_000L;

	private final Object lock = new Object();
	private MediaCodec decoder;
	private AudioTrack track;
	private Thread outputThread;
	private volatile boolean running;
	private byte[] config;
	private long framesWritten;
	/** The sample rate of what plays now (Opus 48 kHz, AAC 44.1 kHz). */
	private volatile int rate = OPUS_RATE;
	/** Set while the iPhone's AAC plays: lateness on its clock (null for the phone's Opus). */
	private volatile LatenessClock aacClock;
	private volatile long lastLateUs;
	private volatile float gain = 1f;
	/**
	 * Audio lag (ms, moving average): phone clock when a written sample will
	 * play (now + what the track still holds) minus its pts, the same measure
	 * as the video's "drawn on phone -> shown". -1 until the clock is known.
	 */
	private volatile double lagMsAverage = -1;
	/** Maps the TV clock to the phone's (StreamReceiver PING/PONG); set by the activity. */
	volatile StreamReceiver clock;
	private long dropped;
	private long packets;

	/** A codec config packet: (re)starts the decoder when it is new. */
	void onConfig(byte[] data, int offset, int size) {
		synchronized (lock) {
			byte[] fresh = java.util.Arrays.copyOfRange(data, offset, offset + size);
			if (running && java.util.Arrays.equals(fresh, config)) {
				return;
			}
			stopLocked();
			config = fresh;
			try {
				MediaFormat format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_OPUS, OPUS_RATE, CHANNELS);
				byte[][] csd = opusCsd(fresh);
				format.setByteBuffer("csd-0", ByteBuffer.wrap(csd[0]));
				format.setByteBuffer("csd-1", ByteBuffer.wrap(csd[1]));
				format.setByteBuffer("csd-2", ByteBuffer.wrap(csd[2]));
				format.setInteger(MediaFormat.KEY_PRIORITY, 0);
				decoder = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_AUDIO_OPUS);
				decoder.configure(format, null, null, 0);
				decoder.start();
				rate = OPUS_RATE;
				track = buildTrack(OPUS_RATE, AudioAttributes.USAGE_GAME, AudioAttributes.CONTENT_TYPE_SONIFICATION);
				track.play();
				running = true;
				framesWritten = 0;
				outputThread = new Thread(this::drainOutput, "NimovoTvAudio");
				outputThread.start();
				Log.i(TAG, "audio decoder " + decoder.getName() + " track buffer "
						+ track.getBufferSizeInFrames() * 1000 / OPUS_RATE + " ms");
			} catch (Exception error) {
				Log.w(TAG, "audio could not start", error);
				stopLocked();
			}
		}
	}

	/** One Opus packet (UDP thread); dropped when the decoder has no room. */
	void onPacket(byte[] data, int offset, int size, long ptsUs) {
		synchronized (lock) {
			if (!running) {
				return;
			}
			StreamReceiver current = clock;
			if (current != null && current.clockKnown()
					&& current.toPhoneUs(android.os.SystemClock.elapsedRealtimeNanos() / 1000) - ptsUs > MAX_LATE_US) {
				late++;
				return;
			}
			try {
				int index = decoder.dequeueInputBuffer(0);
				if (index < 0) {
					dropped++;
					return;
				}
				ByteBuffer input = decoder.getInputBuffer(index);
				if (input == null) {
					return;
				}
				input.clear();
				input.put(data, offset, size);
				decoder.queueInputBuffer(index, 0, size, ptsUs, 0);
				packets++;
			} catch (Exception error) {
				Log.w(TAG, "audio decoder input failed", error);
				stopLocked();
			}
		}
	}

	void stop() {
		synchronized (lock) {
			stopLocked();
			config = null;
			aacClock = null;
		}
	}

	/**
	 * The iPhone's sound starts (protocol thread): an AAC decoder with this csd-0 into a media
	 * track. {@code clock} measures lateness on the iPhone's clock.
	 */
	void startAac(boolean eld, byte[] audioSpecificConfig, LatenessClock clock) {
		synchronized (lock) {
			stopLocked();
			config = null;
			try {
				MediaFormat format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, AAC_RATE, CHANNELS);
				format.setInteger(MediaFormat.KEY_IS_ADTS, 0);
				format.setInteger(MediaFormat.KEY_AAC_PROFILE, eld
						? MediaCodecInfo.CodecProfileLevel.AACObjectELD : MediaCodecInfo.CodecProfileLevel.AACObjectLC);
				format.setByteBuffer("csd-0", ByteBuffer.wrap(audioSpecificConfig));
				format.setInteger(MediaFormat.KEY_PRIORITY, 0);
				decoder = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_AUDIO_AAC);
				decoder.configure(format, null, null, 0);
				decoder.start();
				rate = AAC_RATE;
				track = buildTrack(AAC_RATE, AudioAttributes.USAGE_MEDIA, AudioAttributes.CONTENT_TYPE_MOVIE);
				track.setVolume(gain);
				track.play();
				clock.reset();
				aacClock = clock;
				running = true;
				framesWritten = 0;
				outputThread = new Thread(this::drainOutput, "NimovoTvAudio");
				outputThread.start();
				Log.i(TAG, "iPhone audio " + (eld ? "AAC-ELD" : "AAC-LC") + " decoder " + decoder.getName());
			} catch (Exception error) {
				Log.w(TAG, "iPhone audio could not start", error);
				stopLocked();
				aacClock = null;
			}
		}
	}

	/** One AAC frame from {@code data}'s position (protocol thread); late or unplaceable frames are dropped. */
	void onAac(ByteBuffer data, int size, long ptsUs) {
		synchronized (lock) {
			LatenessClock clock = aacClock;
			if (!running || clock == null) {
				return;
			}
			long lateUs = clock.lateUs(ptsUs, android.os.SystemClock.elapsedRealtimeNanos() / 1000);
			lastLateUs = lateUs;
			if (lateUs > MAX_LATE_US) {
				late++;
				return;
			}
			try {
				int index = decoder.dequeueInputBuffer(0);
				if (index < 0) {
					dropped++;
					return;
				}
				ByteBuffer input = decoder.getInputBuffer(index);
				if (input == null || input.capacity() < size) {
					decoder.queueInputBuffer(index, 0, 0, ptsUs, 0);
					return;
				}
				input.clear();
				ByteBuffer view = data.duplicate();
				view.limit(view.position() + size);
				input.put(view);
				decoder.queueInputBuffer(index, 0, size, ptsUs, 0);
				packets++;
			} catch (Exception error) {
				Log.w(TAG, "iPhone audio decoder input failed", error);
				stopLocked();
				aacClock = null;
			}
		}
	}

	/** Drops the sound not yet played (the iPhone paused or seeked). */
	void flush() {
		synchronized (lock) {
			if (!running) {
				return;
			}
			try {
				decoder.flush();
				track.pause();
				track.flush();
				track.play();
			} catch (Exception error) {
				Log.w(TAG, "audio flush failed", error);
			}
			LatenessClock clock = aacClock;
			if (clock != null) {
				clock.reset();
			}
			framesWritten = 0;
		}
	}

	/** The sender's volume as a linear gain (kept for tracks made later). */
	void setGain(float value) {
		synchronized (lock) {
			gain = Math.max(0f, Math.min(1f, value));
			if (track != null) {
				track.setVolume(gain);
			}
		}
	}

	/** True while the iPhone's sound plays (its lag is not on the phone's clock). */
	boolean playingIphone() {
		return aacClock != null;
	}

	/**
	 * The decoder's three config buffers from the phone encoder's config
	 * packet (MediaCodec CSD for Opus: csd-0 the OpusHead identification
	 * header, csd-1 the pre-skip and csd-2 the seek pre-roll, each in ns as a
	 * native-order long; androidx/media OpusUtil.buildInitializationData).
	 * Android's Opus encoder wraps them in sections of a 64-bit id
	 * ("AOPUSHDR", "AOPUSDLY", "AOPUSPRL") and a native-order 64-bit length
	 * (Genymobile/scrcpy Streamer.fixOpusConfigPacket); a bare OpusHead is
	 * taken as is, its pre-skip read from the header.
	 */
	static byte[][] opusCsd(byte[] config) {
		byte[] header = config;
		long delayNs = -1;
		long preRollNs = DEFAULT_PRE_ROLL_NS;
		ByteBuffer in = ByteBuffer.wrap(config).order(java.nio.ByteOrder.nativeOrder());
		if (config.length >= 16 && new String(config, 0, 8, java.nio.charset.StandardCharsets.US_ASCII).startsWith("AOPUS")) {
			header = null;
			while (in.remaining() >= 16) {
				byte[] id = new byte[8];
				in.get(id);
				long length = in.getLong();
				if (length < 0 || length > in.remaining()) {
					break;
				}
				String name = new String(id, java.nio.charset.StandardCharsets.US_ASCII);
				if (name.equals("AOPUSHDR")) {
					header = new byte[(int) length];
					in.get(header);
				} else if (name.equals("AOPUSDLY") && length == 8) {
					delayNs = in.getLong();
				} else if (name.equals("AOPUSPRL") && length == 8) {
					preRollNs = in.getLong();
				} else {
					in.position(in.position() + (int) length);
				}
			}
			if (header == null) {
				header = config;
			}
		}
		if (delayNs < 0) {
			int preSkip = header.length >= 12 ? ((header[11] & 0xFF) << 8) | (header[10] & 0xFF) : 0;
			delayNs = preSkip * 1_000_000_000L / OPUS_RATE;
		}
		return new byte[][]{header, nativeLong(delayNs), nativeLong(preRollNs)};
	}

	private static byte[] nativeLong(long value) {
		return ByteBuffer.allocate(8).order(java.nio.ByteOrder.nativeOrder()).putLong(value).array();
	}

	/** The attributes of the iPhone's media track (audio focus is requested with the same). */
	static AudioAttributes mediaAttributes() {
		return new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
				.setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build();
	}

	private static AudioTrack buildTrack(int sampleRate, int usage, int contentType) {
		AudioFormat format = new AudioFormat.Builder().setSampleRate(sampleRate)
				.setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build();
		int minimum = AudioTrack.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT);
		AudioTrack.Builder builder = new AudioTrack.Builder()
				.setAudioAttributes(new AudioAttributes.Builder().setUsage(usage).setContentType(contentType).build())
				.setAudioFormat(format)
				.setBufferSizeInBytes(Math.max(minimum * 2, sampleRate * CHANNELS * 2 * MAX_QUEUED_MS / 1000))
				.setTransferMode(AudioTrack.MODE_STREAM);
		if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
			builder.setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY);
		}
		return builder.build();
	}

	/** Decoded PCM -> the track, never more than MAX_QUEUED_MS ahead of what it plays. */
	private void drainOutput() {
		MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
		MediaCodec codec;
		AudioTrack out;
		int sampleRate;
		synchronized (lock) {
			codec = decoder;
			out = track;
			sampleRate = rate;
		}
		if (codec == null || out == null) {
			return;
		}
		byte[] pcm = new byte[0];
		try {
			while (running) {
				int index;
				try {
					index = codec.dequeueOutputBuffer(info, 10_000);
				} catch (IllegalStateException flushed) {
					// flush() from the input side raced this dequeue: go on with the same codec
					if (flushed instanceof MediaCodec.CodecException
							&& !((MediaCodec.CodecException) flushed).isTransient()) {
						throw flushed;
					}
					android.os.SystemClock.sleep(5);
					continue;
				}
				if (index < 0) {
					continue;
				}
				ByteBuffer output = codec.getOutputBuffer(index);
				if (output != null && info.size > 0) {
					if (pcm.length < info.size) {
						pcm = new byte[info.size];
					}
					output.position(info.offset);
					output.get(pcm, 0, info.size);
					long queued = framesWritten - (out.getPlaybackHeadPosition() & 0xFFFFFFFFL);
					if (queued * 1000 / sampleRate > MAX_QUEUED_MS) {
						dropped++;
					} else {
						int written = out.write(pcm, 0, info.size, AudioTrack.WRITE_NON_BLOCKING);
						if (written > 0) {
							framesWritten += written / (CHANNELS * 2);
							noteLag(info.presentationTimeUs, queued, sampleRate);
						}
					}
				}
				codec.releaseOutputBuffer(index, false);
			}
		} catch (Exception error) {
			if (running) {
				Log.w(TAG, "audio decoder stopped", error);
			}
		}
	}

	/** Moving average lag in ms; -1 when unknown. */
	double lagMs() {
		return lagMsAverage;
	}

	private void noteLag(long ptsUs, long queuedFrames, int sampleRate) {
		double lag;
		if (aacClock != null) {
			// iPhone: how late it arrived on its own clock plus what the track still holds
			lag = (lastLateUs + queuedFrames * 1_000_000L / sampleRate) / 1000.0;
		} else {
			StreamReceiver current = clock;
			if (current == null || !current.clockKnown()) {
				return;
			}
			long nowUs = android.os.SystemClock.elapsedRealtimeNanos() / 1000;
			lag = (current.toPhoneUs(nowUs) + queuedFrames * 1_000_000L / sampleRate - ptsUs) / 1000.0;
		}
		lagMsAverage = lagMsAverage < 0 ? lag : lagMsAverage * 0.95 + lag * 0.05;
	}

	private void stopLocked() {
		boolean was = running;
		running = false;
		aacClock = null;
		if (outputThread != null && Thread.currentThread() != outputThread) {
			try {
				outputThread.join(200);
			} catch (InterruptedException ignored) {
			}
		}
		outputThread = null;
		if (decoder != null) {
			try {
				decoder.stop();
			} catch (Exception ignored) {
			}
			decoder.release();
			decoder = null;
		}
		if (track != null) {
			try {
				track.stop();
			} catch (Exception ignored) {
			}
			track.release();
			track = null;
		}
		if (was) {
			Log.i(TAG, "audio stopped: " + packets + " packets, " + dropped + " dropped, " + late + " too late");
		}
		packets = 0;
		dropped = 0;
		late = 0;
		lagMsAverage = -1;
	}
}
