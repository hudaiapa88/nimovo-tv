// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 Apadev
package com.nimovo.tv;

import android.content.Context;

/** Every build links the GPL :mirror module (ADR-062), so every build gets the real iPhone receiver. */
final class IphoneMirrors {
	private IphoneMirrors() {
	}

	static IphoneMirror create(Context context, IphoneMirror.Listener listener) {
		return new UxIphoneMirror(context, listener);
	}
}
