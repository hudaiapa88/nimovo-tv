// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 Apadev
package com.nimovo.tv;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.os.Looper;
import android.os.SystemClock;
import android.util.DisplayMetrics;
import android.view.View;
import android.widget.LinearLayout;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.time.Duration;

/** The settings panel's largest row set fits inside the safe area at the largest text size (no scrolling panel). */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class MenuFitTest {
	@Test
	public void phoneGameMenuFitsInTurkish() throws Exception {
		assertLastRowInsideSafeArea("tr");
	}

	@Test
	public void phoneGameMenuFitsInEnglish() throws Exception {
		assertLastRowInsideSafeArea("en");
	}

	private void assertLastRowInsideSafeArea(String locale) throws Exception {
		RuntimeEnvironment.setQualifiers(locale + "-w960dp-h540dp-land-television-xhdpi");
		RuntimeEnvironment.setFontScale(1.3f);
		ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class).create().start().visible();
		try {
			MainActivity activity = controller.get();
			idle(300);
			set(activity, "iphoneBundled", true);
			set(activity, "iphoneEnabled", true);
			Method pairing = MainActivity.class.getDeclaredMethod("onPairing", boolean.class, String.class, String.class);
			pairing.setAccessible(true);
			pairing.invoke(activity, true, "", "");
			idle(50);
			long now = SystemClock.uptimeMillis();
			((SourceArbiter) get(activity, "arbiter")).claim(SourceArbiter.Source.PHONE);
			TvFlow flow = (TvFlow) get(activity, "flow");
			flow.streamStarted(SourceArbiter.Source.PHONE, now);
			flow.rendered(now);
			Method render = MainActivity.class.getDeclaredMethod("render");
			render.setAccessible(true);
			render.invoke(activity);
			Class<?> type = Class.forName("com.nimovo.tv.MainActivity$Overlay");
			Method overlay = MainActivity.class.getDeclaredMethod("setOverlay", type);
			overlay.setAccessible(true);
			overlay.invoke(activity, type.getField("MENU").get(null));
			idle(600);

			DisplayMetrics metrics = activity.getResources().getDisplayMetrics();
			int w = Math.max(metrics.widthPixels, metrics.heightPixels);
			int h = Math.min(metrics.widthPixels, metrics.heightPixels);
			View decor = activity.getWindow().getDecorView();
			decor.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
					View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY));
			decor.layout(0, 0, w, h);

			LinearLayout rows = (LinearLayout) get(activity, "menuRows");
			assertEquals("disconnect, pause, iPhone switch, iPhone access, about", 5, rows.getChildCount());
			View panel = (View) get(activity, "menuPanel");
			View last = rows.getChildAt(rows.getChildCount() - 1);
			int[] panelAt = new int[2];
			int[] lastAt = new int[2];
			panel.getLocationInWindow(panelAt);
			last.getLocationInWindow(lastAt);
			int lastBottom = lastAt[1] - panelAt[1] + last.getHeight();
			int limit = panel.getHeight() - ((TvStyle) get(activity, "style")).px(TvStyle.SAFE_Y);
			assertTrue(locale + ": last row ends at " + lastBottom + " px, safe area ends at " + limit,
					lastBottom <= limit);
		} finally {
			controller.destroy();
		}
	}

	private static void idle(long ms) {
		shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms));
	}

	private static Object get(MainActivity activity, String name) throws Exception {
		Field f = MainActivity.class.getDeclaredField(name);
		f.setAccessible(true);
		return f.get(activity);
	}

	private static void set(MainActivity activity, String name, Object value) throws Exception {
		Field f = MainActivity.class.getDeclaredField(name);
		f.setAccessible(true);
		f.set(activity, value);
	}
}
