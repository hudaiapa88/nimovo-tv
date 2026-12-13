// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 Apadev
package com.nimovo.tv;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Decoder chip workarounds the VideoDecoder applies: which decoders to skip, and the
 * MediaFormat integer keys per configure attempt (most to least risky; a decoder that refuses
 * a key is recreated and tried with the next attempt's keys). Debug builds use the :mirror
 * module's tables; {@link #BASIC} is the app's own short list for builds without it.
 */
interface DecoderTuning {
	boolean blacklisted(String name, int sdk, boolean emulator);

	/** False for decoders whose adaptive playback breaks on a new SPS. */
	boolean adaptivePlaybackOk(String name);

	/** The keys for attempt {@code tryNum} (0 first); empty when nothing is left to try. */
	Map<String, Integer> lowLatencyKeys(String name, int sdk, int tryNum, boolean standardLowLatency);

	/** Attempts that set keys; the attempt after the last sets none. */
	int maxTries();

	/**
	 * The standard low-latency key where the decoder has it (Android 11+), else the two vendor
	 * keys moonlight-android's decoder errata name for Amlogic chips; then a plain configure.
	 */
	DecoderTuning BASIC = new DecoderTuning() {
		@Override
		public boolean blacklisted(String name, int sdk, boolean emulator) {
			String n = name.toLowerCase(Locale.ROOT);
			return !emulator && n.startsWith("omx.google");
		}

		@Override
		public boolean adaptivePlaybackOk(String name) {
			return true;
		}

		@Override
		public Map<String, Integer> lowLatencyKeys(String name, int sdk, int tryNum, boolean standardLowLatency) {
			if (tryNum > 0) {
				return Collections.emptyMap();
			}
			Map<String, Integer> keys = new LinkedHashMap<>();
			keys.put("priority", 0);
			if (standardLowLatency) {
				keys.put("low-latency", 1);
			}
			if (name.toLowerCase(Locale.ROOT).contains("amlogic")) {
				keys.put("vendor.low-latency.enable", 1);
				keys.put("vdec-lowlatency", 1);
			}
			return keys;
		}

		@Override
		public int maxTries() {
			return 1;
		}
	};
}
