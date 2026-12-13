// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 Apadev
package com.nimovo.tv;

import android.animation.ObjectAnimator;
import android.animation.PropertyValuesHolder;
import android.animation.ValueAnimator;
import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.InsetDrawable;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.MediaFormat;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.os.SystemClock;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.Log;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewPropertyAnimator;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import java.net.Inet4Address;
import java.nio.ByteBuffer;
import java.util.List;
import java.util.Locale;

/**
 * "Nimovo TV": waits on the home network for a phone running a Nimovo game, a browser game
 * (nimovo.store, ADR-058) or an iPhone mirroring its screen (ADR-062), and shows the picture
 * full screen (docs/design/tv_connection.md §9, ADR-034, ADR-043). The sender runs the game;
 * this app only decodes and shows. The newest source takes the screen (SourceArbiter).
 *
 * <p>Screens follow the 10-foot screen spec (style C, night surface): home (the TV's one name,
 * a visible Settings button, "open a game" with the QR and code while unpaired, the iPhone
 * steps beside it), connecting, the picture with no chrome, the iPhone PIN, connection lost,
 * three errors, and the settings panel with its unpair dialog and About. TvFlow decides which
 * screen shows and what each key does; this class builds the views and wires the sources.
 *
 * <p>The screen stays on while anything but home shows, and on home while a code waits to be
 * typed (CODE_AWAKE_MS after the last key), so the TV's screensaver takes over when nobody plays.
 */
public class MainActivity extends Activity implements StreamReceiver.Listener, VideoDecoder.Listener {
	private static final String TAG = "NimovoTv";
	private static final String PREFS = "nimovo_tv";
	private static final String PREF_LOW_LATENCY = "low_latency";
	private static final String PREF_DETAILS = "details";
	private static final String PREF_IPHONE = "iphone_mirroring";
	private static final String PREF_IPHONE_ACCESS = "iphone_access";
	private static final String PREF_OWN_MDNS = "iphone_own_mdns";
	/** The last pairing answer: a paired TV shows its paired card at once on the next start. */
	private static final String PREF_PAIRED = "paired";
	/** Hidden discovery mode for boxes whose NsdManager misbehaves (INTEGRATION.md §2.9). */
	private static final String EXTRA_OWN_MDNS = "own_mdns";
	private static final long TICK_MS = 500;
	private static final long NETWORK_EVERY_MS = 2000;
	private static final long DOTS_EVERY_MS = 420;
	/** The three dots' width with their margins (buildCenter): the line keeps as much room on its left. */
	private static final float DOTS_WIDTH = 14 + 10 + 6 + 10 + 6 + 10;
	/** A code on screen keeps the TV awake this long after it appeared or the last key press. */
	private static final long CODE_AWAKE_MS = 15 * 60_000;
	/** "Added to your family" stays this long before the paired card. */
	private static final long PAIRED_NOTE_MS = 6000;
	/** No answer from nimovo.store this long: the card says the code comes with the internet. */
	private static final long NO_INTERNET_AFTER_MS = 10_000;
	/** An iPhone decoder that showed nothing this long after a recovery is started again. */
	private static final long IPHONE_RECOVER_CHECK_MS = 3000;
	private static final long IPHONE_RECOVER_GAP_MS = 1000;
	private static final int WEAK_RSSI = -72;
	private static final long SYNC_LOG_MS = 5000;

	// Home (dp on the 960 x 540 canvas, TvStyle). The QR box gives 13 px per module at 1080 for a
	// version 3 code (29 modules + the 4-module quiet zone on each side = 37; QrTest).
	static final int QR_SIZE = 248;
	private static final float HEADER_TOP = TvStyle.SAFE_Y + 2;
	private static final float SETTINGS_HEIGHT = 56;
	/** The Settings pill's focus ring ends here, plus about 2 dp for the 1.03 focus scale. */
	private static final float HEADER_BOTTOM = HEADER_TOP + SETTINGS_HEIGHT + 2 * TvStyle.RING + 2;
	private static final float WEAK_CHIP_HEIGHT = 32;
	/** The cards stay this far below the focused ring and above the weak Wi-Fi chip. */
	private static final float CARDS_GAP_TOP = 12;
	private static final float CARDS_GAP_BOTTOM = 8;
	private static final float CARDS_BAND_TOP = HEADER_BOTTOM + CARDS_GAP_TOP;
	private static final float CARDS_BAND_BOTTOM = TvStyle.CANVAS_H - TvStyle.SAFE_Y - WEAK_CHIP_HEIGHT - CARDS_GAP_BOTTOM;
	/** With the code: the title, the QR and the card's padding at font scale 1.3. */
	private static final int CARDS_HEIGHT = 354;
	/** Paired or without internet: a short text block, so a lower card (less empty white). */
	private static final int CARDS_HEIGHT_TEXT = 300;
	private static final int CARD_PAD = 28;
	private static final int CARD_A_WIDTH = 560;
	private static final int CARD_A_ALONE = 640;
	/** Card B (iPhone) is secondary: narrower than card A. */
	private static final int CARD_B_WIDTH = 280;

	private enum Overlay { NONE, MENU, ACCESS, DIALOG, ABOUT, LICENCE }

	private final Handler ui = new Handler(Looper.getMainLooper());
	private final TvFlow flow = new TvFlow();
	private TvStyle style;
	private StreamReceiver receiver;
	private TvLink link;
	private VideoDecoder decoder;
	private AudioPlayer audio;
	private IphoneMirror mirror;
	private SourceArbiter arbiter;
	private ConnectivityManager connectivity;
	private ConnectivityManager.NetworkCallback networkCallback;
	private WifiManager.MulticastLock multicastLock;
	private AudioManager audioManager;
	private AudioFocusRequest focusRequest;
	private boolean hasAudioFocus;
	private String tvName = "";
	private boolean isStarted;
	private long startedAt;

	// settings
	private boolean lowLatency;
	private boolean details;
	private boolean iphoneBundled;
	private boolean iphoneEnabled;
	private int iphoneAccess;
	private boolean ownMdns;
	/** null until the receiver answered; then whether iPhones can see the TV. */
	private Boolean iphoneDiscoverable;

	// pairing (TvLink)
	private boolean paired;
	private boolean pairKnown;
	/** The cards' current height (dp): CARDS_HEIGHT or CARDS_HEIGHT_TEXT. */
	private int cardsHeight;
	private String pairCodeText = "";
	private String qrShown = "";
	private long greetingUntil;
	private boolean codeShown;
	private long codeAwakeUntil;
	private boolean screenKeptOn;
	private boolean unpairBusy;
	private boolean unpairFailed;

	// network
	private boolean onNetwork = true;
	private boolean weakSignal;
	private long networkCheckedAt;

	// stream
	private boolean surfaceReady;
	private int streamWidth;
	private int streamHeight;
	private String streamMime = MediaFormat.MIMETYPE_VIDEO_AVC;
	private volatile boolean showing;
	/** The decoder and the audio are fed by the iPhone. */
	private volatile boolean iphoneSource;
	/** The iPhone's audio format, kept until the session owns the screen (it can come first). */
	private volatile boolean iphoneAudioEld;
	private volatile byte[] iphoneAudioConfig;
	/** The config the iPhone's sound runs with (main thread); null when it does not run. */
	private byte[] iphoneAudioStarted;
	private volatile long lastRenderedAt;
	private volatile boolean recoverPending;
	/** "No picture" shows: the source stays connected for Try again, its frames and sound are ignored. */
	private volatile boolean pictureHeld;
	private long lastRecoverAt;
	private final ThreadLocal<Boolean> displayPriority = new ThreadLocal<>();

	// views
	private FrameLayout root;
	private SurfaceView video;
	private FrameLayout home;
	private LinearLayout settingsButton;
	private TextView nameText;
	private LinearLayout cards;
	private LinearLayout cardA;
	private TextView cardATitle;
	private LinearLayout codeRow;
	private ImageView qrImage;
	/** The QR's ground: white under a code, a quiet sky tile while the code is on its way. */
	private Drawable qrPaper;
	private Drawable qrPending;
	private TextView pairUrl;
	private TextView codeText;
	private TextView pairHint;
	private LinearLayout pairedBox;
	private TextView playLine;
	private View pairedChip;
	private TextView noInternet;
	private LinearLayout greeting;
	private View greetBadge;
	private TextView greetTitle;
	/** The greeting is showing, or fading out before the card's content comes back. */
	private boolean greetShown;
	private boolean greetLeaving;
	private LinearLayout cardB;
	private ImageView cardBIcon;
	private TextView cardBSteps;
	private View weakChip;
	private FrameLayout center;
	private ImageView centerIcon;
	private ImageView centerMark;
	/** Connecting: the mark breathes 1 to 1.06 and back, 700 ms each way. */
	private ObjectAnimator markPulse;
	private TextView centerTitle;
	private TextView centerLine;
	private LinearLayout dots;
	/** The centre screen's buttons (TvFlow.buttons): primary orange, secondary on night; tag = its action. */
	private LinearLayout centerPrimary;
	private LinearLayout centerSecondary;
	private TextView tip;
	/** "Back: home" under the lost screen and "Back: cancel" under the PIN, BACK_HINT_AFTER_MS in. */
	private View lostHint;
	private FrameLayout pinLayer;
	/** The four tiles as one: TalkBack reads the PIN once, digit by digit ("4 7 1 9"). */
	private LinearLayout pinTiles;
	private final TextView[] pinDigits = new TextView[4];
	private View pinHint;
	private TextView stats;
	private View menuScrim;
	private FrameLayout menuPanel;
	private LinearLayout menuContent;
	private TextView menuHeading;
	/** The iPhone switch of the rows on screen (null when the panel has none). */
	private TvStyle.SwitchPill menuSwitch;
	private LinearLayout menuRows;
	private View dialogScrim;
	private LinearLayout dialog;
	private LinearLayout dialogCancel;
	private LinearLayout dialogRemove;
	private TextView dialogAlert;
	private ProgressBar dialogSpinner;
	private AboutScreen aboutScreen;

	private Overlay overlay = Overlay.NONE;
	/** The panel opened with Back on a stream: Back again ends the stream (Back x3 leaves the app). */
	private boolean menuFromBack;
	/** Card A's width as laid out: 0 none yet, 1 beside card B, 2 alone and centred. */
	private int cardALayout;
	private TvFlow.Screen shown;
	/** When {@link #shown} last changed (uptime ms): the Back hint waits from here. */
	private long shownAt;
	private View shownLayer;
	private int dotsStep;
	/** When onKeyDown last took Back: the back callback then skips the same press. */
	private long backKeyAt;

	// Rendering stats (decoder thread writes, UI thread reads).
	private final Object statsLock = new Object();
	private int renderedSinceTick;
	private double lagMsAverage = -1;
	private long syncLoggedAt;
	private long lastTick;

	@Override
	protected void onCreate(Bundle savedInstanceState) {
		super.onCreate(savedInstanceState);
		if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
			// The TV's game mode (HDMI ALLM): least picture processing, least lag.
			getWindow().setPreferMinimalPostProcessing(true);
		}
		SharedPreferences prefs = prefs();
		lowLatency = prefs.getBoolean(PREF_LOW_LATENCY, true);
		details = prefs.getBoolean(PREF_DETAILS, false);
		iphoneEnabled = prefs.getBoolean(PREF_IPHONE, true);
		iphoneAccess = prefs.getInt(PREF_IPHONE_ACCESS, IphoneMirror.ACCESS_PIN);
		ownMdns = prefs.getBoolean(PREF_OWN_MDNS, false);
		paired = prefs.getBoolean(PREF_PAIRED, false);
		readOwnMdns(getIntent());
		tvName = deviceName();
		connectivity = getSystemService(ConnectivityManager.class);
		audioManager = getSystemService(AudioManager.class);
		style = new TvStyle(this);
		decoder = new VideoDecoder(this);
		audio = new AudioPlayer();
		mirror = IphoneMirrors.create(this, iphoneEvents);
		iphoneBundled = mirror.available();
		decoder.setTuning(mirror.decoderTuning());
		arbiter = new SourceArbiter(this::releaseSource);
		setContentView(buildLayout());
		if (Build.VERSION.SDK_INT >= 33) {
			// Android 16 with targetSdk 36 sends Back only here (predictive back), not to onKeyDown.
			getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
					android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, () -> {
						if (SystemClock.uptimeMillis() - backKeyAt < 1500) {
							backKeyAt = 0;  // this press already reached onKeyDown
							return;
						}
						if (!backKey()) {
							leaveApp();
						}
					});
		}
	}

	@Override
	protected void onNewIntent(Intent intent) {
		super.onNewIntent(intent);
		if (readOwnMdns(intent) && isStarted) {
			startIphone();
		}
	}

	/** {@code adb shell am start -n com.nimovo.tv/.MainActivity --ez own_mdns true}: stored, no UI. */
	private boolean readOwnMdns(Intent intent) {
		if (intent == null || !intent.hasExtra(EXTRA_OWN_MDNS)) {
			return false;
		}
		ownMdns = intent.getBooleanExtra(EXTRA_OWN_MDNS, false);
		prefs().edit().putBoolean(PREF_OWN_MDNS, ownMdns).apply();
		Log.i(TAG, "iPhone discovery: " + (ownMdns ? "own responder" : "system"));
		return true;
	}

	private SharedPreferences prefs() {
		return getSharedPreferences(PREFS, MODE_PRIVATE);
	}

	// --- layout ----------------------------------------------------------------------

	private View buildLayout() {
		root = new FrameLayout(this);
		root.setBackgroundColor(TvStyle.LETTERBOX);
		video = new SurfaceView(this);
		video.getHolder().addCallback(new SurfaceHolder.Callback() {
			@Override
			public void surfaceCreated(SurfaceHolder holder) {
				surfaceReady = true;
				startDecoder();
			}

			@Override
			public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
			}

			@Override
			public void surfaceDestroyed(SurfaceHolder holder) {
				surfaceReady = false;
				decoder.stop();
			}
		});
		root.addView(video, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
				ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER));
		root.addView(buildHome(), full());
		root.addView(buildCenter(), full());
		root.addView(buildPin(), full());

		stats = style.text(this, TvStyle.T_META, TvStyle.ON_NIGHT, style.body);
		stats.setBackground(style.round(TvStyle.STATS_BG, 16));
		stats.setPadding(style.px(16), style.px(10), style.px(16), style.px(10));
		stats.setVisibility(View.GONE);
		FrameLayout.LayoutParams statsPlace = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
				ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.START);
		statsPlace.setMargins(style.px(TvStyle.SAFE_X), style.px(TvStyle.SAFE_Y), 0, 0);
		root.addView(stats, statsPlace);

		aboutScreen = new AboutScreen(this, style, new AboutScreen.Host() {
			@Override
			public void onLowLatency(boolean on) {
				lowLatency = on;
				prefs().edit().putBoolean(PREF_LOW_LATENCY, on).apply();
				startDecoder();
				aboutScreen.setSwitches(lowLatency, details);
			}

			@Override
			public void onDetails(boolean on) {
				details = on;
				prefs().edit().putBoolean(PREF_DETAILS, on).apply();
				aboutScreen.setSwitches(lowLatency, details);
				refreshStatsVisibility();
			}
		}, Licences.all(mirror.licences()), iphoneBundled, versionName());
		aboutScreen.onOpenLicence = () -> setOverlay(Overlay.LICENCE);
		aboutScreen.setSwitches(lowLatency, details);
		root.addView(aboutScreen.about, full());
		root.addView(aboutScreen.viewer, full());
		buildMenu();
		buildDialog();
		render();
		return root;
	}

	private static FrameLayout.LayoutParams full() {
		return new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
	}

	/** Home: the header (logo, the TV's one name, Settings), card A (open a game) and card B (iPhone). */
	private View buildHome() {
		home = new FrameLayout(this);
		home.setBackground(style.backdrop(this));
		home.setClipChildren(false);  // with the header's: a focused pill (scale 1.03) is never cut
		int ring = style.px(TvStyle.RING);

		LinearLayout header = new LinearLayout(this);
		header.setOrientation(LinearLayout.HORIZONTAL);
		header.setGravity(Gravity.CENTER_VERTICAL);
		header.setClipChildren(false);  // Settings scales by 1.03 on focus, past the header's edge
		ImageView lockup = new ImageView(this);
		lockup.setImageResource(R.drawable.lockup);
		lockup.setAdjustViewBounds(true);
		lockup.setContentDescription(getString(R.string.cd_logo));
		header.addView(lockup, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, style.px(44)));
		header.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1));
		ImageView tvIcon = new ImageView(this);
		tvIcon.setImageResource(R.drawable.ic_tv);
		tvIcon.setImageTintList(ColorStateList.valueOf(TvStyle.ON_NIGHT_2));
		header.addView(tvIcon, new LinearLayout.LayoutParams(style.px(24), style.px(24)));
		nameText = style.text(this, TvStyle.T_BODY_L, TvStyle.ON_NIGHT_2, style.bodyStrong);
		nameText.setSingleLine(true);
		nameText.setEllipsize(TextUtils.TruncateAt.END);
		nameText.setMaxWidth(style.px(360));
		nameText.setText(getString(R.string.tv_display_name, tvName));
		LinearLayout.LayoutParams namePlace = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
				ViewGroup.LayoutParams.WRAP_CONTENT);
		namePlace.setMarginStart(style.px(10));
		namePlace.setMarginEnd(style.px(24) - ring);
		header.addView(nameText, namePlace);
		settingsButton = style.pill(this, TvStyle.ON_NIGHT_FILL, 0, TvStyle.ON_NIGHT, R.drawable.ic_gear,
				getString(R.string.settings), SETTINGS_HEIGHT, v -> setOverlay(Overlay.MENU));
		header.addView(settingsButton);
		FrameLayout.LayoutParams headerPlace = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
				ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP);
		// The Settings pill's yellow ring is its outer edge, and focus scales it by 1.03 (about 3 dp on a
		// side): the whole ring stays inside the 5 % safe area.
		headerPlace.setMargins(style.px(TvStyle.SAFE_X), style.px(HEADER_TOP), style.px(TvStyle.SAFE_X + 3), 0);
		home.addView(header, headerPlace);

		cards = new LinearLayout(this);
		cards.setOrientation(LinearLayout.HORIZONTAL);
		cards.addView(buildCardA());
		cards.addView(buildCardB());
		home.addView(cards, cardsPlace(CARDS_HEIGHT));
		cardsHeight = CARDS_HEIGHT;

		// A status, not a control: night fill and on-night text, yellow only in the icon (yellow fill means focus).
		LinearLayout chip = new LinearLayout(this);
		chip.setOrientation(LinearLayout.HORIZONTAL);
		chip.setGravity(Gravity.CENTER_VERTICAL);
		chip.setBackground(style.round(TvStyle.NIGHT_2, 999));
		chip.setPadding(style.px(14), style.px(4), style.px(16), style.px(4));
		ImageView warn = new ImageView(this);
		warn.setImageResource(R.drawable.ic_warning);
		warn.setImageTintList(ColorStateList.valueOf(TvStyle.YELLOW));
		chip.addView(warn, new LinearLayout.LayoutParams(style.px(20), style.px(20)));
		TextView weak = style.text(this, TvStyle.T_META, TvStyle.ON_NIGHT, style.bodyStrong);
		weak.setText(R.string.net_weak);
		weak.setPadding(style.px(8), 0, 0, 0);
		chip.addView(weak);
		chip.setVisibility(View.GONE);
		chip.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
		weakChip = chip;
		FrameLayout.LayoutParams chipPlace = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
				style.px(WEAK_CHIP_HEIGHT), Gravity.BOTTOM | Gravity.START);
		chipPlace.setMargins(style.px(TvStyle.SAFE_X), 0, 0, style.px(TvStyle.SAFE_Y));
		home.addView(chip, chipPlace);
		return home;
	}

	/** The cards centred in the band between the header's focus ring and the weak Wi-Fi chip. */
	private FrameLayout.LayoutParams cardsPlace(int heightDp) {
		float top = Math.max(CARDS_BAND_TOP, (CARDS_BAND_TOP + CARDS_BAND_BOTTOM - heightDp) / 2);
		FrameLayout.LayoutParams place = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
				style.px(heightDp), Gravity.TOP);
		place.setMargins(style.px(TvStyle.SAFE_X), style.px(top), style.px(TvStyle.SAFE_X), 0);
		return place;
	}

	private View buildCardA() {
		cardA = new LinearLayout(this);
		cardA.setOrientation(LinearLayout.VERTICAL);
		cardA.setBackground(style.card(TvStyle.SURFACE, 28, TvStyle.CARD_EDGE));
		cardA.setPadding(style.px(CARD_PAD), style.px(24), style.px(CARD_PAD), style.px(28));
		cardATitle = style.text(this, TvStyle.T_H2, TvStyle.INK, style.head);
		cardA.addView(cardATitle);

		codeRow = new LinearLayout(this);
		codeRow.setOrientation(LinearLayout.HORIZONTAL);
		codeRow.setGravity(Gravity.CENTER_VERTICAL);
		qrImage = new ImageView(this);
		qrImage.setScaleType(ImageView.ScaleType.CENTER);
		qrImage.setContentDescription(getString(R.string.cd_pair_qr));
		qrPaper = style.round(TvStyle.SURFACE, 0);
		// The tile covers where the symbol will be, inside the code's 4-module quiet zone.
		int quiet = style.px(QR_SIZE * 4f / 37f);
		qrPending = new InsetDrawable(style.round(TvStyle.SKY, 16), quiet);
		codeRow.addView(qrImage, new LinearLayout.LayoutParams(style.px(QR_SIZE), style.px(QR_SIZE)));
		LinearLayout words = new LinearLayout(this);
		words.setOrientation(LinearLayout.VERTICAL);
		pairUrl = style.text(this, TvStyle.T_BODY_L, TvStyle.INK_2, style.bodyStrong);
		pairUrl.setText(R.string.pair_url);
		words.addView(pairUrl);
		codeText = style.text(this, TvStyle.T_CODE, TvStyle.INK, style.head);
		TvStyle.tabular(codeText);
		codeText.setLetterSpacing(0.06f);
		codeText.setSingleLine(true);
		style.fitOneLine(codeText, TvStyle.T_CODE, TvStyle.T_BODY_L);  // up to font scale 1.3, never cut
		LinearLayout.LayoutParams codePlace = topSpaced(6);
		codePlace.width = ViewGroup.LayoutParams.MATCH_PARENT;
		words.addView(codeText, codePlace);
		pairHint = style.text(this, TvStyle.T_META, TvStyle.INK_3, style.body);
		pairHint.setText(R.string.pair_hint);
		words.addView(pairHint, topSpaced(6));
		LinearLayout.LayoutParams wordsPlace = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
		wordsPlace.setMarginStart(style.px(20));
		codeRow.addView(words, wordsPlace);
		LinearLayout.LayoutParams codeRowPlace = topSpaced(16);
		codeRowPlace.width = ViewGroup.LayoutParams.MATCH_PARENT;  // the words column takes the rest of the card
		cardA.addView(codeRow, codeRowPlace);

		pairedBox = new LinearLayout(this);
		pairedBox.setOrientation(LinearLayout.VERTICAL);
		playLine = style.text(this, TvStyle.T_BODY_L, TvStyle.INK_2, style.bodyStrong);
		playLine.setText(R.string.home_play_line);
		pairedBox.addView(playLine);
		LinearLayout chip = new LinearLayout(this);
		chip.setOrientation(LinearLayout.HORIZONTAL);
		chip.setGravity(Gravity.CENTER_VERTICAL);
		chip.setBackground(style.round(TvStyle.BLUE_TINT, 999));
		chip.setPadding(style.px(14), style.px(8), style.px(18), style.px(8));
		ImageView check = new ImageView(this);
		check.setImageResource(R.drawable.ic_check);
		check.setImageTintList(ColorStateList.valueOf(TvStyle.BLUE_INK));
		chip.addView(check, new LinearLayout.LayoutParams(style.px(22), style.px(22)));
		TextView chipText = style.text(this, TvStyle.T_META, TvStyle.BLUE_INK, style.bodyStrong);
		chipText.setText(R.string.paired_title);
		chipText.setPadding(style.px(8), 0, 0, 0);
		chip.addView(chipText);
		pairedChip = chip;
		LinearLayout.LayoutParams chipPlace = topSpaced(20);
		pairedBox.addView(chip, chipPlace);
		noInternet = style.text(this, TvStyle.T_META, TvStyle.INK_3, style.body);
		noInternet.setText(R.string.home_no_internet);
		noInternet.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
		pairedBox.addView(noInternet, topSpaced(16));
		LinearLayout.LayoutParams pairedPlace = topSpaced(16);
		pairedPlace.width = ViewGroup.LayoutParams.MATCH_PARENT;
		cardA.addView(pairedBox, pairedPlace);

		greeting = new LinearLayout(this);
		greeting.setOrientation(LinearLayout.VERTICAL);
		greeting.setGravity(Gravity.CENTER);
		FrameLayout badge = new FrameLayout(this);
		badge.setBackground(style.round(TvStyle.ORANGE_BTN, 36));
		ImageView badgeCheck = new ImageView(this);
		badgeCheck.setImageResource(R.drawable.ic_check);
		badgeCheck.setImageTintList(ColorStateList.valueOf(TvStyle.ON_ACCENT));
		badge.addView(badgeCheck, new FrameLayout.LayoutParams(style.px(40), style.px(40), Gravity.CENTER));
		greeting.addView(badge, new LinearLayout.LayoutParams(style.px(72), style.px(72)));
		greetBadge = badge;
		greetTitle = style.text(this, TvStyle.T_H2, TvStyle.INK, style.head);
		greetTitle.setText(R.string.paired_now);
		greetTitle.setGravity(Gravity.CENTER);
		greeting.addView(greetTitle, topSpaced(20));
		cardA.addView(greeting, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
				ViewGroup.LayoutParams.MATCH_PARENT));
		return cardA;
	}

	private View buildCardB() {
		cardB = new LinearLayout(this);
		cardB.setOrientation(LinearLayout.VERTICAL);
		cardB.setBackground(style.card(TvStyle.SKY, 28, TvStyle.CARD_EDGE));
		cardB.setPadding(style.px(CARD_PAD), style.px(24), style.px(CARD_PAD), style.px(28));
		cardBIcon = new ImageView(this);
		cardBIcon.setImageResource(R.drawable.ic_phone);
		cardBIcon.setImageTintList(ColorStateList.valueOf(TvStyle.BLUE_INK));
		cardB.addView(cardBIcon, new LinearLayout.LayoutParams(style.px(48), style.px(48)));
		TextView title = style.text(this, TvStyle.T_H2, TvStyle.INK, style.head);
		title.setText(R.string.iphone_title);
		cardB.addView(title, topSpaced(16));
		cardBSteps = style.text(this, TvStyle.T_BODY_L, TvStyle.INK_2, style.bodyStrong);
		cardB.addView(cardBSteps, topSpaced(12));
		LinearLayout.LayoutParams place = new LinearLayout.LayoutParams(style.px(CARD_B_WIDTH), ViewGroup.LayoutParams.MATCH_PARENT);
		place.setMarginStart(style.px(24));
		cardB.setLayoutParams(place);
		return cardB;
	}

	/** Connecting, connection lost and the three errors: one centred column, one button at most. */
	private View buildCenter() {
		center = new FrameLayout(this);
		center.setBackground(style.backdrop(this));
		center.setClipChildren(false);
		LinearLayout column = new LinearLayout(this);
		column.setOrientation(LinearLayout.VERTICAL);
		column.setGravity(Gravity.CENTER_HORIZONTAL);
		column.setClipChildren(false);  // the focused button scales by 1.03
		centerMark = new ImageView(this);
		centerMark.setImageResource(R.drawable.mark);
		centerMark.setAdjustViewBounds(true);
		centerMark.setContentDescription(getString(R.string.cd_logo));
		column.addView(centerMark, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, style.px(112)));
		markPulse = ObjectAnimator.ofPropertyValuesHolder(centerMark,
				PropertyValuesHolder.ofFloat(View.SCALE_X, 1f, TvStyle.PULSE_SCALE),
				PropertyValuesHolder.ofFloat(View.SCALE_Y, 1f, TvStyle.PULSE_SCALE));
		markPulse.setDuration(TvStyle.PULSE_MS);
		markPulse.setInterpolator(TvStyle.EASE_IN_OUT);
		markPulse.setRepeatMode(ValueAnimator.REVERSE);
		markPulse.setRepeatCount(ValueAnimator.INFINITE);
		centerIcon = new ImageView(this);
		centerIcon.setImageTintList(ColorStateList.valueOf(TvStyle.ON_NIGHT_3));
		column.addView(centerIcon, new LinearLayout.LayoutParams(style.px(72), style.px(72)));
		centerTitle = style.text(this, TvStyle.T_H1, TvStyle.ON_NIGHT, style.head);
		centerTitle.setGravity(Gravity.CENTER);
		column.addView(centerTitle, topSpaced(24));
		LinearLayout lineRow = new LinearLayout(this);
		lineRow.setOrientation(LinearLayout.HORIZONTAL);
		lineRow.setGravity(Gravity.CENTER_VERTICAL);
		centerLine = style.text(this, TvStyle.T_BODY_L, TvStyle.ON_NIGHT_2, style.bodyStrong);
		centerLine.setGravity(Gravity.CENTER);
		centerLine.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
		lineRow.addView(centerLine);
		dots = new LinearLayout(this);
		dots.setGravity(Gravity.CENTER_VERTICAL);
		for (int i = 0; i < 3; i++) {
			View dot = new View(this);
			dot.setBackground(style.round(TvStyle.YELLOW, 5));
			LinearLayout.LayoutParams place = new LinearLayout.LayoutParams(style.px(10), style.px(10));
			place.setMarginStart(style.px(i == 0 ? 14 : 6));
			dots.addView(dot, place);
		}
		lineRow.addView(dots);
		column.addView(lineRow, topSpaced(16));
		LinearLayout buttons = new LinearLayout(this);
		buttons.setOrientation(LinearLayout.HORIZONTAL);
		buttons.setGravity(Gravity.CENTER);
		buttons.setClipChildren(false);
		centerPrimary = style.pill(this, TvStyle.ORANGE_BTN, 0, TvStyle.ON_ACCENT, 0, "", 64,
				v -> act((TvFlow.Action) v.getTag()));
		buttons.addView(centerPrimary);
		centerSecondary = style.pill(this, TvStyle.ON_NIGHT_FILL, 0, TvStyle.ON_NIGHT, 0, "", 64,
				v -> act((TvFlow.Action) v.getTag()));
		LinearLayout.LayoutParams secondPlace = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
				ViewGroup.LayoutParams.WRAP_CONTENT);
		secondPlace.setMarginStart(style.px(24) - 2 * style.px(TvStyle.RING));
		buttons.addView(centerSecondary, secondPlace);
		// Left/Right between the two, nothing else (Up/Down stay).
		centerPrimary.setId(View.generateViewId());
		centerSecondary.setId(View.generateViewId());
		for (View button : new View[]{centerPrimary, centerSecondary}) {
			button.setNextFocusUpId(button.getId());
			button.setNextFocusDownId(button.getId());
		}
		centerPrimary.setNextFocusLeftId(centerPrimary.getId());
		centerSecondary.setNextFocusRightId(centerSecondary.getId());
		column.addView(buttons, topSpaced(32 - TvStyle.RING));
		center.addView(column, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
				ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
		// Bottom centre: the cable tip, and under it the Back hint (its room kept, so the tip never jumps).
		LinearLayout foot = new LinearLayout(this);
		foot.setOrientation(LinearLayout.VERTICAL);
		foot.setGravity(Gravity.CENTER_HORIZONTAL);
		tip = style.text(this, TvStyle.T_META, TvStyle.ON_NIGHT_3, style.body);
		tip.setText(R.string.lost_tip);
		foot.addView(tip, topSpaced(0));
		lostHint = style.backHint(this, R.string.back_hint_home);
		foot.addView(lostHint, topSpaced(8));
		center.addView(foot, footPlace());
		center.setVisibility(View.GONE);
		return center;
	}

	/** The iPhone PIN: the title and four digits on white tiles, nothing else. */
	private View buildPin() {
		pinLayer = new FrameLayout(this);
		pinLayer.setBackground(style.backdrop(this));
		LinearLayout column = new LinearLayout(this);
		column.setOrientation(LinearLayout.VERTICAL);
		column.setGravity(Gravity.CENTER_HORIZONTAL);
		TextView title = style.text(this, TvStyle.T_H1, TvStyle.ON_NIGHT, style.head);
		title.setText(R.string.iphone_pin_title);
		title.setGravity(Gravity.CENTER);
		column.addView(title);
		LinearLayout tiles = new LinearLayout(this);
		tiles.setOrientation(LinearLayout.HORIZONTAL);
		tiles.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
		pinTiles = tiles;
		for (int i = 0; i < 4; i++) {
			TextView digit = style.text(this, TvStyle.T_PIN, TvStyle.INK, style.head);
			digit.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
			TvStyle.tabular(digit);
			digit.setGravity(Gravity.CENTER);
			digit.setBackground(style.card(TvStyle.SURFACE, 22, TvStyle.CARD_EDGE));
			digit.setPadding(0, 0, 0, style.px(6));  // centred on the white face, not on the 6 dp edge below it
			LinearLayout.LayoutParams place = new LinearLayout.LayoutParams(style.px(120), style.px(150));
			place.setMarginStart(i == 0 ? 0 : style.px(24));
			tiles.addView(digit, place);
			pinDigits[i] = digit;
		}
		column.addView(tiles, topSpaced(28));
		pinLayer.addView(column, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
				ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
		pinHint = style.backHint(this, R.string.back_hint_cancel);
		pinLayer.addView(pinHint, footPlace());
		pinLayer.setVisibility(View.GONE);
		return pinLayer;
	}

	/** Bottom centre, just inside the safe area. */
	private FrameLayout.LayoutParams footPlace() {
		FrameLayout.LayoutParams place = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
				ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
		place.setMargins(0, 0, 0, style.px(TvStyle.SAFE_Y + 8));
		return place;
	}

	private LinearLayout.LayoutParams topSpaced(float dp) {
		LinearLayout.LayoutParams place = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
				ViewGroup.LayoutParams.WRAP_CONTENT);
		place.topMargin = style.px(dp);
		return place;
	}

	// --- settings panel ------------------------------------------------------------------

	private void buildMenu() {
		menuScrim = new View(this);
		menuScrim.setBackgroundColor(TvStyle.SCRIM_PANEL);
		menuScrim.setVisibility(View.GONE);
		root.addView(menuScrim, full());
		menuPanel = new FrameLayout(this);
		menuPanel.setBackgroundColor(TvStyle.PANEL);
		LinearLayout content = new LinearLayout(this);
		content.setOrientation(LinearLayout.VERTICAL);
		content.setPadding(style.px(32), style.px(TvStyle.SAFE_Y + 24), style.px(TvStyle.SAFE_X), style.px(TvStyle.SAFE_Y));
		menuContent = content;
		menuHeading = style.text(this, TvStyle.T_H2, TvStyle.ON_NIGHT, style.head);
		menuHeading.setPadding(style.px(20), 0, 0, 0);
		content.addView(menuHeading);
		menuRows = new LinearLayout(this);
		menuRows.setOrientation(LinearLayout.VERTICAL);
		LinearLayout.LayoutParams rowsPlace = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
				ViewGroup.LayoutParams.WRAP_CONTENT);
		rowsPlace.topMargin = style.px(24);
		content.addView(menuRows, rowsPlace);
		menuPanel.addView(content, full());
		menuPanel.setVisibility(View.GONE);
		root.addView(menuPanel, new FrameLayout.LayoutParams(style.px(400), ViewGroup.LayoutParams.MATCH_PARENT, Gravity.END));
	}

	/**
	 * The panel's main rows (each only when it applies), focus on {@code focus} when it is there,
	 * else MenuModel's initial row (during a session: its way out).
	 */
	private void fillMenu(MenuModel.Row focus) {
		menuHeading.setText(R.string.settings);
		menuRows.removeAllViews();
		menuSwitch = null;
		List<MenuModel.Row> rows = menuModelRows();
		MenuModel.Row target = focus != null && rows.contains(focus) ? focus : MenuModel.initialFocus(rows);
		View focusView = null;
		for (MenuModel.Row row : rows) {
			View view = menuRow(row);
			menuRows.addView(view, menuRowPlace());
			if (row == target) {
				focusView = view;
			}
		}
		noWrap(menuRows);
		if (focusView != null) {
			focusView.requestFocus();
		}
	}

	private List<MenuModel.Row> menuModelRows() {
		long now = SystemClock.uptimeMillis();
		return MenuModel.rows(flow.session(now), flow.playingPhone(now), iphoneBundled, iphoneEnabled, paired);
	}

	/**
	 * The rows that stay keep their views (the focused row is not re-filled); rows that are no
	 * longer offered go, new ones come in at their place.
	 */
	private void syncMenuRows() {
		List<MenuModel.Row> rows = menuModelRows();
		for (int i = menuRows.getChildCount() - 1; i >= 0; i--) {
			if (!rows.contains(menuRows.getChildAt(i).getTag())) {
				menuRows.removeViewAt(i);
			}
		}
		for (int i = 0; i < rows.size(); i++) {
			View at = menuRows.getChildAt(i);  // null past the end
			if (at == null || at.getTag() != rows.get(i)) {
				menuRows.addView(menuRow(rows.get(i)), i, menuRowPlace());
			}
		}
		noWrap(menuRows);
	}

	private View menuRow(MenuModel.Row row) {
		LinearLayout view = style.row(this);
		view.setMinimumHeight(style.px(64));
		view.setTag(row);
		LinearLayout words = new LinearLayout(this);
		words.setOrientation(LinearLayout.VERTICAL);
		words.setDuplicateParentStateEnabled(true);  // the row's focus reaches the label and value
		TextView label = style.rowText(this, TvStyle.T_BODY, TvStyle.ON_NIGHT, TvStyle.INK, style.bodyStrong);
		words.addView(label);
		view.addView(words, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
		switch (row) {
			case PAUSE:
				label.setText(R.string.menu_pause);
				view.setOnClickListener(v -> {
					sendPauseToggle();
					setOverlay(Overlay.NONE);
				});
				break;
			case DISCONNECT:
			case STOP_IPHONE:
				label.setText(row == MenuModel.Row.DISCONNECT ? R.string.menu_disconnect : R.string.menu_stop_iphone);
				view.setOnClickListener(v -> {
					dropSourceAndGoHome();
					setOverlay(Overlay.NONE);
				});
				break;
			case IPHONE_SWITCH:
				label.setText(R.string.iphone_title);
				TvStyle.SwitchPill pill = new TvStyle.SwitchPill(this, style);
				pill.setOn(iphoneEnabled);
				LinearLayout.LayoutParams pillPlace = new LinearLayout.LayoutParams(style.px(52), style.px(30));
				pillPlace.setMarginStart(style.px(12));
				view.addView(pill, pillPlace);
				menuSwitch = pill;
				view.setOnClickListener(v -> toggleIphone());
				TvStyle.speaksAsSwitch(view, pill);
				break;
			case IPHONE_ACCESS:
				label.setText(R.string.iphone_access);
				TextView value = style.rowText(this, TvStyle.T_META, TvStyle.ON_NIGHT_2, TvStyle.INK_2, style.body);
				value.setText(iphoneAccess == IphoneMirror.ACCESS_PIN ? R.string.iphone_access_pin : R.string.iphone_access_open);
				words.addView(value);
				view.setMinimumHeight(style.px(76));
				view.setOnClickListener(v -> setOverlay(Overlay.ACCESS));
				break;
			case UNPAIR:
				label.setText(R.string.menu_unpair);
				view.setOnClickListener(v -> setOverlay(Overlay.DIALOG));
				break;
			case ABOUT:
				label.setText(R.string.about);
				view.setOnClickListener(v -> setOverlay(Overlay.ABOUT));
				break;
			default:
				break;
		}
		return view;
	}

	/** M2: the two iPhone access choices, focus on the current one. */
	private void fillAccess() {
		menuHeading.setText(R.string.iphone_access);
		menuRows.removeAllViews();
		View current = null;
		for (int access : new int[]{IphoneMirror.ACCESS_PIN, IphoneMirror.ACCESS_OPEN}) {
			LinearLayout view = style.row(this);
			view.setMinimumHeight(style.px(64));
			TextView label = style.rowText(this, TvStyle.T_BODY, TvStyle.ON_NIGHT, TvStyle.INK, style.bodyStrong);
			label.setText(access == IphoneMirror.ACCESS_PIN ? R.string.iphone_access_pin : R.string.iphone_access_open);
			view.addView(label, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
			LinearLayout.LayoutParams markPlace = new LinearLayout.LayoutParams(style.px(28), style.px(28));
			markPlace.setMarginStart(style.px(16));
			view.addView(new TvStyle.RadioMark(this, style, access == iphoneAccess), markPlace);
			TvStyle.speaksAsRadio(view, access == iphoneAccess);
			view.setOnClickListener(v -> chooseAccess(access));
			menuRows.addView(view, menuRowPlace());
			if (access == iphoneAccess) {
				current = view;
			}
		}
		noWrap(menuRows);
		if (current != null) {
			current.requestFocus();
		}
	}

	private LinearLayout.LayoutParams menuRowPlace() {
		LinearLayout.LayoutParams place = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
				ViewGroup.LayoutParams.WRAP_CONTENT);
		place.bottomMargin = style.px(8);
		return place;
	}

	/** Up on the first row and Down on the last stay; Left/Right go nowhere. */
	private static void noWrap(LinearLayout list) {
		int count = list.getChildCount();
		for (int i = 0; i < count; i++) {
			View child = list.getChildAt(i);
			child.setId(View.generateViewId());
		}
		for (int i = 0; i < count; i++) {
			View child = list.getChildAt(i);
			child.setNextFocusLeftId(child.getId());
			child.setNextFocusRightId(child.getId());
			child.setNextFocusUpId(list.getChildAt(Math.max(0, i - 1)).getId());
			child.setNextFocusDownId(list.getChildAt(Math.min(count - 1, i + 1)).getId());
		}
	}

	private void toggleIphone() {
		iphoneEnabled = !iphoneEnabled;
		prefs().edit().putBoolean(PREF_IPHONE, iphoneEnabled).apply();
		if (iphoneEnabled) {
			startIphone();
		} else {
			stopIphone();
		}
		// In place: the knob slides on the focused row, the access row comes or goes below it.
		if (menuSwitch != null) {
			menuSwitch.setOn(iphoneEnabled);
		}
		syncMenuRows();
		render();
	}

	private void chooseAccess(int access) {
		if (access != iphoneAccess) {
			iphoneAccess = access;
			prefs().edit().putInt(PREF_IPHONE_ACCESS, access).apply();
			startIphone();  // restarts with the new access; a session on screen ends
		}
		setOverlay(Overlay.MENU);  // back on the access row, with its new value
	}

	// --- unpair dialog -------------------------------------------------------------------

	private void buildDialog() {
		dialogScrim = new View(this);
		dialogScrim.setBackgroundColor(TvStyle.SCRIM_DIALOG);
		dialogScrim.setVisibility(View.GONE);
		root.addView(dialogScrim, full());
		dialog = new LinearLayout(this);
		dialog.setOrientation(LinearLayout.VERTICAL);
		dialog.setGravity(Gravity.CENTER);
		dialog.setBackground(style.round(TvStyle.SURFACE, 36));
		// Optically centred: a little less above the title than below the buttons (the pills' ring is inside them).
		dialog.setPadding(style.px(32), style.px(36), style.px(32), style.px(40) - style.px(TvStyle.RING));
		TextView ask = style.text(this, TvStyle.T_H2, TvStyle.INK, style.head);
		ask.setText(R.string.unpair_ask);
		ask.setGravity(Gravity.CENTER);
		dialog.addView(ask);
		dialogAlert = style.text(this, TvStyle.T_META, TvStyle.RED_INK, style.bodyStrong);
		dialogAlert.setText(R.string.unpair_failed);
		dialogAlert.setBackground(style.round(TvStyle.RED_TINT, 16));
		dialogAlert.setPadding(style.px(16), style.px(8), style.px(16), style.px(8));
		dialogAlert.setVisibility(View.GONE);
		dialog.addView(dialogAlert, topSpaced(16));
		LinearLayout buttons = new LinearLayout(this);
		buttons.setOrientation(LinearLayout.HORIZONTAL);
		buttons.setGravity(Gravity.CENTER);
		dialogCancel = style.pill(this, TvStyle.SURFACE, TvStyle.INK_3, TvStyle.INK, 0, getString(R.string.unpair_keep), 64,
				v -> setOverlay(Overlay.MENU));
		buttons.addView(dialogCancel);
		dialogRemove = style.pill(this, TvStyle.RED, 0, TvStyle.ON_ACCENT, 0, getString(R.string.unpair_yes), 64,
				v -> unpair());
		// While busy the label fades out (the pill keeps its width) and the spinner fades in over it.
		FrameLayout removeBox = new FrameLayout(this);
		removeBox.setClipChildren(false);  // the focused pill scales by 1.03 past its box
		buttons.setClipChildren(false);
		dialog.setClipToPadding(false);
		dialog.setClipChildren(false);
		removeBox.addView(dialogRemove, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
				ViewGroup.LayoutParams.WRAP_CONTENT));
		dialogSpinner = new ProgressBar(this);
		dialogSpinner.setIndeterminateTintList(ColorStateList.valueOf(TvStyle.ON_ACCENT));
		dialogSpinner.setVisibility(View.GONE);
		removeBox.addView(dialogSpinner, new FrameLayout.LayoutParams(style.px(28), style.px(28), Gravity.CENTER));
		LinearLayout.LayoutParams removePlace = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
				ViewGroup.LayoutParams.WRAP_CONTENT);
		removePlace.setMarginStart(style.px(24) - 2 * style.px(TvStyle.RING));
		buttons.addView(removeBox, removePlace);
		dialogCancel.setId(View.generateViewId());
		dialogRemove.setId(View.generateViewId());
		dialogCancel.setNextFocusLeftId(dialogCancel.getId());
		dialogCancel.setNextFocusUpId(dialogCancel.getId());
		dialogCancel.setNextFocusDownId(dialogCancel.getId());
		dialogRemove.setNextFocusRightId(dialogRemove.getId());
		dialogRemove.setNextFocusUpId(dialogRemove.getId());
		dialogRemove.setNextFocusDownId(dialogRemove.getId());
		dialog.addView(buttons, topSpaced(20));
		dialog.setVisibility(View.GONE);
		root.addView(dialog, new FrameLayout.LayoutParams(style.px(560), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
	}

	/** The Remove button's label and spinner morph into each other when {@code animate}. */
	private void refreshDialog(boolean animate) {
		dialogAlert.setVisibility(unpairFailed ? View.VISIBLE : View.GONE);
		TextView label = dialogRemove.findViewWithTag("label");
		label.setText(unpairFailed ? R.string.try_again : R.string.unpair_yes);
		label.animate().cancel();
		dialogSpinner.animate().cancel();
		if (!animate) {
			label.setAlpha(unpairBusy ? 0f : 1f);
			setScale(label, 1f);
			dialogSpinner.setVisibility(unpairBusy ? View.VISIBLE : View.GONE);
			dialogSpinner.setAlpha(1f);
			setScale(dialogSpinner, 1f);
			return;
		}
		float small = TvStyle.motionOn() ? 0.9f : 1f;
		View out = unpairBusy ? label : dialogSpinner;
		View in = unpairBusy ? dialogSpinner : label;
		out.animate().alpha(0f).scaleX(small).scaleY(small).setStartDelay(0).setDuration(TvStyle.MORPH_OUT_MS)
				.setInterpolator(TvStyle.EASE_OUT).withEndAction(() -> {
					if (!unpairBusy) {
						dialogSpinner.setVisibility(View.GONE);
					}
				}).start();
		in.setVisibility(View.VISIBLE);
		if (in.getAlpha() >= 1f) {
			in.setAlpha(0f);
			setScale(in, small);
		}
		in.animate().alpha(1f).scaleX(1f).scaleY(1f).setStartDelay(0).setDuration(TvStyle.MORPH_IN_MS)
				.setInterpolator(TvStyle.EASE_OUT).start();
	}

	private static void setScale(View view, float scale) {
		view.setScaleX(scale);
		view.setScaleY(scale);
	}

	private void unpair() {
		if (unpairBusy) {
			return;
		}
		unpairBusy = true;
		unpairFailed = false;
		refreshDialog(true);
		if (link != null) {
			link.forget();
		} else {
			onUnpaired(false);
		}
	}

	/**
	 * "Remove from the family" came back (TvLink's thread or the UI thread). No toast: home turns
	 * to the unpaired card at once (its code follows from TvLink's immediate poll).
	 */
	private void onUnpaired(boolean removed) {
		ui.post(() -> {
			unpairBusy = false;
			unpairFailed = !removed;
			if (removed) {
				rememberPaired(false);
				pairCodeText = "";
				render();
			}
			if (overlay != Overlay.DIALOG) {
				return;
			}
			if (removed) {
				setOverlay(Overlay.NONE);
			} else {
				refreshDialog(true);
				dialogRemove.requestFocus();
			}
		});
	}

	// --- overlays ----------------------------------------------------------------------------

	/** The one place overlays open and close, each with its initial focus (screen spec §3). */
	private void setOverlay(Overlay next) {
		Overlay previous = overlay;
		overlay = next;
		menuFromBack = false;  // the MENU key, the Settings pill and every other layer; backKey sets it after
		boolean motion = TvStyle.motionOn();
		menuContent.animate().cancel();
		menuContent.setAlpha(1f);
		menuContent.setTranslationX(0f);
		if (isPanelOverlay(next) && !isPanelOverlay(previous)) {
			openPanel(motion);
		} else if (!isPanelOverlay(next) && isPanelOverlay(previous)) {
			closePanel(motion);
		}
		boolean dialogShown = next == Overlay.DIALOG;
		if (dialogShown != (previous == Overlay.DIALOG)) {
			if (dialogShown) {
				openDialog(motion);
			} else {
				closeDialog(motion);
			}
		}
		swapAboutLayers(previous, next, motion);
		blockLayersUnder(next);
		Runnable focus = () -> focusOverlay(previous, next);
		if ((previous == Overlay.MENU && next == Overlay.ACCESS) || (previous == Overlay.ACCESS && next == Overlay.MENU)) {
			swapPanelContent(next == Overlay.ACCESS, motion, focus);
		} else {
			focus.run();
		}
	}

	private void focusOverlay(Overlay previous, Overlay next) {
		switch (next) {
			case MENU:
				if (previous == Overlay.ACCESS) {
					fillMenu(MenuModel.Row.IPHONE_ACCESS);
				} else if (previous == Overlay.DIALOG) {
					fillMenu(MenuModel.Row.UNPAIR);
				} else if (previous == Overlay.ABOUT) {
					fillMenu(MenuModel.Row.ABOUT);
				} else {
					fillMenu(null);
				}
				break;
			case ACCESS:
				fillAccess();
				break;
			case DIALOG:
				dialogCancel.requestFocus();
				break;
			case ABOUT:
				if (previous == Overlay.LICENCE) {
					aboutScreen.focusOpenRow();
				} else {
					aboutScreen.focusFirst();
				}
				break;
			case LICENCE:
				aboutScreen.focusViewer();
				break;
			default:
				focusScreen();
				break;
		}
	}

	private void openPanel(boolean motion) {
		menuScrim.animate().cancel();
		menuScrim.setVisibility(View.VISIBLE);
		menuScrim.setAlpha(0f);
		menuScrim.animate().alpha(1f).setStartDelay(0).setDuration(TvStyle.ENTER_MS).setInterpolator(TvStyle.EASE_OUT).start();
		menuPanel.animate().cancel();
		menuPanel.setVisibility(View.VISIBLE);
		if (motion) {
			menuPanel.setAlpha(1f);
			menuPanel.setTranslationX(style.px(400));
			menuPanel.animate().translationX(0).setStartDelay(0).setDuration(TvStyle.PANEL_IN_MS)
					.setInterpolator(TvStyle.DRAWER).start();
		} else {
			menuPanel.setTranslationX(0);
			menuPanel.setAlpha(0f);
			menuPanel.animate().alpha(1f).setStartDelay(0).setDuration(TvStyle.ENTER_MS)
					.setInterpolator(TvStyle.EASE_OUT).start();
		}
	}

	/** The panel leaves as one piece: its rows stay (unfocusable) until it is out of sight. */
	private void closePanel(boolean motion) {
		menuPanel.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
		menuScrim.animate().cancel();
		menuScrim.animate().alpha(0f).setStartDelay(0).setDuration(TvStyle.PANEL_OUT_MS).setInterpolator(TvStyle.EASE_OUT)
				.withEndAction(() -> {
					if (!isPanelOverlay(overlay)) {
						menuScrim.setVisibility(View.GONE);
					}
				}).start();
		menuPanel.animate().cancel();
		ViewPropertyAnimator out = menuPanel.animate().setStartDelay(0).setDuration(TvStyle.PANEL_OUT_MS);
		if (motion) {
			out.translationX(style.px(400)).setInterpolator(TvStyle.DRAWER);
		} else {
			out.alpha(0f).setInterpolator(TvStyle.EASE_OUT);
		}
		out.withEndAction(() -> {
			if (!isPanelOverlay(overlay)) {
				menuPanel.setVisibility(View.GONE);
				menuPanel.setAlpha(1f);
				menuRows.removeAllViews();
				menuSwitch = null;
			}
		}).start();
	}

	/** Settings and iPhone access: the old rows slide out, the new ones in (deeper: from the right). */
	private void swapPanelContent(boolean deeper, boolean motion, Runnable fill) {
		float shift = motion ? style.px(12) * (deeper ? 1 : -1) : 0f;
		menuPanel.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);  // the old rows take no key
		menuContent.animate().alpha(0f).translationX(-shift).setStartDelay(0).setDuration(TvStyle.SWAP_OUT_MS)
				.setInterpolator(TvStyle.EASE_OUT).withEndAction(() -> {
					blockLayersUnder(overlay);
					fill.run();
					menuContent.setTranslationX(shift);
					menuContent.animate().alpha(1f).translationX(0f).setStartDelay(0).setDuration(TvStyle.SWAP_IN_MS)
							.setInterpolator(TvStyle.EASE_OUT).start();
				}).start();
	}

	/** The scrim fades with the card; the exit is quicker and only shrinks to 0.98. */
	private void openDialog(boolean motion) {
		unpairFailed = false;
		unpairBusy = false;
		refreshDialog(false);
		dialog.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
		dialogScrim.animate().cancel();
		dialogScrim.setVisibility(View.VISIBLE);
		dialogScrim.setAlpha(0f);
		dialogScrim.animate().alpha(1f).setStartDelay(0).setDuration(TvStyle.ENTER_MS).setInterpolator(TvStyle.EASE_OUT).start();
		dialog.animate().cancel();
		dialog.setVisibility(View.VISIBLE);
		dialog.setAlpha(0f);
		setScale(dialog, motion ? 0.96f : 1f);
		dialog.animate().alpha(1f).scaleX(1f).scaleY(1f).setStartDelay(0).setDuration(TvStyle.ENTER_MS)
				.setInterpolator(TvStyle.EASE_OUT).start();
	}

	private void closeDialog(boolean motion) {
		dialog.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
		float to = motion ? 0.98f : 1f;
		dialogScrim.animate().cancel();
		dialogScrim.animate().alpha(0f).setStartDelay(0).setDuration(TvStyle.EXIT_MS).setInterpolator(TvStyle.EASE_OUT)
				.withEndAction(() -> {
					if (overlay != Overlay.DIALOG) {
						dialogScrim.setVisibility(View.GONE);
					}
				}).start();
		dialog.animate().cancel();
		dialog.animate().alpha(0f).scaleX(to).scaleY(to).setStartDelay(0).setDuration(TvStyle.EXIT_MS)
				.setInterpolator(TvStyle.EASE_OUT).withEndAction(() -> {
					if (overlay != Overlay.DIALOG) {
						dialog.setVisibility(View.GONE);
					}
				}).start();
	}

	/**
	 * About and the licence viewer fade; back to the panel, About stays under it until the panel
	 * has slid in, so home never shows between them.
	 */
	private void swapAboutLayers(Overlay previous, Overlay next, boolean motion) {
		View was = aboutLayer(previous);
		View now = aboutLayer(next);
		if (was == now) {
			return;
		}
		if (was != null && now != null) {
			swapLayers(was, now, true);
		} else if (now != null) {
			showLayer(now, true);
		} else if (isPanelOverlay(next)) {
			hideLayer(was, motion ? TvStyle.PANEL_IN_MS : TvStyle.ENTER_MS, TvStyle.EXIT_MS);
		} else {
			hideLayer(was, 0, TvStyle.EXIT_MS);
		}
	}

	private View aboutLayer(Overlay o) {
		return o == Overlay.ABOUT ? aboutScreen.about : o == Overlay.LICENCE ? aboutScreen.viewer : null;
	}

	private static boolean isPanelOverlay(Overlay o) {
		return o == Overlay.MENU || o == Overlay.ACCESS || o == Overlay.DIALOG;
	}

	/** Buttons under an overlay must not take focus from it. */
	private void blockLayersUnder(Overlay o) {
		int block = o == Overlay.NONE ? ViewGroup.FOCUS_AFTER_DESCENDANTS : ViewGroup.FOCUS_BLOCK_DESCENDANTS;
		home.setDescendantFocusability(shownLayer == home ? block : ViewGroup.FOCUS_BLOCK_DESCENDANTS);
		center.setDescendantFocusability(shownLayer == center ? block : ViewGroup.FOCUS_BLOCK_DESCENDANTS);
		menuPanel.setDescendantFocusability(isPanelOverlay(o) && o != Overlay.DIALOG
				? ViewGroup.FOCUS_AFTER_DESCENDANTS : ViewGroup.FOCUS_BLOCK_DESCENDANTS);
	}

	// --- lifecycle -------------------------------------------------------------------

	@Override
	protected void onStart() {
		super.onStart();
		isStarted = true;
		startedAt = SystemClock.uptimeMillis();
		startServices();
		watchNetwork();
		startIphone();
		lastTick = SystemClock.uptimeMillis();
		refreshNetwork();
		ui.post(tick);
		render();
	}

	@Override
	protected void onStop() {
		super.onStop();
		isStarted = false;
		ui.removeCallbacks(tick);
		ui.removeCallbacks(dotsTick);
		ui.removeCallbacks(backHintDue);
		pulseMark(false);
		if (connectivity != null && networkCallback != null) {
			try {
				connectivity.unregisterNetworkCallback(networkCallback);
			} catch (Exception ignored) {
			}
			networkCallback = null;
		}
		mirror.stop();
		releaseMulticast();
		iphoneSource = false;
		iphoneAudioConfig = null;
		iphoneAudioStarted = null;
		arbiter.reset();
		flow.pinDone();
		flow.goHome();
		stopServices();
		decoder.stop();
		audio.stop();
		abandonAudioFocus();
		showing = false;
		streamWidth = 0;
		if (overlay != Overlay.NONE) {
			setOverlay(Overlay.NONE);
		}
		render();
	}

	/** StreamReceiver (phones and browsers) and TvLink (nimovo.store). */
	private void startServices() {
		receiver = new StreamReceiver(this, this, tvName);
		audio.clock = receiver;
		link = new TvLink(this, new TvLink.Listener() {
			@Override
			public void onPairing(boolean nowPaired, String code, String qrUrl) {
				MainActivity.this.onPairing(nowPaired, code, qrUrl);
			}

			@Override
			public void onUnpaired(boolean removed) {
				MainActivity.this.onUnpaired(removed);
			}
		}, tvName, StreamReceiver.WEB_PORT);
		receiver.setTokenCheck(link::verify);
		boolean started;
		try {
			receiver.start();
			started = true;
		} catch (Exception error) {
			Log.w(TAG, "receiver could not start", error);
			started = false;
		}
		flow.receiverStarted(started);
		link.start();
	}

	private void stopServices() {
		if (receiver != null) {
			try {
				receiver.stop();
			} catch (Exception error) {
				Log.w(TAG, "receiver stop failed", error);
			}
		}
		if (link != null) {
			link.stop();
		}
	}

	private void acquireMulticast() {
		try {
			WifiManager wifi = getApplicationContext().getSystemService(WifiManager.class);
			if (wifi != null && multicastLock == null) {
				multicastLock = wifi.createMulticastLock("NimovoTv-mDNS");
				multicastLock.setReferenceCounted(false);
				multicastLock.acquire();
			}
		} catch (Exception error) {
			Log.w(TAG, "multicast lock unavailable", error);
		}
	}

	private void releaseMulticast() {
		try {
			if (multicastLock != null && multicastLock.isHeld()) {
				multicastLock.release();
			}
		} catch (Exception ignored) {
		}
		multicastLock = null;
	}

	/** Starts (or restarts) iPhone screen mirroring when it is on; a session on screen ends first. */
	private void startIphone() {
		if (!iphoneBundled || !iphoneEnabled || !isStarted) {
			return;
		}
		endIphoneSession();
		iphoneDiscoverable = null;
		acquireMulticast();  // mDNS for the iPhone only; the permission comes with :mirror
		mirror.start(getString(R.string.tv_display_name, tvName), iphoneAccess, ownMdns);
	}

	private void stopIphone() {
		endIphoneSession();
		mirror.stop();
		releaseMulticast();
		iphoneDiscoverable = null;
	}

	/** Whatever the iPhone showed (PIN or picture) goes; the TV goes home if it was on screen. */
	private void endIphoneSession() {
		flow.pinDone();
		if (arbiter.current() == SourceArbiter.Source.IPHONE) {
			arbiter.drop();
			flow.goHome();
		}
	}

	/** A network that comes back (the Wi-Fi dropped) gets this TV announced again. */
	private void watchNetwork() {
		if (connectivity == null) {
			return;
		}
		networkCallback = new ConnectivityManager.NetworkCallback() {
			private boolean seen;

			@Override
			public void onAvailable(Network network) {
				ui.post(() -> {
					refreshNetwork();
					if (seen && receiver != null) {
						receiver.reannounce();
					}
					if (seen) {
						mirror.reannounce();
					}
					if (seen && link != null) {
						link.beatNow();
					}
					seen = true;
				});
			}

			@Override
			public void onLost(Network network) {
				ui.post(MainActivity.this::refreshNetwork);
			}
		};
		try {
			connectivity.registerDefaultNetworkCallback(networkCallback);
		} catch (Exception error) {
			Log.w(TAG, "network callback unavailable", error);
			networkCallback = null;
		}
	}

	// --- pairing (TvLink) ---------------------------------------------------------------

	/** The pairing as nimovo.store last said it, kept for the next start (UI thread). */
	private void rememberPaired(boolean now) {
		if (now != prefs().getBoolean(PREF_PAIRED, false)) {
			prefs().edit().putBoolean(PREF_PAIRED, now).apply();
		}
		paired = now;
	}

	/** TvLink heard from nimovo.store (its thread). */
	private void onPairing(boolean nowPaired, String code, String qrUrl) {
		ui.post(() -> {
			boolean justPaired = nowPaired && pairKnown && !paired;
			rememberPaired(nowPaired);
			if (justPaired) {
				greetingUntil = SystemClock.uptimeMillis() + PAIRED_NOTE_MS;
				ui.postDelayed(this::render, PAIRED_NOTE_MS + 50);
			}
			pairCodeText = code.length() == 6 ? code.substring(0, 3) + " " + code.substring(3) : code;
			if (nowPaired) {
				qrShown = "";  // the old code is dead on the server; it is never shown again
				qrImage.setImageDrawable(null);
			} else if (!qrUrl.equals(qrShown)) {
				Bitmap image = TvStyle.qr(qrUrl, style.px(QR_SIZE));
				if (image != null) {
					qrImage.setImageBitmap(image);
					qrShown = qrUrl;
				}
			}
			pairKnown = true;
			if (overlay == Overlay.MENU) {
				View focused = menuRows.findFocus();
				Object row = focused != null ? focused.getTag() : null;
				fillMenu(row instanceof MenuModel.Row ? (MenuModel.Row) row : null);
			}
			if (overlay == Overlay.DIALOG && !paired) {
				setOverlay(Overlay.MENU);  // the family removed it from its list meanwhile
			}
			render();
		});
	}

	// --- StreamReceiver.Listener (network threads) ---------------------------------

	@Override
	public void onStreamStarted(int width, int height) {
		ui.post(() -> {
			arbiter.claim(SourceArbiter.Source.PHONE);
			pictureHeld = false;
			iphoneSource = false;
			streamMime = MediaFormat.MIMETYPE_VIDEO_AVC;
			streamWidth = width;
			streamHeight = height;
			showing = false;
			flow.streamStarted(SourceArbiter.Source.PHONE, SystemClock.uptimeMillis());
			fitVideo();
			startDecoder();
			render();
		});
	}

	@Override
	public void onFrame(byte[] data, int size, long ptsUs, boolean key, boolean config) {
		if (iphoneSource || pictureHeld) {
			return;
		}
		if (!decoder.submit(data, size, ptsUs, config)) {
			StreamReceiver current = receiver;
			if (current != null) {
				current.requestKeyFrame();
			}
		}
	}

	@Override
	public void onAudio(byte[] data, int offset, int size, long ptsUs, boolean config) {
		if (iphoneSource || pictureHeld) {
			return;
		}
		if (config) {
			audio.onConfig(data, offset, size);
		} else {
			audio.onPacket(data, offset, size, ptsUs);
		}
	}

	@Override
	public void onStreamEnded(boolean lost) {
		ui.post(() -> {
			if (!arbiter.ended(SourceArbiter.Source.PHONE)) {
				return;  // an iPhone took over: the phone's late end must not blank it
			}
			audio.stop();
			decoder.stop();
			streamWidth = 0;
			showing = false;
			flow.streamEnded(SourceArbiter.Source.PHONE, lost, SystemClock.uptimeMillis());
			render();
		});
	}

	// --- iPhone screen mirroring ---------------------------------------------------------

	private final IphoneMirror.Listener iphoneEvents = new IphoneMirror.Listener() {
		@Override
		public void onIphoneStarted(int width, int height, boolean hevc) {
			// A held iPhone that starts mirroring again is a fresh start too.
			boolean fresh = arbiter.current() != SourceArbiter.Source.IPHONE || pictureHeld;
			pictureHeld = false;
			arbiter.claim(SourceArbiter.Source.IPHONE);
			iphoneSource = true;
			flow.pinDone();
			streamMime = hevc ? MediaFormat.MIMETYPE_VIDEO_HEVC : MediaFormat.MIMETYPE_VIDEO_AVC;
			streamWidth = width;
			streamHeight = height;
			if (fresh) {
				showing = false;
				flow.streamStarted(SourceArbiter.Source.IPHONE, SystemClock.uptimeMillis());
			}
			fitVideo();
			startDecoder();
			startIphoneAudio(iphoneAudioConfig);
			render();
		}

		@Override
		public void onIphoneFrame(ByteBuffer data, int size, long ptsUs, boolean key, boolean configOnly) {
			if (!iphoneSource || pictureHeld) {
				return;
			}
			if (displayPriority.get() == null) {
				Process.setThreadPriority(Process.THREAD_PRIORITY_DISPLAY);
				displayPriority.set(Boolean.TRUE);
			}
			decoder.submit(data, size, ptsUs, key, configOnly);  // a failure calls onTrouble
		}

		@Override
		public void onIphoneEnded(boolean lost) {
			if (!arbiter.ended(SourceArbiter.Source.IPHONE)) {
				return;
			}
			iphoneSource = false;
			iphoneAudioConfig = null;
			iphoneAudioStarted = null;
			audio.stop();
			decoder.stop();
			abandonAudioFocus();
			streamWidth = 0;
			showing = false;
			flow.streamEnded(SourceArbiter.Source.IPHONE, lost, SystemClock.uptimeMillis());
			render();
		}

		@Override
		public void onIphonePin(String pin) {
			for (int i = 0; i < pinDigits.length; i++) {
				pinDigits[i].setText(i < pin.length() ? String.valueOf(pin.charAt(i)) : "");
			}
			pinTiles.setContentDescription(spokenDigits(pin));
			flow.pinRequested();
			render();
		}

		@Override
		public void onIphonePinDone() {
			flow.pinDone();
			render();
		}

		@Override
		public void onIphonePaused(boolean paused) {
			// the last frame stays; nothing to show
		}

		@Override
		public void onIphoneVolume(float gain) {
			audio.setGain(gain);
		}

		@Override
		public void onIphoneAudioStarted(boolean eld, byte[] audioSpecificConfig) {
			iphoneAudioEld = eld;
			iphoneAudioConfig = audioSpecificConfig;
			// Protocol thread: the start runs on the main thread, where releaseSource clears
			// iphoneSource, so a source that lost the screen meanwhile gets no sound back.
			ui.post(() -> startIphoneAudio(audioSpecificConfig));
		}

		@Override
		public void onIphoneAudio(ByteBuffer data, int size, long ptsUs) {
			if (iphoneSource && !pictureHeld) {
				audio.onAac(data, size, ptsUs);
			}
		}

		@Override
		public void onIphoneAudioFlush() {
			if (iphoneSource) {
				audio.flush();
			}
		}

		@Override
		public void onIphoneDiscoverable(boolean discoverable) {
			iphoneDiscoverable = discoverable;
			render();
		}
	};

	/**
	 * Main thread: the iPhone's sound starts once per audio config, only while the iPhone holds the
	 * screen and {@code config} is still the latest one.
	 */
	private void startIphoneAudio(byte[] config) {
		if (!iphoneSource || pictureHeld || config == null || config != iphoneAudioConfig
				|| config == iphoneAudioStarted) {
			return;
		}
		iphoneAudioStarted = config;
		audio.startAac(iphoneAudioEld, config, mirror.newClock());
		requestAudioFocus();
	}

	/** The arbiter's owner: the source that lost the screen is told to go and its decoding stops. */
	private void releaseSource(SourceArbiter.Source old) {
		if (old == SourceArbiter.Source.PHONE) {
			if (receiver != null) {
				receiver.dropClient();
			}
		} else if (old == SourceArbiter.Source.IPHONE) {
			mirror.disconnect();
			iphoneSource = false;
			iphoneAudioConfig = null;
			iphoneAudioStarted = null;
			abandonAudioFocus();
		}
		decoder.stop();
		audio.stop();
		streamWidth = 0;
		showing = false;
		pictureHeld = false;
	}

	/**
	 * "No picture" (E3): the decoder and the sound stop, but the source stays connected, so Try
	 * again can start the picture on the same connection (the TV cannot call a sender back: the
	 * phone only reconnects after a loss and an iPhone never does). OK, Back or the timeout drop it.
	 */
	private void holdPicture() {
		pictureHeld = true;
		decoder.stop();
		audio.stop();
		iphoneAudioStarted = null;
		showing = false;
	}

	/** Try again on "no picture": the decoder starts again for the held source, from a key frame. */
	private void retryPicture() {
		if (arbiter.current() == SourceArbiter.Source.NONE || !flow.retryPicture(SystemClock.uptimeMillis())) {
			act(TvFlow.Action.GO_HOME);
			return;
		}
		pictureHeld = false;
		startDecoder();  // asks the phone for a key frame, or primes the iPhone's cached one
		startIphoneAudio(iphoneAudioConfig);
		render();
	}

	/** The TV ends what plays itself (Disconnect, Stop iPhone mirroring, no picture). */
	private void dropSourceAndGoHome() {
		arbiter.drop();
		flow.goHome();
		render();
	}

	private void requestAudioFocus() {
		if (hasAudioFocus || audioManager == null || !iphoneSource) {
			return;
		}
		int result;
		if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
			focusRequest = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
					.setAudioAttributes(AudioPlayer.mediaAttributes()).build();
			result = audioManager.requestAudioFocus(focusRequest);
		} else {
			result = requestFocusLegacy();
		}
		hasAudioFocus = result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED;
	}

	@SuppressWarnings("deprecation")
	private int requestFocusLegacy() {
		return audioManager.requestAudioFocus(null, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN);
	}

	@SuppressWarnings("deprecation")
	private void abandonAudioFocus() {
		if (!hasAudioFocus || audioManager == null) {
			return;
		}
		if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && focusRequest != null) {
			audioManager.abandonAudioFocusRequest(focusRequest);
		} else {
			audioManager.abandonAudioFocus(null);
		}
		hasAudioFocus = false;
	}

	// --- VideoDecoder.Listener (decoder thread) ------------------------------------

	@Override
	public void onRendered(long ptsUs) {
		lastRenderedAt = SystemClock.uptimeMillis();
		StreamReceiver current = receiver;
		synchronized (statsLock) {
			renderedSinceTick++;
			if (!iphoneSource && current != null && current.clockKnown()) {
				double lag = (current.toPhoneUs(SystemClock.elapsedRealtimeNanos() / 1000) - ptsUs) / 1000.0;
				lagMsAverage = lagMsAverage < 0 ? lag : lagMsAverage * 0.9 + lag * 0.1;
			}
		}
		if (!showing) {
			showing = true;
			ui.post(() -> {
				if (flow.rendered(SystemClock.uptimeMillis())) {
					render();
				}
			});
		}
	}

	@Override
	public void onTrouble() {
		requestKeyFrame();
	}

	@Override
	public void onPictureSize(int width, int height) {
		if (!iphoneSource) {
			return;  // the phone's size comes with its HELLO
		}
		ui.post(() -> {
			if (iphoneSource) {
				streamWidth = width;
				streamHeight = height;
				fitVideo();
			}
		});
	}

	/** Start again from a key frame: the phone sends one when asked; an iPhone cannot be asked (recover). */
	private void requestKeyFrame() {
		if (iphoneSource) {
			if (!recoverPending) {
				recoverPending = true;
				ui.post(this::recoverIphoneDecoder);
			}
		} else {
			StreamReceiver current = receiver;
			if (current != null) {
				current.requestKeyFrame();
			}
		}
	}

	/** Flush, feed the cached key frame, and restart the decoder if still nothing shows in 3 s. */
	private void recoverIphoneDecoder() {
		recoverPending = false;
		long now = SystemClock.uptimeMillis();
		if (!iphoneSource || !decoder.isRunning() || now - lastRecoverAt < IPHONE_RECOVER_GAP_MS) {
			return;
		}
		lastRecoverAt = now;
		Log.i(TAG, "iPhone decoder recovery: flush and re-feed the key frame");
		decoder.flush();
		primeIphoneDecoder();
		long mark = lastRenderedAt;
		ui.postDelayed(() -> {
			if (iphoneSource && lastRenderedAt == mark) {
				Log.w(TAG, "iPhone decoder showed nothing after recovery: restarting it");
				startDecoder();
			}
		}, IPHONE_RECOVER_CHECK_MS);
	}

	/** iPhones send key frames rarely and the TV cannot ask: a late decoder starts from the cached one. */
	private void primeIphoneDecoder() {
		IphoneMirror.KeyFrame frame = mirror.latestKeyFrame();
		if (frame != null) {
			decoder.submit(ByteBuffer.wrap(frame.data), frame.data.length, frame.ptsUs, !frame.configOnly, frame.configOnly);
		}
	}

	// --- remote ----------------------------------------------------------------------

	@Override
	public boolean dispatchKeyEvent(KeyEvent event) {
		if (event.getAction() == KeyEvent.ACTION_DOWN) {
			noteKey();
		}
		return super.dispatchKeyEvent(event);
	}

	@Override
	public boolean onKeyDown(int keyCode, KeyEvent event) {
		if (keyCode == KeyEvent.KEYCODE_BACK) {
			if (event.getRepeatCount() > 0) {
				return true;
			}
			backKeyAt = SystemClock.uptimeMillis();
			if (backKey()) {
				return true;
			}
			return super.onKeyDown(keyCode, event);
		}
		if (keyCode == KeyEvent.KEYCODE_MENU) {
			if (overlay == Overlay.NONE) {
				return act(flow.key(TvFlow.Key.MENU, SystemClock.uptimeMillis())) || super.onKeyDown(keyCode, event);
			}
			setOverlay(overlay == Overlay.DIALOG ? Overlay.MENU : Overlay.NONE);
			return true;
		}
		if (overlay != Overlay.NONE) {
			return super.onKeyDown(keyCode, event);
		}
		switch (keyCode) {
			case KeyEvent.KEYCODE_DPAD_CENTER:
			case KeyEvent.KEYCODE_ENTER:
			case KeyEvent.KEYCODE_NUMPAD_ENTER:
				return act(flow.key(TvFlow.Key.OK, SystemClock.uptimeMillis())) || super.onKeyDown(keyCode, event);
			case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
			case KeyEvent.KEYCODE_MEDIA_PLAY:
			case KeyEvent.KEYCODE_MEDIA_PAUSE:
				return act(flow.key(TvFlow.Key.PLAY_PAUSE, SystemClock.uptimeMillis())) || super.onKeyDown(keyCode, event);
			default:
				return super.onKeyDown(keyCode, event);
		}
	}

	private void noteKey() {
		if (codeShown) {
			codeAwakeUntil = SystemClock.uptimeMillis() + CODE_AWAKE_MS;
			refreshKeepOn();
		}
	}

	/** Back on any layer; false when the app should be left (top level). */
	private boolean backKey() {
		long now = SystemClock.uptimeMillis();
		switch (overlay) {
			case MENU:
				if (menuFromBack && flow.session(now) != SourceArbiter.Source.NONE) {
					dropSourceAndGoHome();  // Back, Back: the stream ends, as the panel's first row would
				}
				setOverlay(Overlay.NONE);
				return true;
			case ACCESS:
			case DIALOG:
			case ABOUT:
				setOverlay(Overlay.MENU);
				return true;
			case LICENCE:
				setOverlay(Overlay.ABOUT);
				return true;
			default:
				break;
		}
		TvFlow.Action action = flow.key(TvFlow.Key.BACK, now);
		if (action == TvFlow.Action.LEAVE_APP) {
			return false;
		}
		boolean handled = act(action);
		menuFromBack = action == TvFlow.Action.OPEN_MENU;  // after act: opening the panel clears it
		return handled;
	}

	private void leaveApp() {
		if (!moveTaskToBack(true)) {
			finish();
		}
	}

	/** Does what TvFlow decided; false when nothing was done (the key goes on to the system). */
	private boolean act(TvFlow.Action action) {
		switch (action) {
			case OPEN_MENU:
				setOverlay(Overlay.MENU);
				return true;
			case PAUSE_TOGGLE:
				sendPauseToggle();
				return true;
			case GO_HOME:
				if (arbiter.current() != SourceArbiter.Source.NONE) {
					arbiter.drop();
				}
				flow.goHome();
				render();
				return true;
			case CANCEL_PIN:
				mirror.disconnect();
				flow.pinDone();
				render();
				return true;
			case NETWORK_SETTINGS:
				openNetworkSettings();
				return true;
			case RETRY_START:
				stopServices();
				startServices();
				render();
				return true;
			case RETRY_PICTURE:
				retryPicture();
				return true;
			case NONE:
				return true;  // swallowed: nothing on this screen takes it
			default:
				return false;
		}
	}

	private void openNetworkSettings() {
		for (String action : new String[]{Settings.ACTION_WIFI_SETTINGS, Settings.ACTION_SETTINGS}) {
			try {
				startActivity(new Intent(action));
				return;
			} catch (Exception ignored) {
			}
		}
	}

	private void sendPauseToggle() {
		StreamReceiver current = receiver;
		if (!iphoneSource && current != null && current.hasClient()) {
			current.sendRemote("pause_toggle");
		}
	}

	// --- screens ---------------------------------------------------------------------------

	/** Shows what TvFlow says, with fresh content; crossfades and moves focus when the screen changes. */
	private void render() {
		if (home == null) {
			return;
		}
		long now = SystemClock.uptimeMillis();
		TvFlow.Screen screen = flow.screen(now);
		View layer;
		switch (screen) {
			case HOME:
				layer = home;
				break;
			case PIN:
				layer = pinLayer;
				break;
			case PLAYING:
				layer = null;
				break;
			default:
				layer = center;
				break;
		}
		boolean changed = screen != shown;
		if (changed) {
			shownAt = now;
		}
		if (layer != shownLayer) {
			View old = shownLayer;
			shownLayer = layer;
			swapLayers(old, layer, shown != null);
			if (layer == pinLayer && shown != null) {
				risePinTiles();
			}
		} else if (shown == null && layer != null) {
			layer.setVisibility(View.VISIBLE);
		}
		shown = screen;
		fillHome(now);
		if (layer == center) {
			fillCenter(screen);
		}
		ui.removeCallbacks(dotsTick);
		if (screen == TvFlow.Screen.LOST) {
			if (TvStyle.motionOn()) {
				ui.post(dotsTick);
			} else {
				for (int i = 0; i < dots.getChildCount(); i++) {
					dots.getChildAt(i).setAlpha(1f);  // reduced motion: the dots stand still
				}
			}
		}
		pulseMark(screen == TvFlow.Screen.CONNECTING);
		if (changed) {
			refreshBackHint();
			if (layer != null) {
				announceScreen(layer);
			}
		}
		blockLayersUnder(overlay);
		if (changed && overlay == Overlay.NONE) {
			focusScreen();
		}
		if (overlay == Overlay.MENU && changed) {
			View focused = menuRows.findFocus();
			Object row = focused != null ? focused.getTag() : null;
			fillMenu(row instanceof MenuModel.Row ? (MenuModel.Row) row : null);
		}
		refreshPairState(screen, now);
		refreshStatsVisibility();
		refreshKeepOn();
	}

	/**
	 * Only the upper of the two layers is ever see-through, so a swap never dips towards the black
	 * root: a layer above fades in (200 ms) over the old one, which goes when it is covered; a layer
	 * below shows at once while the old one fades out (150 ms).
	 */
	private void swapLayers(View old, View next, boolean animate) {
		boolean nextOnTop = next != null && (old == null || root.indexOfChild(next) > root.indexOfChild(old));
		if (next != null) {
			showLayer(next, animate && nextOnTop);
		}
		if (old != null) {
			if (!animate) {
				hideLayer(old, 0, 0);
			} else if (nextOnTop) {
				hideLayer(old, TvStyle.ENTER_MS, 0);
			} else {
				hideLayer(old, 0, TvStyle.EXIT_MS);
			}
		}
	}

	private void showLayer(View layer, boolean fade) {
		layer.animate().cancel();
		layer.setVisibility(View.VISIBLE);
		if (layer instanceof ViewGroup) {
			((ViewGroup) layer).setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
		}
		if (fade) {
			layer.setAlpha(0f);
			layer.animate().alpha(1f).setStartDelay(0).setDuration(TvStyle.ENTER_MS).setInterpolator(TvStyle.EASE_OUT).start();
		} else {
			layer.setAlpha(1f);
		}
	}

	/** Fades {@code layer} out over {@code duration} after {@code delay} (0 = held, then gone). */
	private void hideLayer(View layer, long delay, long duration) {
		layer.animate().cancel();
		if (layer instanceof ViewGroup) {
			((ViewGroup) layer).setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
		}
		Runnable gone = () -> {
			if (!layerWanted(layer)) {
				layer.setVisibility(View.GONE);
				layer.setAlpha(1f);
			}
		};
		if (delay == 0 && duration == 0) {
			gone.run();
			return;
		}
		layer.animate().alpha(duration > 0 ? 0f : layer.getAlpha()).setStartDelay(delay).setDuration(duration)
				.setInterpolator(TvStyle.EASE_OUT).withEndAction(gone).start();
	}

	/** The layer is what shows now: a fade that ends late must not hide it. */
	private boolean layerWanted(View layer) {
		return layer == shownLayer || layer == aboutLayer(overlay);
	}

	/** One repeating animator; stopping it puts the mark back at its size. No pulse with reduced motion. */
	private void pulseMark(boolean on) {
		if (on && TvStyle.motionOn()) {
			if (!markPulse.isStarted()) {
				markPulse.start();
			}
		} else {
			markPulse.cancel();
			setScale(centerMark, 1f);
		}
	}

	/** The PIN tiles rise into place one after another, in reading order. */
	private void risePinTiles() {
		if (!TvStyle.motionOn()) {
			return;  // the layer's fade is enough
		}
		for (int i = 0; i < pinDigits.length; i++) {
			TextView tile = pinDigits[i];
			tile.animate().cancel();
			tile.setAlpha(0f);
			tile.setTranslationY(style.px(12));
			setScale(tile, 0.96f);
			tile.animate().alpha(1f).translationY(0f).scaleX(1f).scaleY(1f).setStartDelay(i * TvStyle.TILE_STAGGER_MS)
					.setDuration(TvStyle.TILE_MS).setInterpolator(TvStyle.EASE_OUT).start();
		}
	}

	/** "Added to your family": the badge pops in with a gentle overshoot, the title rises after it. */
	private void enterGreeting() {
		greetLeaving = false;
		greeting.animate().cancel();
		greeting.setAlpha(1f);
		boolean motion = TvStyle.motionOn();
		greetBadge.animate().cancel();
		greetBadge.setAlpha(0f);
		setScale(greetBadge, motion ? 0.6f : 1f);
		greetBadge.animate().scaleX(1f).scaleY(1f).setStartDelay(0).setDuration(TvStyle.BADGE_MS)
				.setInterpolator(TvStyle.OVERSHOOT).start();
		greetBadge.animate().alpha(1f).setStartDelay(0).setDuration(TvStyle.ENTER_MS).setInterpolator(TvStyle.EASE_OUT).start();
		greetTitle.animate().cancel();
		greetTitle.setAlpha(0f);
		greetTitle.setTranslationY(motion ? style.px(8) : 0f);
		greetTitle.animate().alpha(1f).translationY(0f).setStartDelay(TvStyle.TITLE_RISE_DELAY_MS)
				.setDuration(TvStyle.TITLE_RISE_MS).setInterpolator(TvStyle.EASE_OUT).start();
	}

	/** The greeting fades out, then the card's own content fades back in. */
	private void leaveGreeting() {
		greetLeaving = true;
		greeting.animate().alpha(0f).setStartDelay(0).setDuration(TvStyle.EXIT_MS).setInterpolator(TvStyle.EASE_OUT)
				.withEndAction(() -> {
					greetLeaving = false;
					greeting.setAlpha(1f);
					render();
					for (View part : new View[]{cardATitle, codeRow, pairedBox}) {
						part.setAlpha(0f);
						part.animate().alpha(1f).setStartDelay(0).setDuration(TvStyle.ENTER_MS)
								.setInterpolator(TvStyle.EASE_OUT).start();
					}
				}).start();
	}

	/**
	 * A3: a full-screen change is spoken. The layer is a pane titled with what the screen says
	 * (the PIN screen: its title and the digits), which TalkBack reads when the pane appears or
	 * its title changes; before API 28 the same words are announced.
	 */
	private void announceScreen(View layer) {
		CharSequence title;
		if (layer == home) {
			title = cardATitle.getText();
		} else if (layer == pinLayer) {
			CharSequence pin = pinTiles.getContentDescription();
			title = pin != null ? getString(R.string.iphone_pin_title) + ", " + pin : getString(R.string.iphone_pin_title);
		} else {
			title = centerTitle.getText();
		}
		if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
			layer.setAccessibilityPaneTitle(title);
		} else {
			layer.announceForAccessibility(title);
		}
	}

	/** "4719" -> "4 7 1 9": a screen reader says the digits one by one, not "four thousand...". */
	static String spokenDigits(String digits) {
		StringBuilder spoken = new StringBuilder();
		for (int i = 0; i < digits.length(); i++) {
			if (i > 0) {
				spoken.append(' ');
			}
			spoken.append(digits.charAt(i));
		}
		return spoken.toString();
	}

	/** The new screen starts without the Back hint; a waiting one (TvFlow.backHint) gets it later. */
	private void refreshBackHint() {
		ui.removeCallbacks(backHintDue);
		for (View hint : new View[]{lostHint, pinHint}) {
			hint.animate().cancel();
			hint.setVisibility(View.INVISIBLE);
		}
		if (flow.backHint(shownAt) != TvFlow.Action.NONE) {
			ui.postDelayed(backHintDue, TvFlow.BACK_HINT_AFTER_MS);
		}
	}

	/** BACK_HINT_AFTER_MS on a waiting screen: its hint fades in (appears at once with reduced motion). */
	private final Runnable backHintDue = () -> {
		TvFlow.Action back = flow.backHint(SystemClock.uptimeMillis());
		View hint = back == TvFlow.Action.CANCEL_PIN ? pinHint : back == TvFlow.Action.GO_HOME ? lostHint : null;
		if (hint == null) {
			return;
		}
		hint.setVisibility(View.VISIBLE);
		if (TvStyle.motionOn()) {
			hint.setAlpha(0f);
			hint.animate().alpha(1f).setStartDelay(0).setDuration(TvStyle.ENTER_MS).setInterpolator(TvStyle.EASE_OUT).start();
		} else {
			hint.setAlpha(1f);
		}
	};

	/** One initial focus per screen: Settings on home, the button on an error, nothing on the others. */
	private void focusScreen() {
		if (shownLayer == home) {
			settingsButton.requestFocus();
		} else if (shownLayer == center && centerPrimary.getVisibility() == View.VISIBLE) {
			centerPrimary.requestFocus();
		} else {
			View focused = getCurrentFocus();
			if (focused != null) {
				focused.clearFocus();
			}
		}
	}

	private void fillHome(long now) {
		boolean cardB = iphoneBundled && iphoneEnabled;
		if (cardALayout != (cardB ? 1 : 2)) {
			cardALayout = cardB ? 1 : 2;
			this.cardB.setVisibility(cardB ? View.VISIBLE : View.GONE);
			cardA.setLayoutParams(new LinearLayout.LayoutParams(style.px(cardB ? CARD_A_WIDTH : CARD_A_ALONE),
					ViewGroup.LayoutParams.MATCH_PARENT));
			cards.setGravity(cardB ? Gravity.START : Gravity.CENTER_HORIZONTAL);
		}
		boolean unavailable = Boolean.FALSE.equals(iphoneDiscoverable);
		cardBSteps.setText(unavailable ? R.string.iphone_unavailable : R.string.iphone_hint);
		style.size(cardBSteps, unavailable ? TvStyle.T_META : TvStyle.T_BODY_L);
		cardBSteps.setTextColor(unavailable ? TvStyle.INK_3 : TvStyle.INK_2);
		cardBIcon.setAlpha(unavailable ? 0.5f : 1f);

		boolean greet = now < greetingUntil;
		if (greet != greetShown) {
			greetShown = greet;
			if (greet) {
				enterGreeting();
			} else {
				leaveGreeting();
			}
		}
		boolean cardContent = !greet && !greetLeaving;
		boolean code = pairKnown && !paired && !qrShown.isEmpty();
		boolean late = !pairKnown && now - startedAt >= NO_INTERNET_AFTER_MS;
		// The first answer (or the fresh code after unpairing) is on its way: a quiet placeholder in
		// the code's place, so the card is never a lone title.
		boolean pending = !paired && !code && !late;
		boolean textCard = cardContent && !code && !pending;  // paired, or no internet yet: no code
		cardATitle.setVisibility(cardContent ? View.VISIBLE : View.GONE);
		cardATitle.setText(textCard ? R.string.home_play_title : R.string.home_pair_title);
		cardA.setGravity(textCard ? Gravity.CENTER_VERTICAL : Gravity.TOP);
		int height = textCard ? CARDS_HEIGHT_TEXT : CARDS_HEIGHT;
		if (height != cardsHeight) {
			cardsHeight = height;
			cards.setLayoutParams(cardsPlace(height));
		}
		greeting.setVisibility(cardContent ? View.GONE : View.VISIBLE);
		codeRow.setVisibility(cardContent && (code || pending) ? View.VISIBLE : View.GONE);
		Drawable qrGround = code ? qrPaper : qrPending;
		if (qrImage.getBackground() != qrGround) {
			qrImage.setBackground(qrGround);
		}
		pairUrl.setVisibility(code ? View.VISIBLE : View.GONE);
		pairHint.setVisibility(code ? View.VISIBLE : View.GONE);
		codeText.setText(code ? pairCodeText : getString(R.string.pair_code_pending));
		codeText.setTextColor(code ? TvStyle.INK : TvStyle.INK_3);
		pairedBox.setVisibility(textCard ? View.VISIBLE : View.GONE);
		pairedChip.setVisibility(paired ? View.VISIBLE : View.GONE);
		noInternet.setVisibility(late && !paired ? View.VISIBLE : View.GONE);
		weakChip.setVisibility(onNetwork && weakSignal ? View.VISIBLE : View.GONE);
	}

	private void fillCenter(TvFlow.Screen screen) {
		boolean connecting = screen == TvFlow.Screen.CONNECTING;
		boolean lost = screen == TvFlow.Screen.LOST;
		boolean iphone = flow.source() == SourceArbiter.Source.IPHONE;
		centerMark.setVisibility(connecting ? View.VISIBLE : View.GONE);
		int icon = screen == TvFlow.Screen.NO_NETWORK ? R.drawable.ic_wifi_off
				: screen == TvFlow.Screen.START_FAILED || screen == TvFlow.Screen.NO_PICTURE ? R.drawable.ic_warning : 0;
		centerIcon.setVisibility(icon != 0 ? View.VISIBLE : View.GONE);
		if (icon != 0) {
			centerIcon.setImageResource(icon);
		}
		style.size(centerTitle, connecting ? TvStyle.T_H2 : TvStyle.T_H1);
		int title = connecting ? R.string.connecting : lost ? R.string.lost
				: screen == TvFlow.Screen.NO_NETWORK ? R.string.no_network
				: screen == TvFlow.Screen.START_FAILED ? R.string.start_failed : R.string.no_picture;
		centerTitle.setText(title);
		boolean powerHint = flow.repeatFailure(SystemClock.uptimeMillis());
		View lineRow = (View) centerLine.getParent();
		lineRow.setVisibility(lost || powerHint ? View.VISIBLE : View.GONE);
		centerLine.setText(powerHint ? R.string.retry_power_hint : iphone ? R.string.iphone_lost_sub : R.string.lost_retrying);
		boolean showDots = lost && !iphone;
		dots.setVisibility(showDots ? View.VISIBLE : View.GONE);
		// As much room on the left as the dots take on the right: the text stays centred under the title.
		lineRow.setPaddingRelative(showDots ? style.px(DOTS_WIDTH) : 0, 0, 0, 0);
		tip.setVisibility(lost && flow.lostTip() ? View.VISIBLE : View.GONE);
		List<TvFlow.Action> actions = flow.buttons(SystemClock.uptimeMillis());
		fillCenterButton(centerPrimary, actions.size() > 0 ? actions.get(0) : null);
		fillCenterButton(centerSecondary, actions.size() > 1 ? actions.get(1) : null);
		centerPrimary.setNextFocusRightId(actions.size() > 1 ? centerSecondary.getId() : centerPrimary.getId());
		centerSecondary.setNextFocusLeftId(centerPrimary.getId());
	}

	private static void fillCenterButton(LinearLayout button, TvFlow.Action action) {
		button.setVisibility(action != null ? View.VISIBLE : View.GONE);
		button.setTag(action);
		if (action != null) {
			((TextView) button.findViewWithTag("label")).setText(buttonLabel(action));
		}
	}

	private static int buttonLabel(TvFlow.Action action) {
		switch (action) {
			case NETWORK_SETTINGS:
				return R.string.no_network_action;
			case OPEN_MENU:
				return R.string.settings;
			case GO_HOME:
				return R.string.ok;
			default:
				return R.string.try_again;  // RETRY_START, RETRY_PICTURE
		}
	}

	/** The code on home: tells TvLink (poll fast meanwhile) and keeps the TV awake. */
	private void refreshPairState(TvFlow.Screen screen, long now) {
		boolean code = screen == TvFlow.Screen.HOME && pairKnown && !paired && !qrShown.isEmpty()
				&& now >= greetingUntil;
		if (code && !codeShown) {
			codeAwakeUntil = now + CODE_AWAKE_MS;
		}
		codeShown = code;
		if (link != null) {
			link.setCodeShown(code);
		}
	}

	/** Awake while anything but home shows, and while a code waits to be typed; otherwise the TV's screensaver. */
	private void refreshKeepOn() {
		long now = SystemClock.uptimeMillis();
		boolean on = flow.keepsAwake(now) || (codeShown && now < codeAwakeUntil);
		if (on == screenKeptOn) {
			return;
		}
		screenKeptOn = on;
		if (on) {
			getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
		} else {
			getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
		}
	}

	private void refreshStatsVisibility() {
		stats.setVisibility(details && shown == TvFlow.Screen.PLAYING ? View.VISIBLE : View.GONE);
	}

	private final Runnable dotsTick = new Runnable() {
		@Override
		public void run() {
			if (shown != TvFlow.Screen.LOST) {
				return;
			}
			dotsStep = (dotsStep + 1) % 3;
			for (int i = 0; i < 3; i++) {
				int distance = (i - dotsStep + 3) % 3;
				dots.getChildAt(i).setAlpha(distance == 0 ? 1f : distance == 1 ? 0.25f : 0.5f);
			}
			ui.postDelayed(this, DOTS_EVERY_MS);
		}
	};

	private final Runnable tick = new Runnable() {
		@Override
		public void run() {
			long now = SystemClock.uptimeMillis();
			TvFlow.Timeout timeout = flow.tick(now);
			if (timeout == TvFlow.Timeout.NO_PICTURE) {
				Log.w(TAG, "no picture " + TvFlow.CONNECTING_FOR_MS + " ms after the stream started: holding it");
				holdPicture();
			} else if (timeout == TvFlow.Timeout.NO_PICTURE_DONE) {
				arbiter.drop();
			}
			int rendered;
			double lag;
			synchronized (statsLock) {
				rendered = renderedSinceTick;
				renderedSinceTick = 0;
				lag = lagMsAverage;
			}
			double seconds = Math.max(0.001, (now - lastTick) / 1000.0);
			lastTick = now;
			logSync(now, lag);
			if (stats.getVisibility() == View.VISIBLE) {
				stats.setText(statsText(rendered / seconds, lag));
			}
			if (now - networkCheckedAt >= NETWORK_EVERY_MS && shown != TvFlow.Screen.PLAYING) {
				refreshNetwork();
			}
			if (timeout != TvFlow.Timeout.NONE || flow.screen(now) != shown || shown == TvFlow.Screen.HOME) {
				render();  // home also follows the greeting, "no internet" and the code's awake time
			} else {
				refreshKeepOn();
			}
			ui.postDelayed(this, TICK_MS);
		}
	};

	/** The technical details overlay (About, Advanced): one fact per line, empty lines left out. */
	private String statsText(double fps, double lag) {
		StringBuilder text = new StringBuilder(getString(R.string.stats_picture, streamWidth, streamHeight, fps));
		if (iphoneSource) {
			statsLine(text, getString(R.string.stats_decoder, ms(decoder.latencyMs())));
			statsLine(text, getString(R.string.stats_audio, ms(audio.lagMs())));
			statsLine(text, getString(R.string.stats_iphone, mirror.describe()));
		} else {
			StreamReceiver current = receiver;
			if (current == null) {
				return "";
			}
			long[] counters = current.counters();
			statsLine(text, getString(R.string.stats_lag, ms(lag)));
			statsLine(text, getString(R.string.stats_round_trip, current.rttMs()));
			statsLine(text, getString(R.string.stats_frames, counters[0], counters[1], counters[2] / 1e6));
		}
		statsLine(text, decoder.describe());
		return text.toString();
	}

	private static void statsLine(StringBuilder text, String line) {
		if (line != null && !line.trim().isEmpty()) {
			text.append('\n').append(line);
		}
	}

	private String ms(double value) {
		return value < 0 ? "-" : getString(R.string.stats_ms, value);
	}

	/**
	 * Every SYNC_LOG_MS while a phone stream shows: video and audio lag on the phone's clock and
	 * their difference (positive: the sound is late). ITU-R BT.1359 puts detectability at sound
	 * 45 ms early or 125 ms late.
	 */
	private void logSync(long now, double videoLag) {
		double audioLag = audio.lagMs();
		if (shown != TvFlow.Screen.PLAYING || iphoneSource || audio.playingIphone() || videoLag < 0 || audioLag < 0
				|| now - syncLoggedAt < SYNC_LOG_MS) {
			return;
		}
		syncLoggedAt = now;
		Log.i(TAG, String.format(Locale.ROOT, "av video_lag_ms=%.0f audio_lag_ms=%.0f audio_minus_video_ms=%.0f",
				videoLag, audioLag, audioLag - videoLag));
	}

	// --- network ---------------------------------------------------------------------

	/** On a network or not (no IPv4 address = not), and whether the Wi-Fi signal is weak. */
	@SuppressWarnings("deprecation")  // WifiManager.getConnectionInfo: the signal needs no location permission
	private void refreshNetwork() {
		networkCheckedAt = SystemClock.uptimeMillis();
		Network network = connectivity != null ? connectivity.getActiveNetwork() : null;
		NetworkCapabilities caps = network != null ? connectivity.getNetworkCapabilities(network) : null;
		boolean weak = false;
		if (caps == null || ipv4(network).isEmpty()) {
			onNetwork = false;
		} else {
			onNetwork = true;
			if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) {
				WifiManager wifi = getApplicationContext().getSystemService(WifiManager.class);
				WifiInfo info = wifi != null ? wifi.getConnectionInfo() : null;
				int rssi = info != null ? info.getRssi() : 0;
				weak = info != null && rssi > -127 && rssi < WEAK_RSSI;
			}
		}
		weakSignal = weak;
		flow.network(onNetwork, networkCheckedAt);
		render();
	}

	private String ipv4(Network network) {
		LinkProperties properties = connectivity.getLinkProperties(network);
		if (properties == null) {
			return "";
		}
		for (LinkAddress address : properties.getLinkAddresses()) {
			if (address.getAddress() instanceof Inet4Address) {
				return address.getAddress().getHostAddress();
			}
		}
		return "";
	}

	/** The name the TV owner gave it (Settings → Device name), else its model. */
	private String deviceName() {
		String name = Settings.Global.getString(getContentResolver(), "device_name");
		if (name == null || name.trim().isEmpty()) {
			name = Build.MODEL;
		}
		return name.trim();
	}

	private String versionName() {
		try {
			return getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
		} catch (Exception error) {
			return "";
		}
	}

	// --- helpers ---------------------------------------------------------------------

	private void startDecoder() {
		if (!surfaceReady || streamWidth == 0 || pictureHeld) {
			return;
		}
		try {
			decoder.start(video.getHolder().getSurface(), streamMime, streamWidth, streamHeight, lowLatency);
			if (iphoneSource) {
				primeIphoneDecoder();
			} else if (receiver != null) {
				receiver.requestKeyFrame();
			}
		} catch (Exception error) {
			Log.w(TAG, "decoder could not start", error);
			flow.decoderFailed(SystemClock.uptimeMillis());
			holdPicture();
			render();
		}
	}

	/** The picture as large as the screen allows in its own shape. */
	private void fitVideo() {
		int width = root.getWidth();
		int height = root.getHeight();
		if (width == 0 || height == 0 || streamWidth == 0 || streamHeight == 0) {
			return;
		}
		float aspect = (float) streamWidth / streamHeight;
		int fittedWidth = width;
		int fittedHeight = Math.round(width / aspect);
		if (fittedHeight > height) {
			fittedHeight = height;
			fittedWidth = Math.round(height * aspect);
		}
		FrameLayout.LayoutParams place = (FrameLayout.LayoutParams) video.getLayoutParams();
		place.width = fittedWidth;
		place.height = fittedHeight;
		video.setLayoutParams(place);
	}
}
