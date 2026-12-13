// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 Apadev
package com.nimovo.tv;

import android.content.Context;

/**
 * Debug builds link the GPL :mirror module (build.gradle debugImplementation), so they get the
 * real iPhone screen mirroring receiver. src/release has a stand-in with the same name.
 */
final class IphoneMirrors {
	private IphoneMirrors() {
	}

	static IphoneMirror create(Context context, IphoneMirror.Listener listener) {
		return new UxIphoneMirror(context, listener);
	}
}
