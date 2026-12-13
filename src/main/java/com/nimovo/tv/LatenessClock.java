// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 Apadev
package com.nimovo.tv;

/** How late a packet arrives on a sender clock the TV does not share (iPhone audio). One feeding thread. */
interface LatenessClock {
	/** Notes one arrival; microseconds later than the best recent one (never negative). */
	long lateUs(long ptsUs, long arrivalUs);

	/** Forget the baseline (new session, or the sender flushed). */
	void reset();
}
