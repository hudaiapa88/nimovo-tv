// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 Apadev
package com.nimovo.tv;

/**
 * Which source owns the screen (ADR-062): the newest one wins, the same rule as "a new valid
 * HELLO always wins" inside StreamReceiver. PHONE is StreamReceiver (a game app or a web page),
 * IPHONE is iPhone screen mirroring. Main thread only; pure Java (unit tested).
 */
final class SourceArbiter {
	enum Source { NONE, PHONE, IPHONE }

	interface Owner {
		/** Stop showing {@code old} (decoder + audio) and tell it to go: BYE for a phone, disconnect for an iPhone. */
		void release(Source old);
	}

	private final Owner owner;
	private Source current = Source.NONE;

	SourceArbiter(Owner owner) {
		this.owner = owner;
	}

	Source current() {
		return current;
	}

	/** {@code next} started a stream: it takes the screen; the previous one is released first. */
	void claim(Source next) {
		if (current != Source.NONE && current != next) {
			owner.release(current);
		}
		current = next;
	}

	/** {@code source} ended by itself; true if it owned the screen (the caller then shows home or lost). */
	boolean ended(Source source) {
		if (source == Source.NONE || current != source) {
			return false; // a released source's late end: ignore
		}
		current = Source.NONE;
		return true;
	}

	/** The TV dropped the current source itself (Back, a menu row, a timeout); it is released. */
	Source drop() {
		Source old = current;
		current = Source.NONE;
		if (old != Source.NONE) {
			owner.release(old);
		}
		return old;
	}

	/** Forget the owner without releasing anything (onStop already stopped every receiver). */
	void reset() {
		current = Source.NONE;
	}
}
