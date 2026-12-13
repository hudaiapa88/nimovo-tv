// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 Apadev
package com.nimovo.tv;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Looper;
import android.view.View;
import android.widget.TextView;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

/**
 * "Remove from the family" succeeded: home shows the unpaired card at once, not at the next poll;
 * the last pairing answer is kept, so a paired TV starts on its paired card.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class UnpairTest {
	@Test
	public void removedTurnsHomeUnpairedAtOnce() throws Exception {
		ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class).create().visible();
		try {
			MainActivity activity = controller.get();
			Method pairing = MainActivity.class.getDeclaredMethod("onPairing", boolean.class, String.class, String.class);
			pairing.setAccessible(true);
			pairing.invoke(activity, true, "", "");
			shadowOf(Looper.getMainLooper()).idle();
			assertTrue((Boolean) field(activity, "paired"));
			assertEquals(View.VISIBLE, ((View) field(activity, "pairedChip")).getVisibility());

			Method unpaired = MainActivity.class.getDeclaredMethod("onUnpaired", boolean.class);
			unpaired.setAccessible(true);
			unpaired.invoke(activity, true);
			shadowOf(Looper.getMainLooper()).idle();

			assertFalse((Boolean) field(activity, "paired"));
			assertEquals(View.GONE, ((View) field(activity, "pairedBox")).getVisibility());
			assertEquals("the code's place waits for the fresh code", View.VISIBLE,
					((View) field(activity, "codeRow")).getVisibility());
			assertEquals(activity.getString(R.string.home_pair_title),
					((TextView) field(activity, "cardATitle")).getText().toString());
			assertFalse("the next start shows the pairing placeholder", prefs().getBoolean("paired", true));
		} finally {
			controller.destroy();
		}
	}

	@Test
	public void pairedTvStartsOnItsPairedCardBeforeTheFirstAnswer() throws Exception {
		prefs().edit().putBoolean("paired", true).commit();
		ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class).create().visible();
		try {
			MainActivity activity = controller.get();
			shadowOf(Looper.getMainLooper()).idle();
			assertFalse("no answer from nimovo.store yet", (Boolean) field(activity, "pairKnown"));
			assertEquals(View.VISIBLE, ((View) field(activity, "pairedBox")).getVisibility());
			assertEquals(View.GONE, ((View) field(activity, "codeRow")).getVisibility());
			assertEquals(activity.getString(R.string.home_play_title),
					((TextView) field(activity, "cardATitle")).getText().toString());
		} finally {
			controller.destroy();
		}
	}

	@Test
	public void unpairedTvWaitsForItsCodeUnderThePairTitle() throws Exception {
		ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class).create().visible();
		try {
			MainActivity activity = controller.get();
			shadowOf(Looper.getMainLooper()).idle();
			assertEquals("the placeholder sits in the code's place", View.VISIBLE,
					((View) field(activity, "codeRow")).getVisibility());
			assertEquals(activity.getString(R.string.home_pair_title),
					((TextView) field(activity, "cardATitle")).getText().toString());
		} finally {
			controller.destroy();
		}
	}

	private static SharedPreferences prefs() {
		return RuntimeEnvironment.getApplication().getSharedPreferences("nimovo_tv", Context.MODE_PRIVATE);
	}

	private static Object field(MainActivity activity, String name) throws Exception {
		Field f = MainActivity.class.getDeclaredField(name);
		f.setAccessible(true);
		return f.get(activity);
	}
}
