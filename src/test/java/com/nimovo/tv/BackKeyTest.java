// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 Apadev
package com.nimovo.tv;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.os.Looper;
import android.os.SystemClock;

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

/** TV-DB: Back, Back ends the stream and a third Back leaves the app; the panel never loops with the stream. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class BackKeyTest {
	private ActivityController<MainActivity> controller;
	private MainActivity activity;
	private TvFlow flow;
	private SourceArbiter arbiter;

	@Before
	public void setUp() throws Exception {
		controller = Robolectric.buildActivity(MainActivity.class).create().start().visible();
		activity = controller.get();
		idle(300);
		flow = (TvFlow) field("flow");
		arbiter = (SourceArbiter) field("arbiter");
		flow.receiverStarted(true);  // Robolectric has no sockets; on a TV the receiver is listening
		long now = SystemClock.uptimeMillis();
		arbiter.claim(SourceArbiter.Source.PHONE);
		flow.streamStarted(SourceArbiter.Source.PHONE, now);
		flow.rendered(now);
		call("render");
	}

	@After
	public void tearDown() {
		controller.destroy();
	}

	@Test
	public void backTwiceEndsTheStreamAndThenLeaves() throws Exception {
		assertTrue(back());
		assertEquals("MENU", overlay());
		assertEquals(TvFlow.Screen.PLAYING, flow.screen(SystemClock.uptimeMillis()));
		assertTrue(back());
		assertEquals("NONE", overlay());
		assertEquals(TvFlow.Screen.HOME, flow.screen(SystemClock.uptimeMillis()));
		assertEquals(SourceArbiter.Source.NONE, arbiter.current());
		assertFalse("home: the system takes Back and leaves the app", back());
	}

	@Test
	public void panelOpenedWithSettingsOnlyClosesOnBack() throws Exception {
		setOverlay("MENU");
		assertTrue(back());
		assertEquals("NONE", overlay());
		assertEquals(TvFlow.Screen.PLAYING, flow.screen(SystemClock.uptimeMillis()));
		assertEquals(SourceArbiter.Source.PHONE, arbiter.current());
	}

	@Test
	public void backFromALayerInsideThePanelOnlyClosesIt() throws Exception {
		assertTrue(back());
		setOverlay("ABOUT");
		assertTrue(back());
		assertEquals("MENU", overlay());
		assertTrue(back());
		assertEquals("NONE", overlay());
		assertEquals(TvFlow.Screen.PLAYING, flow.screen(SystemClock.uptimeMillis()));
	}

	private boolean back() throws Exception {
		boolean handled = (Boolean) call("backKey");
		idle(50);
		return handled;
	}

	private String overlay() throws Exception {
		return ((Enum<?>) field("overlay")).name();
	}

	private void setOverlay(String name) throws Exception {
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
		idle(50);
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
}
