// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 Apadev
package com.nimovo.tv;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import com.nimovo.tv.mirror.DecoderQuirks;
import com.nimovo.tv.mirror.MirrorClock;
import com.nimovo.tv.mirror.MirrorNative;
import com.nimovo.tv.mirror.MirrorProfile;
import com.nimovo.tv.mirror.MirrorReceiver;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** {@link IphoneMirror} over the :mirror module's {@link MirrorReceiver} (mirror/INTEGRATION.md §2). */
final class UxIphoneMirror implements IphoneMirror {
	private static final String TAG = "NimovoTv";

	private final Context context;
	private final Listener listener;
	private final Handler main = new Handler(Looper.getMainLooper());
	private final MirrorReceiver receiver;
	/** The H.265 probe and display mode; probed once per process (blocking, off the main thread). */
	private MirrorProfile profile;
	private int startGeneration;

	UxIphoneMirror(Context context, Listener listener) {
		this.context = context.getApplicationContext();
		this.listener = listener;
		this.receiver = new MirrorReceiver(this.context, events);
	}

	@Override
	public boolean available() {
		return MirrorReceiver.available();
	}

	@Override
	public void start(String name, int access, boolean ownMdns) {
		int generation = ++startGeneration;
		Runnable go = () -> {
			if (generation != startGeneration) {
				return; // stopped or restarted meanwhile
			}
			MirrorReceiver.Config config = new MirrorReceiver.Config().name(name)
					.access(access == ACCESS_PIN ? MirrorNative.ACCESS_PIN : MirrorNative.ACCESS_OPEN)
					.allowTakeover(false).forceOwnResponder(ownMdns).profile(profile);
			if (!receiver.start(config)) {
				listener.onIphoneDiscoverable(false);
			}
		};
		if (profile != null) {
			go.run();
			return;
		}
		new Thread(() -> {
			MirrorProfile detected = MirrorProfile.detect(context, false);
			main.post(() -> {
				profile = detected;
				go.run();
			});
		}, "NimovoTv-mirror-start").start();
	}

	@Override
	public void stop() {
		startGeneration++;
		receiver.stop();
	}

	@Override
	public boolean isRunning() {
		return receiver.isRunning();
	}

	@Override
	public void disconnect() {
		receiver.disconnect();
	}

	@Override
	public void reannounce() {
		receiver.reannounce();
	}

	@Override
	public KeyFrame latestKeyFrame() {
		MirrorReceiver.KeyFrame k = receiver.latestKeyFrame();
		return k == null ? null : new KeyFrame(k.data, k.ptsUs, k.configSize == k.data.length);
	}

	@Override
	public String describe() {
		return receiver.describe();
	}

	@Override
	public DecoderTuning decoderTuning() {
		return QUIRKS;
	}

	@Override
	public LatenessClock newClock() {
		MirrorClock clock = new MirrorClock();
		return new LatenessClock() {
			@Override
			public long lateUs(long ptsUs, long arrivalUs) {
				return clock.lateUs(ptsUs, arrivalUs);
			}

			@Override
			public void reset() {
				clock.reset();
			}
		};
	}

	@Override
	public List<Licences.Entry> licences() {
		List<Licences.Entry> list = new ArrayList<>();
		list.add(new Licences.Entry("Nimovo TV", "GPL-3.0-only", "nimovo_tv_notice.txt", "gpl-3.0.txt"));
		list.add(new Licences.Entry("UxPlay", "GPL-3.0-or-later", "gpl-3.0.txt"));
		list.add(new Licences.Entry("playfair", "GPL-3.0-only", "gpl-3.0.txt"));
		list.add(new Licences.Entry("llhttp", "MIT", "mit_llhttp.txt"));
		list.add(new Licences.Entry("csrp (UxPlay lib/srp.c)", "MIT", "mit_csrp.txt"));
		list.add(new Licences.Entry("time64 (libplist)", "MIT", "mit_time64.txt"));
		list.add(new Licences.Entry("jsmn (libplist)", "MIT", "mit_jsmn.txt"));
		list.add(new Licences.Entry("libplist 2.6.0", "LGPL-2.1-or-later", "lgpl-2.1.txt"));
		list.add(new Licences.Entry("OpenSSL 3.5", "Apache-2.0", "apache-2.0.txt"));
		list.add(new Licences.Entry("CastBay", "GPL-3.0-only", "gpl-3.0.txt"));
		list.add(new Licences.Entry("jqssun Android receiver", "GPL-3.0-only", "gpl-3.0.txt"));
		list.add(new Licences.Entry("moonlight-android", "GPL-3.0-only", "gpl-3.0.txt"));
		return list;
	}

	private static final DecoderTuning QUIRKS = new DecoderTuning() {
		@Override
		public boolean blacklisted(String name, int sdk, boolean emulator) {
			return DecoderQuirks.blacklisted(name, sdk, emulator);
		}

		@Override
		public boolean adaptivePlaybackOk(String name) {
			return DecoderQuirks.adaptivePlaybackOk(name);
		}

		@Override
		public Map<String, Integer> lowLatencyKeys(String name, int sdk, int tryNum, boolean standardLowLatency) {
			return DecoderQuirks.lowLatencyKeys(name, sdk, tryNum, standardLowLatency);
		}

		@Override
		public int maxTries() {
			return DecoderQuirks.MAX_TRIES;
		}
	};

	private final MirrorReceiver.Listener events = new MirrorReceiver.Listener() {
		@Override
		public void onMirrorStarted(int width, int height, boolean hevc) {
			listener.onIphoneStarted(width, height, hevc);
		}

		@Override
		public void onMirrorFrame(ByteBuffer data, int size, int configSize, long ptsUs, int flags) {
			listener.onIphoneFrame(data, size, ptsUs, (flags & MirrorNative.FLAG_KEY) != 0, configSize == size);
		}

		@Override
		public void onMirrorEnded(boolean lost) {
			listener.onIphoneEnded(lost);
		}

		@Override
		public void onPinRequested(String pin) {
			listener.onIphonePin(pin);
		}

		@Override
		public void onPinDone() {
			listener.onIphonePinDone();
		}

		@Override
		public void onSenderRefused() {
			Log.i(TAG, "an iPhone was refused (busy or not allowed)");
		}

		@Override
		public void onMirrorPaused(boolean paused) {
			listener.onIphonePaused(paused);
		}

		@Override
		public void onMirrorVolume(float gain) {
			listener.onIphoneVolume(gain);
		}

		@Override
		public void onMirrorAudioStarted(int ct, byte[] audioSpecificConfig) {
			listener.onIphoneAudioStarted(ct == MirrorNative.AUDIO_CT_AAC_ELD, audioSpecificConfig);
		}

		@Override
		public void onMirrorAudio(ByteBuffer data, int size, long ptsUs) {
			listener.onIphoneAudio(data, size, ptsUs);
		}

		@Override
		public void onMirrorAudioFlush() {
			listener.onIphoneAudioFlush();
		}

		@Override
		public void onAdvertised(boolean ownResponder) {
			listener.onIphoneDiscoverable(true);
		}

		@Override
		public void onReceiverFailed(String reason) {
			Log.w(TAG, "iPhone screen mirroring not discoverable: " + reason);
			listener.onIphoneDiscoverable(false);
		}
	};
}
