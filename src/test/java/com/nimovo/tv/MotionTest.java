// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 Apadev
package com.nimovo.tv;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.animation.ObjectAnimator;
import android.os.Looper;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.time.Duration;

/** Motion that carries behaviour: the pulse restarts, the panel leaves whole, a toggle updates in place. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class MotionTest {
	private ActivityController<MainActivity> controller;
	private MainActivity activity;

	@Before
	public void setUp() {
		controller = Robolectric.buildActivity(MainActivity.class).create().start().visible();
		activity = controller.get();
		idle(300);
	}

	@After
	public void tearDown() {
		controller.destroy();
	}

	@Test
	public void pressedFillsAreTheDarkerShades() {
		assertEquals(TvStyle.ORANGE_PRESS, TvStyle.pressedFill(TvStyle.ORANGE_BTN));
		assertEquals(TvStyle.RED_INK, TvStyle.pressedFill(TvStyle.RED));
		assertEquals(TvStyle.LINE, TvStyle.pressedFill(TvStyle.SURFACE));
		assertEquals(TvStyle.YELLOW_PRESS, TvStyle.pressedFill(TvStyle.YELLOW));
		assertEquals(TvStyle.ON_NIGHT_PRESS, TvStyle.pressedFill(TvStyle.ON_NIGHT_FILL));
	}

	@Test
	public void connectingPulseRunsEveryTimeAndStopsAtFullSize() throws Exception {
		TvFlow flow = (TvFlow) field("flow");
		ObjectAnimator pulse = (ObjectAnimator) field("markPulse");
		View mark = (View) field("centerMark");
		for (int round = 0; round < 2; round++) {
			flow.streamStarted(SourceArbiter.Source.PHONE, SystemClock.uptimeMillis());
			call("render");
			// Checked at once: Robolectric caps an infinite repeat, so the loop would end in idle time.
			assertEquals("round " + round, TvStyle.motionOn(), pulse.isStarted());
			idle(100);
			flow.goHome();
			call("render");
			assertFalse(pulse.isStarted());
			assertEquals(1f, mark.getScaleX(), 0f);
			assertEquals(1f, mark.getScaleY(), 0f);
		}
	}

	@Test
	public void panelKeepsItsRowsUntilItHasSlidOut() throws Exception {
		overlay("MENU");
		LinearLayout rows = (LinearLayout) field("menuRows");
		int count = rows.getChildCount();
		assertTrue(count > 0);
		overlay("NONE");
		assertEquals("rows stay while the panel slides out", count, rows.getChildCount());
		assertEquals("but take no focus", ViewGroup.FOCUS_BLOCK_DESCENDANTS,
				((ViewGroup) field("menuPanel")).getDescendantFocusability());
		idle(TvStyle.PANEL_OUT_MS + 100);
		assertEquals(0, rows.getChildCount());
		assertEquals(View.GONE, ((View) field("menuPanel")).getVisibility());
	}

	@Test
	public void iphoneToggleUpdatesTheRowsInPlace() throws Exception {
		set("iphoneBundled", true);
		set("iphoneEnabled", true);
		overlay("MENU");
		LinearLayout rows = (LinearLayout) field("menuRows");
		View switchRow = rowView(rows, MenuModel.Row.IPHONE_SWITCH);
		assertNotNull(switchRow);
		assertNotNull(rowView(rows, MenuModel.Row.IPHONE_ACCESS));

		set("iphoneEnabled", false);
		call("syncMenuRows");
		assertSame("the switch row keeps its view", switchRow, rowView(rows, MenuModel.Row.IPHONE_SWITCH));
		assertEquals(null, rowView(rows, MenuModel.Row.IPHONE_ACCESS));

		set("iphoneEnabled", true);
		call("syncMenuRows");
		assertSame(switchRow, rowView(rows, MenuModel.Row.IPHONE_SWITCH));
		int switchAt = rows.indexOfChild(switchRow);
		assertSame("access comes back right below the switch", MenuModel.Row.IPHONE_ACCESS,
				rows.getChildAt(switchAt + 1).getTag());
	}

	private static View rowView(LinearLayout rows, MenuModel.Row row) {
		for (int i = 0; i < rows.getChildCount(); i++) {
			if (rows.getChildAt(i).getTag() == row) {
				return rows.getChildAt(i);
			}
		}
		return null;
	}

	private void overlay(String name) throws Exception {
		Class<?> type = Class.forName("com.nimovo.tv.MainActivity$Overlay");
		Object value = null;
		for (Object constant : type.getEnumConstants()) {
			if (((Enum<?>) constant).name().equals(name)) {
				value = constant;
			}
		}
		Method m = MainActivity.class.getDeclaredMethod("setOverlay", type);
		m.setAccessible(true);
		m.invoke(activity, value);
	}

	private void idle(long ms) {
		shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms));
	}

	private Object call(String method) throws Exception {
		Method m = MainActivity.class.getDeclaredMethod(method);
		m.setAccessible(true);
		return m.invoke(activity);
	}

	private Object field(String name) throws Exception {
		Field f = MainActivity.class.getDeclaredField(name);
		f.setAccessible(true);
		return f.get(activity);
	}

	private void set(String name, Object value) throws Exception {
		Field f = MainActivity.class.getDeclaredField(name);
		f.setAccessible(true);
		f.set(activity, value);
	}
}
