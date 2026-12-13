// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 Apadev
package com.nimovo.tv;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.List;

public class MenuModelTest {
	private static final SourceArbiter.Source NONE = SourceArbiter.Source.NONE;
	private static final SourceArbiter.Source PHONE = SourceArbiter.Source.PHONE;
	private static final SourceArbiter.Source IPHONE = SourceArbiter.Source.IPHONE;

	@Test
	public void homeUnpairedWithIphone() {
		List<MenuModel.Row> rows = MenuModel.rows(NONE, false, true, true, false);
		assertEquals(List.of(MenuModel.Row.IPHONE_SWITCH, MenuModel.Row.IPHONE_ACCESS, MenuModel.Row.ABOUT), rows);
		assertEquals("never the switch: OK would flip it at once", MenuModel.Row.IPHONE_ACCESS,
				MenuModel.initialFocus(rows));
	}

	@Test
	public void phoneGamePlayingOnAPairedTvOpensOnDisconnect() {
		List<MenuModel.Row> rows = MenuModel.rows(PHONE, true, true, true, true);
		assertEquals("no unpair mid-game: five rows at most", List.of(MenuModel.Row.DISCONNECT, MenuModel.Row.PAUSE,
				MenuModel.Row.IPHONE_SWITCH, MenuModel.Row.IPHONE_ACCESS, MenuModel.Row.ABOUT), rows);
		assertEquals("Back then OK always ends the session", MenuModel.Row.DISCONNECT, MenuModel.initialFocus(rows));
	}

	@Test
	public void phoneConnectingHasTheWayOutButNoPause() {
		List<MenuModel.Row> rows = MenuModel.rows(PHONE, false, false, false, false);
		assertEquals(List.of(MenuModel.Row.DISCONNECT, MenuModel.Row.ABOUT), rows);
		assertEquals(MenuModel.Row.DISCONNECT, MenuModel.initialFocus(rows));
	}

	@Test
	public void iphoneSessionGetsStopOnlyAndHidesTheIphoneSettings() {
		List<MenuModel.Row> rows = MenuModel.rows(IPHONE, false, true, true, true);
		assertEquals(List.of(MenuModel.Row.STOP_IPHONE, MenuModel.Row.ABOUT), rows);
		assertEquals(MenuModel.Row.STOP_IPHONE, MenuModel.initialFocus(rows));
		assertFalse(rows.contains(MenuModel.Row.PAUSE));
	}

	@Test
	public void unpairIsLastAndNeverFocusedFirst() {
		List<MenuModel.Row> release = MenuModel.rows(NONE, false, false, false, true);
		assertEquals(List.of(MenuModel.Row.ABOUT, MenuModel.Row.UNPAIR), release);
		assertEquals(MenuModel.Row.ABOUT, MenuModel.initialFocus(release));
		List<MenuModel.Row> switchedOff = MenuModel.rows(NONE, false, true, false, true);
		assertEquals(List.of(MenuModel.Row.IPHONE_SWITCH, MenuModel.Row.ABOUT, MenuModel.Row.UNPAIR), switchedOff);
		assertEquals("only toggle and destructive rows besides: About", MenuModel.Row.ABOUT,
				MenuModel.initialFocus(switchedOff));
	}

	@Test
	public void unpairOnlyOutsideASession() {
		assertFalse(MenuModel.rows(PHONE, false, false, false, true).contains(MenuModel.Row.UNPAIR));
		assertTrue(MenuModel.rows(NONE, false, false, false, true).contains(MenuModel.Row.UNPAIR));
	}

	@Test
	public void accessRowOnlyWhenMirroringIsOn() {
		assertFalse(MenuModel.rows(NONE, false, true, false, false).contains(MenuModel.Row.IPHONE_ACCESS));
		assertTrue(MenuModel.rows(NONE, false, true, false, false).contains(MenuModel.Row.IPHONE_SWITCH));
	}

	@Test
	public void releaseBuildWithoutTheModuleHidesEveryIphoneRow() {
		assertEquals(List.of(MenuModel.Row.ABOUT), MenuModel.rows(NONE, false, false, true, false));
	}
}
