// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 Apadev
package com.nimovo.tv;

import android.animation.ValueAnimator;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Build;
import android.text.Editable;
import android.text.TextWatcher;
import android.util.DisplayMetrics;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.animation.OvershootInterpolator;
import android.view.animation.PathInterpolator;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.Switch;
import android.widget.TextView;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.EncodeHintType;
import com.google.zxing.WriterException;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;

import java.util.EnumMap;
import java.util.Map;
import java.util.function.BooleanSupplier;

/**
 * Nimovo style C "Aydınlık oyun parkı" for the 10-foot TV screen (screen spec §0): the tokens of
 * platform/web/src/styles/ds.css on the night surface, the type scale, and one size unit.
 *
 * <p>Every size is a dp on a 960 x 540 canvas, turned into pixels by {@link #px} with
 * {@code u = screen height / 540} instead of the display density, so the layout is the same on a
 * tvdpi (1.33), 1.5 and 2.0 box. Text uses the same unit and the user's font scale, capped at 1.3.
 */
final class TvStyle {
	// ds.css :root tokens
	static final int NIGHT = 0xFF0F1B44;
	static final int NIGHT_2 = 0xFF1B2A63;
	static final int PANEL = 0xFF0F1B44;  // opaque: the 50 % scrim dims the rest, nothing shows through the rows
	static final int ON_NIGHT = 0xFFFFFFFF;
	static final int ON_NIGHT_2 = 0xFFC9D3E8;
	static final int ON_NIGHT_3 = 0xFF9FB2CE;
	static final int SURFACE = 0xFFFFFFFF;
	static final int SKY = 0xFFEAF5FD;
	static final int INK = 0xFF0F1B44;
	static final int INK_2 = 0xFF3B4A6B;
	static final int INK_3 = 0xFF5B6A88;
	static final int LINE = 0xFFDCE3EE;
	static final int CARD_EDGE = 0xFFC9D3E8;
	static final int ORANGE_BTN = 0xFFE85A00;
	static final int ORANGE_PRESS = 0xFFB34400;
	/** Pressed fills (OK held) for the yellow row and the night pill. */
	static final int YELLOW_PRESS = 0xFFE5B800;
	static final int ON_NIGHT_PRESS = 0x40FFFFFF;
	static final int YELLOW = 0xFFFBCB01;
	static final int BLUE_INK = 0xFF1462D6;
	static final int BLUE_TINT = 0xFFE2ECFD;
	static final int RED = 0xFFC62E22;
	static final int RED_INK = 0xFFA3261B;
	static final int RED_TINT = 0xFFFDECEA;
	static final int ON_NIGHT_FILL = 0x24FFFFFF;
	/** Text and icons on the orange and red buttons and the orange badge. */
	static final int ON_ACCENT = 0xFFFFFFFF;
	/** Behind the settings panel (black 50 %) and the unpair dialog (black 60 %). */
	static final int SCRIM_PANEL = 0x80000000;
	static final int SCRIM_DIALOG = 0x99000000;
	/** The technical details overlay's backing on the picture. */
	static final int STATS_BG = 0xAA000000;
	/** The licence viewer's scrollbar track. */
	static final int TRACK = 0x26FFFFFF;
	/** Around a picture whose shape is not the screen's: the bars vanish. */
	static final int LETTERBOX = 0xFF000000;

	// motion: ease-out for what responds, exit faster than enter, never from scale 0
	/** Ease-out: entering, focus and press feedback move on the first frame. */
	static final PathInterpolator EASE_OUT = new PathInterpolator(0.23f, 1f, 0.32f, 1f);
	/** Ease-in-out for a constant loop (the connecting pulse). */
	static final PathInterpolator EASE_IN_OUT = new PathInterpolator(0.45f, 0f, 0.55f, 1f);
	/** The settings panel's drawer curve. */
	static final PathInterpolator DRAWER = new PathInterpolator(0.32f, 0.72f, 0f, 1f);
	/** A gentle overshoot for the one rare delight ("added to your family"). */
	static final OvershootInterpolator OVERSHOOT = new OvershootInterpolator(1.6f);
	static final long ENTER_MS = 200;
	static final long EXIT_MS = 150;
	static final long FOCUS_IN_MS = 120;
	static final long FOCUS_OUT_MS = 100;
	static final long PRESS_MS = 100;
	static final long RELEASE_MS = 160;
	static final long SWITCH_MS = 180;
	static final long PULSE_MS = 700;
	static final long PANEL_IN_MS = 240;
	static final long PANEL_OUT_MS = 180;
	static final long SWAP_OUT_MS = 90;
	static final long SWAP_IN_MS = 150;
	static final long BADGE_MS = 420;
	static final long TITLE_RISE_MS = 300;
	static final long TITLE_RISE_DELAY_MS = 80;
	static final long TILE_MS = 220;
	static final long TILE_STAGGER_MS = 40;
	static final long MORPH_OUT_MS = 120;
	static final long MORPH_IN_MS = 160;
	static final float FOCUS_SCALE = 1.03f;
	static final float PRESS_SCALE = 0.97f;
	static final float PULSE_SCALE = 1.06f;

	/**
	 * False when the owner turned animations off (developer options or the accessibility "remove
	 * animations"): then nothing moves or scales, only short fades or cuts remain.
	 */
	static boolean motionOn() {
		return Build.VERSION.SDK_INT < Build.VERSION_CODES.O || ValueAnimator.areAnimatorsEnabled();
	}

	/** The pressed shade of a pill or row fill (OK held down). */
	static int pressedFill(int fill) {
		switch (fill) {
			case ORANGE_BTN:
				return ORANGE_PRESS;
			case RED:
				return RED_INK;
			case SURFACE:
				return LINE;
			case YELLOW:
				return YELLOW_PRESS;
			case ON_NIGHT_FILL:
				return ON_NIGHT_PRESS;
			default:
				return fill;
		}
	}

	/**
	 * OK feedback: while OK is held the view shrinks to 0.97 (100 ms); on release it returns to
	 * {@code restScale} (its focused scale) in 160 ms. The key still goes on to the view, which
	 * shows its pressed fill and clicks.
	 */
	static void pressMotion(View view, float restScale) {
		view.setOnKeyListener((v, keyCode, event) -> {
			if (!confirmKey(keyCode) || event.getRepeatCount() > 0 || !motionOn()) {
				return false;
			}
			boolean down = event.getAction() == KeyEvent.ACTION_DOWN;
			float to = down ? PRESS_SCALE : v.isFocused() ? restScale : 1f;
			v.animate().scaleX(to).scaleY(to).setStartDelay(0).setDuration(down ? PRESS_MS : RELEASE_MS)
					.setInterpolator(EASE_OUT).start();
			return false;
		});
	}

	/** The keys a focused view clicks on (KeyEvent.isConfirmKey is public only from API 29). */
	private static boolean confirmKey(int keyCode) {
		return keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER
				|| keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER || keyCode == KeyEvent.KEYCODE_SPACE;
	}

	// type scale (dp on the 960 x 540 canvas)
	static final float T_PIN = 96;
	static final float T_CODE = 48;
	static final float T_H1 = 32;
	static final float T_H2 = 26;
	static final float T_BODY_L = 20;
	static final float T_BODY = 18;
	static final float T_META = 16;
	static final float T_MIN = 14;

	// the canvas every size is drawn on
	static final float CANVAS_W = 960;
	static final float CANVAS_H = 540;

	// safe area (5 % overscan)
	static final float SAFE_X = 48;
	static final float SAFE_Y = 27;

	private static final String TAG = "NimovoTv";

	final float unit;
	private final float textUnit;
	final Typeface head;
	final Typeface body;
	final Typeface bodyStrong;

	TvStyle(Context context) {
		DisplayMetrics metrics = context.getResources().getDisplayMetrics();
		int w = Math.max(metrics.widthPixels, metrics.heightPixels);
		int h = Math.min(metrics.widthPixels, metrics.heightPixels);
		unit = Math.min(h / CANVAS_H, w / CANVAS_W);
		float fontScale = context.getResources().getConfiguration().fontScale;
		textUnit = unit * Math.min(Math.max(fontScale, 1f), 1.3f);
		head = font(context, "fonts/baloo2_extrabold.ttf", Typeface.DEFAULT_BOLD);
		body = font(context, "fonts/nunito_bold.ttf", Typeface.DEFAULT);
		bodyStrong = font(context, "fonts/nunito_extrabold.ttf", Typeface.DEFAULT_BOLD);
	}

	private static Typeface font(Context context, String asset, Typeface fallback) {
		try {
			return Typeface.createFromAsset(context.getAssets(), asset);
		} catch (RuntimeException error) {
			Log.w(TAG, "font " + asset + " missing", error);
			return fallback;
		}
	}

	int px(float dp) {
		return Math.round(dp * unit);
	}

	TextView text(Context context, float size, int color, Typeface face) {
		TextView view = new TextView(context);
		view.setTextSize(TypedValue.COMPLEX_UNIT_PX, size * textUnit);
		view.setTextColor(color);
		view.setTypeface(face);
		view.setIncludeFontPadding(false);
		view.setLineSpacing(0, 1.08f);
		if (face == head && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
			// Baloo 2's own line metrics are about 1.7 x the size: a wrapped title read as two items.
			view.setLineHeight(Math.round(size * textUnit * 1.12f));
		}
		return view;
	}

	void size(TextView view, float size) {
		view.setTextSize(TypedValue.COMPLEX_UNIT_PX, size * textUnit);
	}

	/**
	 * A one-line text at {@code maxDp} that shrinks to stay inside its view's width (a large system
	 * font must never cut the pairing code), never below {@code minDp}. The view's width must be
	 * set by its parent (MATCH_PARENT), not by its text.
	 */
	void fitOneLine(TextView view, float maxDp, float minDp) {
		view.addOnLayoutChangeListener((v, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> {
			if (right - left != oldRight - oldLeft) {
				v.post(() -> shrinkToFit(view, maxDp, minDp));  // not inside the layout pass
			}
		});
		view.addTextChangedListener(new TextWatcher() {
			@Override
			public void beforeTextChanged(CharSequence text, int start, int count, int after) {
			}

			@Override
			public void onTextChanged(CharSequence text, int start, int before, int count) {
			}

			@Override
			public void afterTextChanged(Editable text) {
				shrinkToFit(view, maxDp, minDp);
			}
		});
	}

	private void shrinkToFit(TextView view, float maxDp, float minDp) {
		int room = view.getWidth() - view.getTotalPaddingLeft() - view.getTotalPaddingRight();
		if (room <= 0) {
			return;
		}
		float max = maxDp * textUnit;
		Paint paint = new Paint(view.getPaint());
		paint.setTextSize(max);
		float wide = paint.measureText(view.getText(), 0, view.length());
		// The width scales with the size (letter spacing is in ems too).
		float size = wide <= room ? max : Math.max(minDp * textUnit, (float) Math.floor(max * room / wide));
		if (Math.abs(view.getTextSize() - size) >= 0.5f) {
			view.setTextSize(TypedValue.COMPLEX_UNIT_PX, size);
		}
	}

	/** Tabular digits (Baloo 2 has them): the code and the PIN do not jump. */
	static void tabular(TextView view) {
		view.setFontFeatureSettings("tnum");
	}

	GradientDrawable round(int color, float radiusDp) {
		GradientDrawable shape = new GradientDrawable();
		shape.setColor(color);
		shape.setCornerRadius(px(radiusDp));
		return shape;
	}

	/** A card with style C's pressed-key bottom edge (a 6 dp darker band). */
	Drawable card(int color, float radiusDp, int edge) {
		LayerDrawable layers = new LayerDrawable(new Drawable[]{round(edge, radiusDp), round(color, radiusDp)});
		layers.setLayerInset(1, 0, 0, 0, px(6));
		return layers;
	}

	/** The night ground with a soft --night-2 glow from the top centre. */
	Drawable backdrop(Context context) {
		GradientDrawable ground = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
				new int[]{NIGHT_2, NIGHT, NIGHT});
		ground.setGradientType(GradientDrawable.RADIAL_GRADIENT);
		ground.setGradientCenter(0.5f, 0.0f);
		ground.setGradientRadius(context.getResources().getDisplayMetrics().widthPixels * 0.7f);
		return ground;
	}

	/**
	 * A pill button: {@code fill} with {@code textColor}. Focused: ds.css ".tv .btn:focus-visible"
	 * (a 4 dp night gap and a 4 dp yellow ring, scale 1.03). The ring is drawn inside the view's
	 * bounds, so the view is {@link #RING} dp larger on every side than the visible pill.
	 */
	LinearLayout pill(Context context, int fill, int ringOutline, int textColor, int iconRes, String label,
			float heightDp, View.OnClickListener action) {
		LinearLayout button = new LinearLayout(context);
		button.setOrientation(LinearLayout.HORIZONTAL);
		button.setGravity(Gravity.CENTER);
		int ring = px(RING);
		button.setPadding(ring + px(24), ring, ring + px(24), ring);
		button.setMinimumHeight(px(heightDp) + 2 * ring);
		button.setBackground(pillBackground(fill, ringOutline));
		button.setFocusable(true);
		button.setClickable(true);
		if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
			button.setDefaultFocusHighlightEnabled(false);
		}
		if (iconRes != 0) {
			ImageView icon = new ImageView(context);
			icon.setImageResource(iconRes);
			icon.setImageTintList(ColorStateList.valueOf(textColor));
			LinearLayout.LayoutParams place = new LinearLayout.LayoutParams(px(24), px(24));
			place.setMarginEnd(px(10));
			button.addView(icon, place);
		}
		TextView text = text(context, T_BODY, textColor, head);
		text.setText(label);
		text.setSingleLine(true);
		text.setTag("label");
		button.addView(text, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT,
				LinearLayout.LayoutParams.WRAP_CONTENT));
		button.setOnClickListener(action);
		button.setOnFocusChangeListener((v, focused) -> {
			float to = focused ? FOCUS_SCALE : 1f;
			v.animate().cancel();
			if (motionOn()) {
				v.animate().scaleX(to).scaleY(to).setStartDelay(0).setDuration(focused ? FOCUS_IN_MS : FOCUS_OUT_MS)
						.setInterpolator(EASE_OUT).start();
			} else {
				v.setScaleX(to);
				v.setScaleY(to);
			}
		});
		pressMotion(button, FOCUS_SCALE);
		return button;
	}

	static final float RING = 8;

	/** Focus and press change the pill at once (no state fades): exactly one ring at any time. */
	private Drawable pillBackground(int fill, int outline) {
		int pressed = pressedFill(fill);
		StateListDrawable look = new StateListDrawable();
		look.addState(new int[]{android.R.attr.state_focused, android.R.attr.state_pressed}, pillFocused(pressed, outline));
		look.addState(new int[]{android.R.attr.state_focused}, pillFocused(fill, outline));
		look.addState(new int[]{android.R.attr.state_pressed}, pillPlain(pressed, outline));
		look.addState(new int[]{}, pillPlain(fill, outline));
		return look;
	}

	private GradientDrawable pillFace(int fill, int outline) {
		GradientDrawable face = round(fill, 999);
		if (outline != 0) {
			face.setStroke(px(2), outline);
		}
		return face;
	}

	private Drawable pillPlain(int fill, int outline) {
		int ring = px(RING);
		LayerDrawable plain = new LayerDrawable(new Drawable[]{new ColorDrawable(Color.TRANSPARENT), pillFace(fill, outline)});
		plain.setLayerInset(1, ring, ring, ring, ring);
		return plain;
	}

	private Drawable pillFocused(int fill, int outline) {
		int ring = px(RING);
		LayerDrawable focused = new LayerDrawable(new Drawable[]{round(YELLOW, 999), round(NIGHT, 999), pillFace(fill, outline)});
		focused.setLayerInset(1, px(4), px(4), px(4), px(4));
		focused.setLayerInset(2, ring, ring, ring, ring);
		return focused;
	}

	/**
	 * A list row: transparent with white text; focused, a yellow fill with ink text (11:1). Fill and
	 * text change together on the focus frame (a fill fade would leave ink on night for a moment).
	 */
	LinearLayout row(Context context) {
		LinearLayout row = new LinearLayout(context);
		row.setOrientation(LinearLayout.HORIZONTAL);
		row.setGravity(Gravity.CENTER_VERTICAL);
		row.setPadding(px(20), px(8), px(20), px(8));
		row.setFocusable(true);
		row.setClickable(true);
		if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
			row.setDefaultFocusHighlightEnabled(false);
		}
		StateListDrawable look = new StateListDrawable();
		look.addState(new int[]{android.R.attr.state_focused, android.R.attr.state_pressed}, round(pressedFill(YELLOW), 22));
		look.addState(new int[]{android.R.attr.state_focused}, round(YELLOW, 22));
		look.addState(new int[]{}, new ColorDrawable(Color.TRANSPARENT));
		row.setBackground(look);
		pressMotion(row, 1f);
		return row;
	}

	/** Row text that follows the row's focus: {@code normal} on night, {@code focused} on yellow. */
	TextView rowText(Context context, float size, int normal, int focused, Typeface face) {
		TextView view = text(context, size, normal, face);
		view.setTextColor(new ColorStateList(new int[][]{{android.R.attr.state_focused}, {}}, new int[]{focused, normal}));
		view.setDuplicateParentStateEnabled(true);
		return view;
	}

	/**
	 * A QR with the standard 4-module quiet zone and a whole number of pixels per module, no
	 * larger than {@code maxPx}; null when it cannot be made.
	 */
	static Bitmap qr(String text, int maxPx) {
		try {
			BitMatrix bits = qrBits(text);
			int modules = bits.getWidth();
			int scale = Math.max(1, maxPx / modules);
			int size = modules * scale;
			int[] pixels = new int[size * size];
			for (int y = 0; y < size; y++) {
				for (int x = 0; x < size; x++) {
					pixels[y * size + x] = bits.get(x / scale, y / scale) ? Color.BLACK : Color.WHITE;
				}
			}
			return Bitmap.createBitmap(pixels, size, size, Bitmap.Config.ARGB_8888);
		} catch (Exception error) {
			Log.w(TAG, "QR failed", error);
			return null;
		}
	}

	/** The QR's modules with the 4-module quiet zone, one bit per module. */
	static BitMatrix qrBits(String text) throws WriterException {
		Map<EncodeHintType, Object> hints = new EnumMap<>(EncodeHintType.class);
		hints.put(EncodeHintType.MARGIN, 4);
		return new QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0, hints);
	}

	/** A2: the focusable row reads to TalkBack as a switch, on or off as {@code pill} is. */
	static void speaksAsSwitch(View row, SwitchPill pill) {
		Context context = row.getContext();
		checkable(row, Switch.class.getName(), pill::isOn, context.getString(R.string.switch_on),
				context.getString(R.string.switch_off));
	}

	/** A2: the focusable row reads to TalkBack as a radio button, chosen or not. */
	static void speaksAsRadio(View row, boolean chosen) {
		checkable(row, RadioButton.class.getName(), () -> chosen, null, null);
	}

	/**
	 * The row is checkable with the {@code role}'s class name and the state {@code checked} gives
	 * when TalkBack asks; on API 30+ {@code onText}/{@code offText} are spoken as the state (null:
	 * the role's own words). The drawn mark inside the row stays silent.
	 */
	private static void checkable(View row, String role, BooleanSupplier checked, CharSequence onText,
			CharSequence offText) {
		row.setAccessibilityDelegate(new View.AccessibilityDelegate() {
			@Override
			public void onInitializeAccessibilityNodeInfo(View host, AccessibilityNodeInfo info) {
				super.onInitializeAccessibilityNodeInfo(host, info);
				boolean on = checked.getAsBoolean();
				info.setClassName(role);
				info.setCheckable(true);
				info.setChecked(on);
				if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && onText != null) {
					info.setStateDescription(on ? onText : offText);
				}
			}
		});
	}

	/**
	 * The quiet "what Back does" hint at a waiting screen's bottom centre: a drawn Back key chip
	 * and {@code text} ({@code t-meta}, {@code --on-night-3}). It starts invisible (its room is kept).
	 */
	LinearLayout backHint(Context context, int text) {
		LinearLayout hint = new LinearLayout(context);
		hint.setOrientation(LinearLayout.HORIZONTAL);
		hint.setGravity(Gravity.CENTER_VERTICAL);
		hint.addView(new BackKey(context, this), new LinearLayout.LayoutParams(px(30), px(22)));
		TextView words = text(context, T_META, ON_NIGHT_3, body);
		words.setText(text);
		LinearLayout.LayoutParams place = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT,
				LinearLayout.LayoutParams.WRAP_CONTENT);
		place.setMarginStart(px(8));
		hint.addView(words, place);
		hint.setVisibility(View.INVISIBLE);
		return hint;
	}

	/** The remote's Back key as a small rounded key with a left-pointing triangle, drawn, not a glyph. */
	static final class BackKey extends View {
		private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
		private final RectF box = new RectF();
		private final Path arrow = new Path();
		private final float stroke;
		private final float radius;

		BackKey(Context context, TvStyle style) {
			super(context);
			stroke = style.px(1.5f);
			radius = style.px(6);
			paint.setColor(ON_NIGHT_3);
			setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);  // the words say it
		}

		@Override
		protected void onDraw(Canvas canvas) {
			float w = getWidth();
			float h = getHeight();
			box.set(stroke / 2, stroke / 2, w - stroke / 2, h - stroke / 2);
			paint.setStyle(Paint.Style.STROKE);
			paint.setStrokeWidth(stroke);
			canvas.drawRoundRect(box, radius, radius, paint);
			float half = h * 0.22f;
			arrow.reset();
			arrow.moveTo(w / 2 - half * 0.8f, h / 2);
			arrow.lineTo(w / 2 + half * 0.8f, h / 2 - half);
			arrow.lineTo(w / 2 + half * 0.8f, h / 2 + half);
			arrow.close();
			paint.setStyle(Paint.Style.FILL);
			canvas.drawPath(arrow, paint);
		}
	}

	/**
	 * The on/off switch at a row's right end (52 x 30 dp pill): on = orange with a white knob, on a
	 * focused (yellow) row ink with a white knob (orange on yellow is only 2.3:1).
	 */
	static final class SwitchPill extends View {
		private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
		private final RectF box = new RectF();
		private final float stroke;
		private boolean on;
		/** 0 = off (knob left, outline only), 1 = on (knob right, filled). */
		private float progress;
		private ValueAnimator slide;

		SwitchPill(Context context, TvStyle style) {
			super(context);
			stroke = style.px(2.5f);
			setDuplicateParentStateEnabled(true);
			setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);  // its row speaks for it (A2)
		}

		/** The knob slides (180 ms) while the switch is on screen; otherwise it is set at once. */
		void setOn(boolean value) {
			on = value;
			if (slide != null) {
				slide.cancel();
				slide = null;
			}
			float to = on ? 1f : 0f;
			if (progress == to || !isShown() || !motionOn()) {
				progress = to;
				invalidate();
				return;
			}
			slide = ValueAnimator.ofFloat(progress, to);
			slide.setDuration(SWITCH_MS);
			slide.setInterpolator(EASE_OUT);
			slide.addUpdateListener(a -> {
				progress = (float) a.getAnimatedValue();
				invalidate();
			});
			slide.start();
		}

		boolean isOn() {
			return on;
		}

		@Override
		protected void drawableStateChanged() {
			super.drawableStateChanged();
			invalidate();
		}

		private boolean focusedRow() {
			for (int state : getDrawableState()) {
				if (state == android.R.attr.state_focused) {
					return true;
				}
			}
			return false;
		}

		@Override
		protected void onDraw(Canvas canvas) {
			float w = getWidth();
			float h = getHeight();
			float r = h / 2f;
			boolean focused = focusedRow();
			int line = focused ? INK : ON_NIGHT;
			box.set(stroke / 2, stroke / 2, w - stroke / 2, h - stroke / 2);
			// The outline, the fill fading in over it, and the knob sliding right as it turns white.
			paint.setStyle(Paint.Style.STROKE);
			paint.setStrokeWidth(stroke);
			paint.setColor(line);
			canvas.drawRoundRect(box, r, r, paint);
			paint.setStyle(Paint.Style.FILL);
			paint.setColor(focused ? INK : ORANGE_BTN);
			paint.setAlpha(Math.round(255 * progress));
			canvas.drawRoundRect(box, r, r, paint);
			paint.setColor(progress >= 0.5f ? ON_ACCENT : line);
			canvas.drawCircle(r + (w - 2 * r) * progress, r, r - stroke * (2.2f - 0.6f * progress), paint);
		}
	}

	/** A radio mark for a choice row: a ring, filled when chosen. */
	static final class RadioMark extends View {
		private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
		private final float stroke;
		private final boolean chosen;

		RadioMark(Context context, TvStyle style, boolean chosen) {
			super(context);
			this.stroke = style.px(2.5f);
			this.chosen = chosen;
			setDuplicateParentStateEnabled(true);
			setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);  // its row speaks for it (A2)
		}

		@Override
		protected void drawableStateChanged() {
			super.drawableStateChanged();
			invalidate();
		}

		@Override
		protected void onDraw(Canvas canvas) {
			boolean focused = false;
			for (int state : getDrawableState()) {
				focused |= state == android.R.attr.state_focused;
			}
			float r = Math.min(getWidth(), getHeight()) / 2f;
			paint.setColor(focused ? INK : ON_NIGHT);
			paint.setStyle(Paint.Style.STROKE);
			paint.setStrokeWidth(stroke);
			canvas.drawCircle(getWidth() / 2f, getHeight() / 2f, r - stroke, paint);
			if (chosen) {
				paint.setStyle(Paint.Style.FILL);
				canvas.drawCircle(getWidth() / 2f, getHeight() / 2f, r * 0.45f, paint);
			}
		}
	}
}
