// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 Apadev
package com.nimovo.tv;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * The TV's screens as one small state machine (screen spec §1-§3): which full screen shows,
 * what OK, BACK, MENU and Play/Pause do on it, and the timeouts (lost, connecting, no picture,
 * offline). Overlays (menu, dialog, About) are the activity's. Pure Java, main thread only;
 * every method takes the clock ({@code SystemClock.uptimeMillis()}) so tests drive the time.
 */
final class TvFlow {
	enum Screen { HOME, CONNECTING, PLAYING, PIN, LOST, NO_NETWORK, START_FAILED, NO_PICTURE }

	enum Key { OK, BACK, MENU, PLAY_PAUSE }

	enum Action {
		NONE,
		/** Top level: let the system leave the app. */
		LEAVE_APP,
		OPEN_MENU,
		/** REMOTE pause_toggle to the game (never for an iPhone). */
		PAUSE_TOGGLE,
		/** Stop waiting (lost) or leave the error; a source still connected is dropped; the receivers keep listening. */
		GO_HOME,
		/** Cancel the iPhone PIN (disconnect the iPhone). */
		CANCEL_PIN,
		NETWORK_SETTINGS,
		RETRY_START,
		/** "No picture": start the picture again for the source that is still connected. */
		RETRY_PICTURE,
	}

	/** What a tick changed by itself. */
	enum Timeout {
		NONE,
		/** LOST waited long enough: home. */
		LOST_GAVE_UP,
		/**
		 * CONNECTING showed no frame in time: the picture stops (the screen says "no picture"); the
		 * source stays connected until Try again, OK or the timeout.
		 */
		NO_PICTURE,
		/** The "no picture" screen went home by itself: the held source must be dropped now. */
		NO_PICTURE_DONE,
	}

	/** The phone retries for two minutes (TvOutputController.GIVE_UP_SEC); then home again. */
	static final long LOST_FOR_MS = 120_000;
	/** iOS does not reconnect by itself: an iPhone that vanished is waited for briefly. */
	static final long IPHONE_LOST_FOR_MS = 10_000;
	static final long CONNECTING_FOR_MS = 15_000;
	static final long NO_PICTURE_FOR_MS = 10_000;
	/** No network this long before the screen says so (no flicker on a short drop). */
	static final long OFFLINE_AFTER_MS = 3_000;
	/** The cable tip shows only on the second drop within this window. */
	static final long TIP_WINDOW_MS = 10 * 60_000;
	/** A screen that waits without a button says what Back does once it has shown this long. */
	static final long BACK_HINT_AFTER_MS = 5_000;

	private enum Stage { IDLE, CONNECTING, PLAYING, LOST, NO_PICTURE }

	private Stage stage = Stage.IDLE;
	private SourceArbiter.Source source = SourceArbiter.Source.NONE;
	private long stageAt;
	private boolean pin;
	private boolean startFailed;
	private boolean online = true;
	private long offlineSince;
	private boolean dropSeen;
	private long previousDropAt;
	private boolean tip;
	/** START_FAILED and NO_PICTURE in a row, until a picture shows or the receiver starts. */
	private int failures;

	// --- events -------------------------------------------------------------------------

	/** A source started a stream (it already owns the screen). */
	void streamStarted(SourceArbiter.Source from, long now) {
		stage = Stage.CONNECTING;
		source = from;
		stageAt = now;
	}

	/** The first frame went to the screen; true when that ended CONNECTING. */
	boolean rendered(long now) {
		if (stage != Stage.CONNECTING) {
			return false;
		}
		stage = Stage.PLAYING;
		stageAt = now;
		failures = 0;
		return true;
	}

	/** The owning source ended by itself; {@code lost}: without a goodbye. */
	void streamEnded(SourceArbiter.Source from, boolean lost, long now) {
		if (!lost) {
			goHome();
			return;
		}
		boolean phone = from == SourceArbiter.Source.PHONE;
		tip = phone && dropSeen && now - previousDropAt <= TIP_WINDOW_MS;
		if (phone) {
			dropSeen = true;
			previousDropAt = now;
		}
		stage = Stage.LOST;
		source = from;
		stageAt = now;
	}

	/** The decoder could not start for the current source (the caller stops the picture and holds the source). */
	void decoderFailed(long now) {
		failures++;
		stage = Stage.NO_PICTURE;
		stageAt = now;
	}

	/**
	 * Try again on "no picture": back to CONNECTING (with a fresh timeout) for the same source;
	 * false when there is nothing to retry (the caller then goes home).
	 */
	boolean retryPicture(long now) {
		if (stage != Stage.NO_PICTURE || source == SourceArbiter.Source.NONE) {
			return false;
		}
		stage = Stage.CONNECTING;
		stageAt = now;
		return true;
	}

	/** Back to the home screen (the current source, if any, was dropped by the caller). */
	void goHome() {
		stage = Stage.IDLE;
		source = SourceArbiter.Source.NONE;
	}

	void pinRequested() {
		pin = true;
	}

	void pinDone() {
		pin = false;
	}

	/** StreamReceiver started (or not): a TV that cannot listen says so instead of "open a game". */
	void receiverStarted(boolean ok) {
		startFailed = !ok;
		failures = ok ? 0 : failures + 1;
	}

	void network(boolean up, long now) {
		if (up) {
			online = true;
		} else if (online) {
			online = false;
			offlineSince = now;
		}
	}

	/** Timeouts; call every few hundred ms. */
	Timeout tick(long now) {
		if (stage == Stage.LOST && now - stageAt >= lostLimit()) {
			goHome();
			return Timeout.LOST_GAVE_UP;
		}
		if (stage == Stage.CONNECTING && now - stageAt >= CONNECTING_FOR_MS) {
			failures++;
			stage = Stage.NO_PICTURE;
			stageAt = now;
			return Timeout.NO_PICTURE;
		}
		if (stage == Stage.NO_PICTURE && now - stageAt >= NO_PICTURE_FOR_MS) {
			goHome();
			return Timeout.NO_PICTURE_DONE;
		}
		return Timeout.NONE;
	}

	// --- state ----------------------------------------------------------------------------

	Screen screen(long now) {
		if (pin) {
			return Screen.PIN;
		}
		switch (stage) {
			case CONNECTING:
				return Screen.CONNECTING;
			case PLAYING:
				return Screen.PLAYING;
			case LOST:
				return Screen.LOST;
			case NO_PICTURE:
				return Screen.NO_PICTURE;
			default:
				break;
		}
		if (startFailed) {
			return Screen.START_FAILED;
		}
		if (!online && now - offlineSince >= OFFLINE_AFTER_MS) {
			return Screen.NO_NETWORK;
		}
		return Screen.HOME;
	}

	/** The source the current stream screen is about (NONE on home and the errors that are not about one). */
	SourceArbiter.Source source() {
		return source;
	}

	/** The source of the stream on screen, connecting or playing (the menu's way out); NONE elsewhere. */
	SourceArbiter.Source session(long now) {
		Screen s = screen(now);
		return s == Screen.CONNECTING || s == Screen.PLAYING ? source : SourceArbiter.Source.NONE;
	}

	boolean playingPhone(long now) {
		return screen(now) == Screen.PLAYING && source == SourceArbiter.Source.PHONE;
	}

	/** LOST shows the cable tip: only on the second phone drop within TIP_WINDOW_MS. */
	boolean lostTip() {
		return stage == Stage.LOST && tip;
	}

	/** START_FAILED or NO_PICTURE for the second time in a row or more: the screen adds the power hint. */
	boolean repeatFailure(long now) {
		Screen s = screen(now);
		return failures >= 2 && (s == Screen.START_FAILED || s == Screen.NO_PICTURE);
	}

	long lostLimit() {
		return source == SourceArbiter.Source.IPHONE ? IPHONE_LOST_FOR_MS : LOST_FOR_MS;
	}

	/** The screen stays on (a code on home is the activity's own rule). */
	boolean keepsAwake(long now) {
		Screen s = screen(now);
		return s != Screen.HOME && s != Screen.NO_NETWORK && s != Screen.START_FAILED;
	}

	/**
	 * A remote key that no focused button took (screen spec §3). OK on home and on the error
	 * screens is taken by their focused button first.
	 */
	Action key(Key key, long now) {
		Screen s = screen(now);
		boolean iphone = source == SourceArbiter.Source.IPHONE;
		switch (s) {
			case HOME:
			case NO_NETWORK:
				return key == Key.BACK ? Action.LEAVE_APP : key == Key.MENU ? Action.OPEN_MENU : Action.NONE;
			case START_FAILED:
				return key == Key.BACK ? Action.LEAVE_APP : key == Key.OK ? Action.RETRY_START : Action.NONE;
			case CONNECTING:
				return key == Key.BACK || key == Key.MENU ? Action.OPEN_MENU : Action.NONE;
			case PLAYING:
				if (key == Key.BACK || key == Key.MENU) {
					return Action.OPEN_MENU;
				}
				if (iphone) {
					return key == Key.OK ? Action.OPEN_MENU : Action.NONE;
				}
				return Action.PAUSE_TOGGLE;
			case PIN:
				return key == Key.BACK ? Action.CANCEL_PIN : Action.NONE;
			case LOST:
				return key == Key.BACK ? Action.GO_HOME : key == Key.MENU ? Action.OPEN_MENU : Action.NONE;
			case NO_PICTURE:
				return key == Key.OK ? Action.RETRY_PICTURE : key == Key.BACK ? Action.GO_HOME : Action.NONE;
			default:
				return Action.NONE;
		}
	}

	/**
	 * What the Back hint names on a screen that waits without a button (lost, PIN): GO_HOME or
	 * CANCEL_PIN, the same action BACK takes there; NONE on every other screen.
	 */
	Action backHint(long now) {
		Screen s = screen(now);
		return s == Screen.LOST || s == Screen.PIN ? key(Key.BACK, now) : Action.NONE;
	}

	/**
	 * The centre screen's buttons, primary first (it takes the initial focus); empty on the
	 * screens without one. Offline, the second one opens Settings: a remote without a MENU key
	 * still reaches the panel (TV-DM).
	 */
	List<Action> buttons(long now) {
		switch (screen(now)) {
			case NO_NETWORK:
				return Arrays.asList(Action.NETWORK_SETTINGS, Action.OPEN_MENU);
			case START_FAILED:
				return Collections.singletonList(Action.RETRY_START);
			case NO_PICTURE:
				return Arrays.asList(Action.RETRY_PICTURE, Action.GO_HOME);
			default:
				return Collections.emptyList();
		}
	}
}
