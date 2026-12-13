// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 Apadev
package com.nimovo.tv;

import android.content.Context;

import java.util.Collections;
import java.util.List;

/**
 * Release builds do not link the GPL :mirror module until design step 5 (build.gradle), so
 * iPhone screen mirroring is never available here and every screen hides it.
 */
final class IphoneMirrors {
	private IphoneMirrors() {
	}

	static IphoneMirror create(Context context, IphoneMirror.Listener listener) {
		return new IphoneMirror() {
			@Override
			public boolean available() {
				return false;
			}

			@Override
			public void start(String name, int access, boolean ownMdns) {
			}

			@Override
			public void stop() {
			}

			@Override
			public boolean isRunning() {
				return false;
			}

			@Override
			public void disconnect() {
			}

			@Override
			public void reannounce() {
			}

			@Override
			public KeyFrame latestKeyFrame() {
				return null;
			}

			@Override
			public String describe() {
				return "";
			}

			@Override
			public DecoderTuning decoderTuning() {
				return DecoderTuning.BASIC;
			}

			@Override
			public LatenessClock newClock() {
				return new LatenessClock() {
					@Override
					public long lateUs(long ptsUs, long arrivalUs) {
						return 0;
					}

					@Override
					public void reset() {
					}
				};
			}

			@Override
			public List<Licences.Entry> licences() {
				return Collections.emptyList();
			}
		};
	}
}
