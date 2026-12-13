// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 Apadev
package com.nimovo.tv;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.os.Looper;
import android.os.SystemClock;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.Switch;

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

/** TalkBack sees roles and states (A2), hears screen changes and the PIN (A3); the Back hint waits 5 s. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class AccessibilityTest {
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
	public void pinIsSpokenDigitByDigit() {
		assertEquals("4 7 1 9", MainActivity.spokenDigits("4719"));
		assertEquals("", MainActivity.spokenDigits(""));
	}

	@Test
	public void switchRowIsACheckableSwitchThatFollowsItsState() throws Exception {
		set("iphoneBundled", true);
		set("iphoneEnabled", true);
		overlay("MENU");
		View row = rowView((LinearLayout) field("menuRows"), MenuModel.Row.IPHONE_SWITCH);
		AccessibilityNodeInfo info = row.createAccessibilityNodeInfo();
		assertEquals(Switch.class.getName(), info.getClassName().toString());
		assertTrue(info.isCheckable());
		assertTrue(info.isChecked());
		assertEquals(activity.getString(R.string.switch_on), info.getStateDescription().toString());
		((TvStyle.SwitchPill) field("menuSwitch")).setOn(false);
		info = row.createAccessibilityNodeInfo();
		assertFalse(info.isChecked());
		assertEquals(activity.getString(R.string.switch_off), info.getStateDescription().toString());
	}

	@Test
	public void accessRowsAreRadioButtonsWithOneChosen() throws Exception {
		set("iphoneBundled", true);
		set("iphoneEnabled", true);
		overlay("ACCESS");
		idle(TvStyle.SWAP_OUT_MS + TvStyle.SWAP_IN_MS + 50);
		LinearLayout rows = (LinearLayout) field("menuRows");
		assertEquals(2, rows.getChildCount());
		int chosen = 0;
		for (int i = 0; i < rows.getChildCount(); i++) {
			AccessibilityNodeInfo info = rows.getChildAt(i).createAccessibilityNodeInfo();
			assertEquals(RadioButton.class.getName(), info.getClassName().toString());
			assertTrue(info.isCheckable());
			chosen += info.isChecked() ? 1 : 0;
		}
		assertEquals(1, chosen);
	}

	@Test
	public void lostScreenIsAPaneAndItsBackHintComesAfterFiveSeconds() throws Exception {
		TvFlow flow = (TvFlow) field("flow");
		long now = SystemClock.uptimeMillis();
		flow.streamStarted(SourceArbiter.Source.PHONE, now);
		flow.streamEnded(SourceArbiter.Source.PHONE, true, now);
		call("render");
		View center = (View) field("center");
		assertEquals(activity.getString(R.string.lost), center.getAccessibilityPaneTitle().toString());
		View hint = (View) field("lostHint");
		assertEquals(View.INVISIBLE, hint.getVisibility());
		idle(TvFlow.BACK_HINT_AFTER_MS - 500);
		assertEquals(View.INVISIBLE, hint.getVisibility());
		idle(600);
		assertEquals(View.VISIBLE, hint.getVisibility());
		flow.goHome();
		call("render");
		assertEquals(View.INVISIBLE, hint.getVisibility());
	}

	@Test
	public void pinScreenSpeaksTitleAndDigitsAndHintsCancel() throws Exception {
		Object events = field("iphoneEvents");
		events.getClass().getMethod("onIphonePin", String.class).invoke(events, "4719");
		View tiles = (View) field("pinTiles");
		assertEquals("4 7 1 9", tiles.getContentDescription().toString());
		View pin = (View) field("pinLayer");
		assertEquals(activity.getString(R.string.iphone_pin_title) + ", 4 7 1 9",
				pin.getAccessibilityPaneTitle().toString());
		View hint = (View) field("pinHint");
		assertEquals(View.INVISIBLE, hint.getVisibility());
		idle(TvFlow.BACK_HINT_AFTER_MS + 100);
		assertEquals(View.VISIBLE, hint.getVisibility());
		assertEquals(View.INVISIBLE, ((View) field("lostHint")).getVisibility());
	}

	private static View rowView(LinearLayout rows, MenuModel.Row row) {
		for (int i = 0; i < rows.getChildCount(); i++) {
			if (rows.getChildAt(i).getTag() == row) {
				return rows.getChildAt(i);
			}
		}
		throw new AssertionError("no row " + row);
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
