// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 Apadev
package com.nimovo.tv;

import android.app.Activity;
import android.graphics.Bitmap;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * About (screen spec §2 A) and the licence text viewer (LV): the version, the open-source line
 * and source QR (builds with iPhone screen mirroring only), the trademark line, every shipped
 * component with its licence, and the two developer switches under "Advanced".
 */
final class AboutScreen {
	/** The licence text's line width (dp); the viewer's scroll adds its 16 dp scrollbar gutter. */
	private static final int LICENCE_MEASURE = 640;

	interface Host {
		void onLowLatency(boolean on);

		void onDetails(boolean on);
	}

	private final Activity activity;
	private final TvStyle style;
	private final Host host;
	private final List<Licences.Entry> entries;
	private final List<View> licenceRows = new ArrayList<>();
	final FrameLayout about;
	final FrameLayout viewer;
	private TextView viewerTitle;
	private TextView viewerText;
	private ScrollView viewerScroll;
	private TvStyle.SwitchPill lowLatencySwitch;
	private TvStyle.SwitchPill detailsSwitch;
	private int openRow;

	AboutScreen(Activity activity, TvStyle style, Host host, List<Licences.Entry> entries, boolean mirrorBundled,
			String version) {
		this.activity = activity;
		this.style = style;
		this.host = host;
		this.entries = entries;
		about = buildAbout(mirrorBundled, version);
		viewer = buildViewer();
	}

	void setSwitches(boolean lowLatency, boolean details) {
		lowLatencySwitch.setOn(lowLatency);
		detailsSwitch.setOn(details);
	}

	/** Initial focus: the first licence row. */
	void focusFirst() {
		if (!licenceRows.isEmpty()) {
			licenceRows.get(0).requestFocus();
		}
	}

	/** Back from the viewer: the row that opened it. */
	void focusOpenRow() {
		licenceRows.get(Math.min(openRow, licenceRows.size() - 1)).requestFocus();
	}

	void focusViewer() {
		viewerScroll.scrollTo(0, 0);
		viewerScroll.requestFocus();
	}

	/** Set by the activity: OK on a licence row opens the viewer. */
	Runnable onOpenLicence;

	private FrameLayout buildAbout(boolean mirrorBundled, String version) {
		FrameLayout layer = new FrameLayout(activity);
		layer.setBackground(style.backdrop(activity));

		// left column x 48..440
		LinearLayout left = new LinearLayout(activity);
		left.setOrientation(LinearLayout.VERTICAL);
		ImageView lockup = new ImageView(activity);
		lockup.setImageResource(R.drawable.lockup);
		lockup.setAdjustViewBounds(true);
		lockup.setContentDescription(activity.getString(R.string.cd_logo));
		left.addView(lockup, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, style.px(56)));
		TextView versionLine = style.text(activity, TvStyle.T_BODY_L, TvStyle.ON_NIGHT, style.bodyStrong);
		versionLine.setText(activity.getString(R.string.about_version, version));
		left.addView(versionLine, spaced(24));
		if (mirrorBundled) {
			TextView open = style.text(activity, TvStyle.T_BODY, TvStyle.ON_NIGHT_2, style.body);
			open.setText(R.string.about_open_source);
			left.addView(open, spaced(8));
			String url = activity.getString(R.string.about_source_url);
			if (!TextUtils.isEmpty(url)) {
				left.addView(sourceBlock(url), spaced(24));
			}
		}
		FrameLayout.LayoutParams leftPlace = new FrameLayout.LayoutParams(style.px(392),
				ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.START);
		leftPlace.setMargins(style.px(TvStyle.SAFE_X), style.px(TvStyle.SAFE_Y + 8), 0, 0);
		layer.addView(left, leftPlace);
		if (mirrorBundled) {
			TextView mark = style.text(activity, TvStyle.T_MIN, TvStyle.ON_NIGHT_3, style.body);
			mark.setText(R.string.about_trademark);
			FrameLayout.LayoutParams markPlace = new FrameLayout.LayoutParams(style.px(392),
					ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.START);
			markPlace.setMargins(style.px(TvStyle.SAFE_X), 0, 0, style.px(TvStyle.SAFE_Y));
			layer.addView(mark, markPlace);
		}

		// right column x 488..912: licences, then Advanced
		LinearLayout list = new LinearLayout(activity);
		list.setOrientation(LinearLayout.VERTICAL);
		TextView heading = style.text(activity, TvStyle.T_H2, TvStyle.ON_NIGHT, style.head);
		heading.setText(R.string.about_licences);
		heading.setPadding(style.px(20), 0, 0, style.px(12));
		list.addView(heading);
		for (int i = 0; i < entries.size(); i++) {
			Licences.Entry entry = entries.get(i);
			LinearLayout row = style.row(activity);
			row.setMinimumHeight(style.px(56));
			TextView name = style.rowText(activity, TvStyle.T_BODY, TvStyle.ON_NIGHT, TvStyle.INK, style.body);
			name.setText(entry.name);
			name.setSingleLine(true);
			name.setEllipsize(TextUtils.TruncateAt.END);
			row.addView(name, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
			TextView licence = style.rowText(activity, TvStyle.T_META, TvStyle.ON_NIGHT_2, TvStyle.INK_2, style.body);
			licence.setText(entry.licence);
			row.addView(licence);
			int index = i;
			row.setOnClickListener(v -> {
				openRow = index;
				showLicence(entry);
				if (onOpenLicence != null) {
					onOpenLicence.run();
				}
			});
			list.addView(row, rowPlace());
			licenceRows.add(row);
		}
		TextView advanced = style.text(activity, TvStyle.T_META, TvStyle.ON_NIGHT_3, style.bodyStrong);
		advanced.setText(R.string.advanced);
		advanced.setPadding(style.px(20), style.px(20), 0, style.px(8));
		list.addView(advanced);
		lowLatencySwitch = new TvStyle.SwitchPill(activity, style);
		detailsSwitch = new TvStyle.SwitchPill(activity, style);
		list.addView(switchRow(R.string.low_latency, lowLatencySwitch, () -> host.onLowLatency(!lowLatencySwitch.isOn())),
				rowPlace());
		list.addView(switchRow(R.string.tech_details, detailsSwitch, () -> host.onDetails(!detailsSwitch.isOn())),
				rowPlace());
		noWrap(list);
		// The space under the last row is the list's own, so the last row scrolls clear of the edge.
		list.setPadding(0, 0, 0, style.px(56));
		ScrollView scroll = new ScrollView(activity);
		scroll.setVerticalScrollBarEnabled(false);
		// The list fades out at the viewport's real bottom edge while more rows follow: it reads as
		// "this goes on". The scroll has no padding, so the fade never dims a row in the middle.
		scroll.setVerticalFadingEdgeEnabled(true);
		scroll.setFadingEdgeLength(style.px(72));
		scroll.addView(list);
		FrameLayout.LayoutParams rightPlace = new FrameLayout.LayoutParams(style.px(424),
				ViewGroup.LayoutParams.MATCH_PARENT, Gravity.TOP | Gravity.END);
		rightPlace.setMargins(0, style.px(TvStyle.SAFE_Y), style.px(TvStyle.SAFE_X), style.px(TvStyle.SAFE_Y));
		layer.addView(scroll, rightPlace);
		layer.setVisibility(View.GONE);
		return layer;
	}

	private View sourceBlock(String url) {
		LinearLayout block = new LinearLayout(activity);
		block.setOrientation(LinearLayout.HORIZONTAL);
		block.setGravity(Gravity.CENTER_VERTICAL);
		ImageView qr = new ImageView(activity);
		qr.setScaleType(ImageView.ScaleType.CENTER);
		qr.setBackground(style.round(TvStyle.SURFACE, 16));
		Bitmap image = TvStyle.qr(url, style.px(150));
		if (image != null) {
			qr.setImageBitmap(image);
		}
		qr.setContentDescription(activity.getString(R.string.about_source));
		block.addView(qr, new LinearLayout.LayoutParams(style.px(160), style.px(160)));
		LinearLayout words = new LinearLayout(activity);
		words.setOrientation(LinearLayout.VERTICAL);
		TextView label = style.text(activity, TvStyle.T_BODY, TvStyle.ON_NIGHT, style.bodyStrong);
		label.setText(R.string.about_source);
		words.addView(label);
		TextView link = style.text(activity, TvStyle.T_META, TvStyle.ON_NIGHT_2, style.body);
		link.setText(url.replaceFirst("^https?://", ""));
		words.addView(link);
		LinearLayout.LayoutParams wordsPlace = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
		wordsPlace.setMarginStart(style.px(20));
		block.addView(words, wordsPlace);
		return block;
	}

	private View switchRow(int label, TvStyle.SwitchPill pill, Runnable toggle) {
		LinearLayout row = style.row(activity);
		row.setMinimumHeight(style.px(56));
		TextView text = style.rowText(activity, TvStyle.T_BODY, TvStyle.ON_NIGHT, TvStyle.INK, style.body);
		text.setText(label);
		row.addView(text, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
		row.addView(pill, new LinearLayout.LayoutParams(style.px(52), style.px(30)));
		row.setOnClickListener(v -> toggle.run());
		TvStyle.speaksAsSwitch(row, pill);
		return row;
	}

	/** Up on the first row and Down on the last row stay; Left/Right go nowhere. */
	private static void noWrap(LinearLayout list) {
		View first = null;
		View last = null;
		for (int i = 0; i < list.getChildCount(); i++) {
			View child = list.getChildAt(i);
			if (!child.isFocusable()) {
				continue;
			}
			if (child.getId() == View.NO_ID) {
				child.setId(View.generateViewId());
			}
			child.setNextFocusLeftId(child.getId());
			child.setNextFocusRightId(child.getId());
			if (first == null) {
				first = child;
			}
			last = child;
		}
		if (first != null) {
			first.setNextFocusUpId(first.getId());
			last.setNextFocusDownId(last.getId());
		}
	}

	private LinearLayout.LayoutParams rowPlace() {
		LinearLayout.LayoutParams place = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
				ViewGroup.LayoutParams.WRAP_CONTENT);
		place.bottomMargin = style.px(6);
		return place;
	}

	private LinearLayout.LayoutParams spaced(float topDp) {
		LinearLayout.LayoutParams place = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
				ViewGroup.LayoutParams.WRAP_CONTENT);
		place.topMargin = style.px(topDp);
		return place;
	}

	// --- licence text viewer ------------------------------------------------------------

	private FrameLayout buildViewer() {
		FrameLayout layer = new FrameLayout(activity);
		layer.setBackground(style.backdrop(activity));
		viewerTitle = style.text(activity, TvStyle.T_H2, TvStyle.ON_NIGHT, style.head);
		FrameLayout.LayoutParams titlePlace = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
				ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.START);
		titlePlace.setMargins(style.px(TvStyle.SAFE_X), style.px(TvStyle.SAFE_Y), 0, 0);
		layer.addView(viewerTitle, titlePlace);
		View focusLine = new View(activity);
		focusLine.setBackgroundColor(TvStyle.YELLOW);
		FrameLayout.LayoutParams linePlace = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
				style.px(3), Gravity.TOP);
		linePlace.setMargins(style.px(TvStyle.SAFE_X), style.px(80), style.px(TvStyle.SAFE_X), 0);
		layer.addView(focusLine, linePlace);
		viewerText = style.text(activity, TvStyle.T_META, TvStyle.ON_NIGHT_2, style.body);
		viewerText.setLineSpacing(0, 1.2f);
		viewerScroll = new ScrollView(activity) {
			@Override
			public boolean executeKeyEvent(KeyEvent event) {
				int code = event.getKeyCode();
				if (event.getAction() == KeyEvent.ACTION_DOWN
						&& (code == KeyEvent.KEYCODE_DPAD_DOWN || code == KeyEvent.KEYCODE_DPAD_UP)) {
					int step = Math.round(getHeight() * 0.8f);
					smoothScrollBy(0, code == KeyEvent.KEYCODE_DPAD_DOWN ? step : -step);
					return true;
				}
				return code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT
						|| super.executeKeyEvent(event);
			}
		};
		viewerScroll.setFocusable(true);
		if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
			viewerScroll.setDefaultFocusHighlightEnabled(false);
		}
		viewerScroll.setScrollbarFadingEnabled(false);
		viewerScroll.setVerticalScrollBarEnabled(true);
		viewerScroll.setScrollBarSize(style.px(6));
		if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
			viewerScroll.setVerticalScrollbarThumbDrawable(style.round(TvStyle.ON_NIGHT_3, 3));
			viewerScroll.setVerticalScrollbarTrackDrawable(style.round(TvStyle.TRACK, 3));
		}
		viewerScroll.setVerticalFadingEdgeEnabled(true);
		viewerScroll.setFadingEdgeLength(style.px(48));
		viewerScroll.setPadding(0, style.px(12), style.px(16), style.px(12));
		viewerScroll.setClipToPadding(false);
		viewerScroll.addView(viewerText);
		// A readable measure (about 80 characters a line), with the scrollbar beside the text.
		FrameLayout.LayoutParams scrollPlace = new FrameLayout.LayoutParams(style.px(LICENCE_MEASURE + 16),
				ViewGroup.LayoutParams.MATCH_PARENT, Gravity.TOP | Gravity.START);
		scrollPlace.setMargins(style.px(TvStyle.SAFE_X), style.px(83), style.px(TvStyle.SAFE_X), style.px(TvStyle.SAFE_Y));
		layer.addView(viewerScroll, scrollPlace);
		layer.setVisibility(View.GONE);
		return layer;
	}

	private void showLicence(Licences.Entry entry) {
		viewerTitle.setText(entry.name);
		StringBuilder all = new StringBuilder();
		for (String file : entry.files) {
			if (all.length() > 0) {
				all.append("\n\n");
			}
			all.append(read(file));
		}
		viewerText.setText(reflow(all.toString()));
	}

	/**
	 * Licence files are hard-wrapped at about 80 columns; in the wide viewer those breaks make
	 * ragged lines. A break inside a paragraph (a long line followed by a plain word) becomes a
	 * space; blank lines, short lines (titles, addresses) and indented or listed lines stay.
	 */
	static String reflow(String text) {
		String[] lines = text.split("\n", -1);
		StringBuilder out = new StringBuilder(text.length());
		for (int i = 0; i < lines.length; i++) {
			String line = lines[i];
			out.append(line);
			if (i == lines.length - 1) {
				break;
			}
			String next = lines[i + 1];
			boolean joins = line.trim().length() >= 56 && !next.isEmpty()
					&& Character.isLetterOrDigit(next.charAt(0)) && !next.matches("^\\d+[.)].*");
			out.append(joins ? ' ' : '\n');
		}
		return out.toString();
	}

	private String read(String asset) {
		StringBuilder text = new StringBuilder();
		try (BufferedReader reader = new BufferedReader(new InputStreamReader(activity.getAssets().open(asset),
				StandardCharsets.UTF_8))) {
			String line;
			while ((line = reader.readLine()) != null) {
				text.append(line).append('\n');
			}
		} catch (Exception error) {
			text.append(asset);
		}
		return text.toString();
	}
}
