// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 Apadev
package com.nimovo.tv;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** The settings panel's rows, each only when it applies (screen spec §2 M). Pure Java. */
final class MenuModel {
	/** Top to bottom: the session's way out first, the destructive row last. */
	enum Row { DISCONNECT, PAUSE, STOP_IPHONE, IPHONE_SWITCH, IPHONE_ACCESS, ABOUT, UNPAIR }

	private MenuModel() {
	}

	/**
	 * @param session       the source connecting or playing on screen (NONE elsewhere): its way out
	 *                      comes first, so Back then OK always ends it
	 * @param pausable      a game or a browser stream is playing (not just connecting)
	 * @param iphoneBundled this build has iPhone screen mirroring and the device can run it
	 * @param iphoneOn      the owner left iPhone screen mirroring on
	 * @param paired        the TV is in a family; removing it is offered only outside a session
	 *                      (never mid-game), which also keeps the panel at five rows at most
	 */
	static List<Row> rows(SourceArbiter.Source session, boolean pausable, boolean iphoneBundled, boolean iphoneOn,
			boolean paired) {
		List<Row> rows = new ArrayList<>();
		boolean iphoneSession = session == SourceArbiter.Source.IPHONE;
		if (iphoneSession) {
			rows.add(Row.STOP_IPHONE);
		} else if (session == SourceArbiter.Source.PHONE) {
			rows.add(Row.DISCONNECT);
			if (pausable) {
				rows.add(Row.PAUSE);
			}
		}
		// While an iPhone mirrors, the switch and access rows would only repeat "stop" in other words.
		if (iphoneBundled && !iphoneSession) {
			rows.add(Row.IPHONE_SWITCH);
			if (iphoneOn) {
				rows.add(Row.IPHONE_ACCESS);
			}
		}
		rows.add(Row.ABOUT);
		if (paired && session == SourceArbiter.Source.NONE) {
			rows.add(Row.UNPAIR);
		}
		return Collections.unmodifiableList(rows);
	}

	/**
	 * The row the panel opens on: the first that neither toggles a setting (OK on the switch would
	 * flip it at once) nor removes the TV. ABOUT is always there, so one is always found.
	 */
	static Row initialFocus(List<Row> rows) {
		for (Row row : rows) {
			if (row != Row.IPHONE_SWITCH && row != Row.UNPAIR) {
				return row;
			}
		}
		return Row.ABOUT;
	}
}
