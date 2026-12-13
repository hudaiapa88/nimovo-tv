// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 Apadev
package com.nimovo.tv;

import static org.robolectric.Shadows.shadowOf;

import android.animation.ObjectAnimator;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.DisplayMetrics;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import org.junit.Assume;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

import java.io.File;
import java.io.FileOutputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * Renders every TV screen to PNG for a visual check against the screen spec (no emulator needed).
 * Test only: drives MainActivity's private state by reflection, never ships. Runs only when the
 * environment variable NIMOVO_SHOTS names the output folder:
 * {@code NIMOVO_SHOTS=<dir> gradlew testDebugUnitTest --tests com.nimovo.tv.ScreenShotsTest}
 */
@RunWith(RobolectricTestRunner.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = 34)
public class ScreenShotsTest {
	private static final String TV_1080 = "w960dp-h540dp-land-television-xhdpi";
	private static final String TV_720 = "w1280dp-h720dp-land-television-mdpi";
	private static final String TV_TVDPI = "w1440dp-h810dp-land-television-tvdpi";

	@Test
	public void en1080() throws Exception {
		renderAll("en", TV_1080, "1080");
	}

	@Test
	public void tr1080() throws Exception {
		renderAll("tr", TV_1080, "1080");
	}

	@Test
	public void en720() throws Exception {
		renderAll("en", TV_720, "720");
	}

	@Test
	public void tr720() throws Exception {
		renderAll("tr", TV_720, "720");
	}

	@Test
	public void enTvdpi() throws Exception {
		renderAll("en", TV_TVDPI, "tvdpi1080");
	}

	// --- screens ----------------------------------------------------------------------------

	private File out;
	private String suffix;

	private void renderAll(String locale, String qualifiers, String size) throws Exception {
		String dir = System.getenv("NIMOVO_SHOTS");
		Assume.assumeTrue("NIMOVO_SHOTS not set", dir != null && !dir.isEmpty());
		out = new File(dir);
		out.mkdirs();
		suffix = "_" + locale + "_" + size + ".png";
		RuntimeEnvironment.setQualifiers(locale + "-" + qualifiers);

		// H home
		shot("home_unpaired", s -> s.pairing(false));
		shot("home_first_answer", s -> {
		});
		shot("home_no_internet", s -> s.set("startedAt", SystemClock.uptimeMillis() - 20_000));
		shot("home_paired", s -> s.pairing(true));
		shot("home_greeting", s -> {
			s.pairing(false);
			s.pairing(true);
		});
		shot("home_iphone_unavailable_weak_wifi", s -> {
			s.pairing(false);
			s.set("iphoneDiscoverable", Boolean.FALSE);
			s.set("weakSignal", true);
		});
		shot("home_long_name", s -> s.pairing(false), "Living Room Television Upstairs Corner");
		// The largest system text size the layout follows (TvStyle caps it at 1.3): the code is never cut.
		RuntimeEnvironment.setFontScale(1.3f);
		try {
			shot("home_font_scale_13", s -> s.pairing(false));
		} finally {
			RuntimeEnvironment.setFontScale(1f);
		}
		shotRelease("home_release_unpaired", s -> s.pairing(false));
		shotRelease("home_release_paired", s -> s.pairing(true));
		// C, P1, P2
		shot("connecting", s -> s.flow().streamStarted(SourceArbiter.Source.PHONE, SystemClock.uptimeMillis()));
		shot("playing_web_stats", s -> {
			s.playing(SourceArbiter.Source.PHONE);
			s.set("details", true);
			s.set("receiver", new StreamReceiver(s.activity, s.activity, "x"));
			s.set("streamWidth", 1280);
			s.set("streamHeight", 720);
			s.render();
			s.stats(60, 48);
		});
		shot("playing_iphone_stats", s -> {
			s.set("iphoneSource", true);
			s.playing(SourceArbiter.Source.IPHONE);
			s.set("details", true);
			s.set("streamWidth", 1920);
			s.set("streamHeight", 886);
			s.render();
			s.stats(60, -1);
		});
		// PIN
		shot("iphone_pin", s -> {
			s.pairing(false);
			Object events = s.get("iphoneEvents");
			events.getClass().getMethod("onIphonePin", String.class).invoke(events, "4719");
		});
		shot("iphone_pin_hint", s -> {
			s.pairing(false);
			Object events = s.get("iphoneEvents");
			events.getClass().getMethod("onIphonePin", String.class).invoke(events, "4719");
			s.idle(TvFlow.BACK_HINT_AFTER_MS);  // the Back hint has come
		});
		// L1, L2
		shot("lost_web", s -> s.lost(SourceArbiter.Source.PHONE, false));
		shot("lost_web_tip", s -> s.lost(SourceArbiter.Source.PHONE, true));
		shot("lost_web_tip_hint", s -> {
			s.lost(SourceArbiter.Source.PHONE, true);
			s.idle(TvFlow.BACK_HINT_AFTER_MS);
		});
		shot("lost_iphone", s -> s.lost(SourceArbiter.Source.IPHONE, false));
		// E1, E2, E3
		shot("error_no_network", s -> s.flow().network(false, SystemClock.uptimeMillis() - 5000));
		shot("error_start_failed", s -> s.flow().receiverStarted(false));
		shot("error_no_picture", s -> {
			s.flow().streamStarted(SourceArbiter.Source.PHONE, SystemClock.uptimeMillis());
			s.flow().decoderFailed(SystemClock.uptimeMillis());
		});
		// M, M2
		shot("menu_home_focus_first", s -> {
			s.pairing(true);
			s.overlay("MENU");
		});
		shot("menu_home_focus_later", s -> {
			s.pairing(true);
			s.overlay("MENU");
			s.down(3);
		});
		shot("menu_unpaired", s -> {
			s.pairing(false);
			s.overlay("MENU");
		});
		shot("menu_playing_web", s -> {
			s.pairing(true);
			s.playing(SourceArbiter.Source.PHONE);
			s.overlay("MENU");
		});
		shot("menu_playing_iphone", s -> {
			s.pairing(true);
			s.set("iphoneSource", true);
			s.playing(SourceArbiter.Source.IPHONE);
			s.overlay("MENU");
		});
		shot("menu_connecting", s -> {
			s.pairing(true);
			((SourceArbiter) s.get("arbiter")).claim(SourceArbiter.Source.PHONE);
			s.flow().streamStarted(SourceArbiter.Source.PHONE, SystemClock.uptimeMillis());
			s.render();
			s.overlay("MENU");
		});
		shot("menu_iphone_off", s -> {
			s.pairing(true);
			s.set("iphoneEnabled", false);
			s.render();
			s.overlay("MENU");
		});
		shot("menu_access", s -> {
			s.pairing(true);
			s.overlay("MENU");
			s.overlay("ACCESS");
		});
		shot("menu_access_focus_other", s -> {
			s.pairing(true);
			s.overlay("MENU");
			s.overlay("ACCESS");
			s.down(1);
		});
		shotRelease("menu_release", s -> {
			s.pairing(true);
			s.overlay("MENU");
		});
		// D
		shot("unpair_confirm", s -> {
			s.pairing(true);
			s.overlay("MENU");
			s.overlay("DIALOG");
		});
		shot("unpair_confirm_focus_remove", s -> {
			s.pairing(true);
			s.overlay("MENU");
			s.overlay("DIALOG");
			s.move(View.FOCUS_RIGHT, 1);
		});
		shot("unpair_busy", s -> {
			s.pairing(true);
			s.overlay("MENU");
			s.overlay("DIALOG");
			s.move(View.FOCUS_RIGHT, 1);
			s.set("unpairBusy", true);
			s.refreshDialog();
		});
		shot("unpair_failed", s -> {
			s.pairing(true);
			s.overlay("MENU");
			s.overlay("DIALOG");
			s.set("unpairFailed", true);
			s.refreshDialog();
			((View) s.get("dialogRemove")).requestFocus();
		});
		// A, LV
		shot("about", s -> {
			s.overlay("MENU");
			s.overlay("ABOUT");
		});
		shot("about_focus_switch", s -> {
			s.overlay("MENU");
			s.overlay("ABOUT");
			s.down(20);
		});
		shot("licence", s -> {
			s.overlay("MENU");
			s.overlay("ABOUT");
			s.focused().performClick();
		});
		shotRelease("about_release", s -> {
			s.overlay("MENU");
			s.overlay("ABOUT");
		});
	}

	interface Setup {
		void run(Screen s) throws Exception;
	}

	private void shot(String name, Setup setup) throws Exception {
		shot(name, setup, true, "Salon");
	}

	private void shot(String name, Setup setup, String tvName) throws Exception {
		shot(name, setup, true, tvName);
	}

	private void shotRelease(String name, Setup setup) throws Exception {
		shot(name, setup, false, "Salon");
	}

	private void shot(String name, Setup setup, boolean iphone, String tvName) throws Exception {
		Settings.Global.putString(RuntimeEnvironment.getApplication().getContentResolver(), "device_name", tvName);
		ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class).create().visible();
		try {
			Screen s = new Screen(controller.get());
			s.prepare(iphone);
			setup.run(s);
			s.render();
			s.idle(1200);
			s.save(new File(out, name + suffix));
		} finally {
			controller.destroy();
		}
	}

	/** One activity driven into a state through its private fields and methods. */
	private static final class Screen {
		final MainActivity activity;

		Screen(MainActivity activity) {
			this.activity = activity;
		}

		void prepare(boolean iphone) throws Exception {
			IphoneMirror real = (IphoneMirror) get("mirror");
			IphoneMirror fake = (IphoneMirror) Proxy.newProxyInstance(IphoneMirror.class.getClassLoader(),
					new Class<?>[]{IphoneMirror.class}, (proxy, method, args) -> {
						switch (method.getName()) {
							case "available":
								return iphone;
							case "isRunning":
								return false;
							case "describe":
								return "H.264 1920x886 · 60 fps";
							case "licences":
								return iphone ? real.licences() : new ArrayList<Licences.Entry>();
							case "decoderTuning":
								return real.decoderTuning();
							case "newClock":
								return real.newClock();
							default:
								return null;
						}
					});
			set("mirror", fake);
			set("iphoneBundled", iphone);
			set("iphoneEnabled", true);
			set("shown", null);
			set("shownLayer", null);
			set("cardALayout", 0);
			set("startedAt", SystemClock.uptimeMillis());
			View layout = (View) call("buildLayout");
			activity.setContentView(layout);
			// The connecting pulse would catch the mark mid-breath: a still mark for a stable picture.
			set("markPulse", ObjectAnimator.ofFloat(new View(activity), View.ALPHA, 1f, 1f));
			leaveTouchMode();
			idle(100);
			// buildLayout rendered while detached; render again attached so the screen takes its initial focus.
			set("shown", null);
			render();
			idle(300);
		}

		/** A TV is never in touch mode; Robolectric's window starts in it. */
		void leaveTouchMode() throws Exception {
			View decor = activity.getWindow().getDecorView();
			Field attach = View.class.getDeclaredField("mAttachInfo");
			attach.setAccessible(true);
			Object info = attach.get(decor);
			if (info != null) {
				Field touch = info.getClass().getDeclaredField("mInTouchMode");
				touch.setAccessible(true);
				touch.setBoolean(info, false);
			}
		}

		TvFlow flow() throws Exception {
			return (TvFlow) get("flow");
		}

		void pairing(boolean paired) throws Exception {
			Method m = MainActivity.class.getDeclaredMethod("onPairing", boolean.class, String.class, String.class);
			m.setAccessible(true);
			m.invoke(activity, paired, paired ? "" : "123456", paired ? "" : "https://nimovo.store/tv?code=123456");
			idle(50);
		}

		void playing(SourceArbiter.Source source) throws Exception {
			long now = SystemClock.uptimeMillis();
			((SourceArbiter) get("arbiter")).claim(source);
			flow().streamStarted(source, now);
			flow().rendered(now);
			render();
		}

		void lost(SourceArbiter.Source source, boolean secondDrop) throws Exception {
			long now = SystemClock.uptimeMillis();
			if (secondDrop) {
				flow().streamStarted(source, now - 2000);
				flow().streamEnded(source, true, now - 1000);
			}
			flow().streamStarted(source, now);
			flow().streamEnded(source, true, now);
			render();
		}

		void stats(double fps, double lag) throws Exception {
			Method m = MainActivity.class.getDeclaredMethod("statsText", double.class, double.class);
			m.setAccessible(true);
			((TextView) get("stats")).setText((String) m.invoke(activity, fps, lag));
		}

		void overlay(String name) throws Exception {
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
			idle(600);
		}

		View focused() {
			return activity.getWindow().getDecorView().findFocus();
		}

		/** D-pad moves as the framework resolves them (focusSearch, the next-focus ids). */
		void move(int direction, int times) {
			for (int i = 0; i < times; i++) {
				View now = focused();
				if (now == null) {
					return;
				}
				View next = now.focusSearch(direction);
				if (next != null) {
					next.requestFocus(direction);
				}
				idle(200);
			}
		}

		void down(int times) {
			move(View.FOCUS_DOWN, times);
		}

		void render() throws Exception {
			call("render");
		}

		/** The dialog's busy or failed look at once (the shot is taken still). */
		void refreshDialog() throws Exception {
			Method m = MainActivity.class.getDeclaredMethod("refreshDialog", boolean.class);
			m.setAccessible(true);
			m.invoke(activity, false);
		}

		void idle(long ms) {
			shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms));
		}

		Object call(String method) throws Exception {
			Method m = MainActivity.class.getDeclaredMethod(method);
			m.setAccessible(true);
			return m.invoke(activity);
		}

		Object get(String field) throws Exception {
			Field f = MainActivity.class.getDeclaredField(field);
			f.setAccessible(true);
			return f.get(activity);
		}

		void set(String field, Object value) throws Exception {
			Field f = MainActivity.class.getDeclaredField(field);
			f.setAccessible(true);
			f.set(activity, value);
		}

		void save(File file) throws Exception {
			DisplayMetrics metrics = activity.getResources().getDisplayMetrics();
			int w = Math.max(metrics.widthPixels, metrics.heightPixels);
			int h = Math.min(metrics.widthPixels, metrics.heightPixels);
			View decor = activity.getWindow().getDecorView();
			decor.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
					View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY));
			decor.layout(0, 0, w, h);
			Bitmap bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
			decor.draw(new Canvas(bitmap));
			try (FileOutputStream stream = new FileOutputStream(file)) {
				bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream);
			}
			View f = focused();
			System.out.println("SHOT " + file.getName() + " " + w + "x" + h + " focus="
					+ (f == null ? "none" : f.getClass().getSimpleName() + describe(f)));
		}

		private static String describe(View view) {
			List<String> texts = new ArrayList<>();
			collect(view, texts);
			return texts.toString();
		}

		private static void collect(View view, List<String> texts) {
			if (view instanceof TextView) {
				texts.add(String.valueOf(((TextView) view).getText()));
			} else if (view instanceof ViewGroup) {
				ViewGroup group = (ViewGroup) view;
				for (int i = 0; i < group.getChildCount(); i++) {
					collect(group.getChildAt(i), texts);
				}
			}
		}
	}
}
