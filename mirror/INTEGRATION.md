<!-- SPDX-License-Identifier: GPL-3.0-or-later -->
# How `:mirror` is wired into Nimovo TV (ADR-062)

A record of how the app (`src/`) uses the `:mirror` module so an iPhone can mirror its screen to
Nimovo TV. All steps below are done and in this repository: the native receiver, its glue and the
Java layer in `mirror/src/main/java/com/nimovo/tv/mirror/`; the app side in
`src/debug/java/com/nimovo/tv/UxIphoneMirror.java` and `IphoneMirrors.java` (the stand-in for
release builds is `src/release/java/com/nimovo/tv/IphoneMirrors.java`), the `IphoneMirror`
interface, `SourceArbiter`, the `MainActivity`, `VideoDecoder` and `AudioPlayer` changes, and the
`iphone_*` strings in `src/main/res/values*/strings.xml`. Read it when changing the integration.

Rules that hold throughout:

- **No protocol trademark in anything a person sees.** No "AirPlay", "Apple TV" or Apple logos
  in strings, the app name or store text. Say "iPhone ekran yansıtma" / "iPhone screen
  mirroring". The protocol `model` string stays inside the TXT records only.
- **Java only**, with tabs as in the existing app files. New files get
  `// SPDX-License-Identifier: GPL-3.0-or-later` and `// Copyright (c) 2026 Apadev`.
- **Player text = string resources**, in both `values/strings.xml` (en) and
  `values-tr/strings.xml` (tr).
- **Minimal UI:** add one quiet hint line, the PIN screen and two menu items. No popups.
- **Phase 1 is foreground only**, from `onStart` to `onStop`. No service, no boot receiver.
- **Debug builds only.** `../build.gradle` has `debugImplementation project(':mirror')`
  so the Play Store release never carries the mirroring code (NOTICE); `:mirror` builds no
  release variant at all. Only `src/debug` names `com.nimovo.tv.mirror` classes: code in
  `src/main` that used them would make `bundleRelease` stop compiling, and
  `checkReleaseHasNoMirror` fails a release that carries any of it.

## 0. What `:mirror` gives the app

| Class | Use from the app |
|---|---|
| `MirrorReceiver` | `available()`, `start(Config)`, `stop()`, `disconnect()`, `reannounce()`, `latestKeyFrame()`, `latestVideoConfig()`, `forgetPairedSenders()`, `describe()`, `advertisedName()`; `Listener` (below) |
| `MirrorReceiver.Config` | `.name(tvName)`, `.access(MirrorNative.ACCESS_PIN \| ACCESS_OPEN)`, `.allowTakeover(false)`, `.forceOwnResponder(bool)`, `.profile(MirrorProfile)` |
| `MirrorProfile` | `detect(context, allowUhd)`: **blocking, run it off the main thread**. Fields `hevc`, `width`, `height`, `maxFps` |
| `DecoderQuirks` | `blacklisted(name, sdk, emulator)`, `lowLatencyKeys(name, sdk, tryNum, standardLowLatency)`, `adaptivePlaybackOk(name)`, `MAX_TRIES` |
| `MirrorAudio` | `audioSpecificConfig(ct)`, `supported(ct)`, `toGain(db)`, `SAMPLE_RATE`, `CHANNELS` |
| `MirrorClock` | `lateUs(ptsUs, arrivalUs)`, `reset()`: lateness on the sender's clock |
| `MirrorNative` | constants only: `ACCESS_*`, `FLAG_KEY/CONFIG/HEVC`, `AUDIO_CT_*` |

`MirrorReceiver.Listener` threads:

- **Main thread:**
  - `onMirrorStarted(w, h, hevc)`
  - `onMirrorEnded(lost)`
  - `onPinRequested(pin)` / `onPinDone()`
  - `onSenderRefused()`
  - `onMirrorPaused(paused)`
  - `onMirrorVolume(gain)`
  - `onAdvertised(own)` / `onReceiverFailed(reason)`
- **Protocol threads (hot path):**
  - `onMirrorFrame(ByteBuffer, size, configSize, ptsUs, flags)`
  - `onMirrorAudioStarted(ct, asc)`
  - `onMirrorAudio(ByteBuffer, size, ptsUs)`
  - `onMirrorAudioFlush()`

  Copy the data into a MediaCodec input buffer before returning. The ByteBuffer is reused. Never
  call `MirrorReceiver` from these threads.

`disconnect()` and `stop()` are **not** reported back through `onMirrorEnded`. The caller already
knows, and resets its own state and hides any PIN it showed.

The library's manifest adds `INTERNET`, `ACCESS_NETWORK_STATE`, `ACCESS_WIFI_STATE` and
`CHANGE_WIFI_MULTICAST_STATE` to the merged manifest. **The app manifest needs no change.**
Check `app/build/intermediates/merged_manifests/...` after the build.

## 1. New file `SourceArbiter.java` (package `com.nimovo.tv`)

**Rule: the newest source wins**, the same as today's "a new valid HELLO always wins".

- `GAME`: a phone running a Nimovo game, through `StreamReceiver`.
- `WEB`: the browser over WebSocket, also through `StreamReceiver`.
- `IPHONE`: `MirrorReceiver`.

The activity asks the arbiter before it starts the decoder for a source. The arbiter tells the
previous source to stop.

```java
// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 Apadev
package com.nimovo.tv;

/** Which source owns the screen; the newest wins. Main thread only. */
final class SourceArbiter {
	enum Source { NONE, PHONE, IPHONE }   // PHONE = StreamReceiver (game app or web page)

	interface Owner {
		/** Stop showing `old` (decoder + audio) and tell it to go: BYE for a phone, disconnect() for an iPhone. */
		void release(Source old);
	}

	private final Owner owner;
	private Source current = Source.NONE;

	SourceArbiter(Owner owner) { this.owner = owner; }

	Source current() { return current; }

	/** `next` started a stream: it takes the screen; the previous one is released first. */
	void claim(Source next) {
		if (current != Source.NONE && current != next) owner.release(current);
		current = next;
	}

	/** `source` ended by itself; true if it owned the screen (the caller then shows WAITING/LOST). */
	boolean ended(Source source) {
		if (current != source) return false;   // a released source's late end: ignore
		current = Source.NONE;
		return true;
	}
}
```

**`StreamReceiver` needs one new method:** `void dropClient()`. It sends `BYE`, closes the current
phone/web client and **keeps listening**. Today only `stop()` exists, and it also closes the server.
`release(PHONE)` calls `receiver.dropClient()`, and `release(IPHONE)` calls `mirror.disconnect()`.
In both cases it then calls `decoder.stop(); audio.stop();`.

## 2. `MainActivity` changes

### 2.1 Fields and preferences
```java
private MirrorReceiver mirror;
private SourceArbiter arbiter;
private WifiManager.MulticastLock multicastLock;
private volatile boolean iphoneSource;        // the decoder/audio are fed by the iPhone
private boolean iphoneEnabled;                // PREF_IPHONE, default true
private int iphoneAccess;                     // PREF_IPHONE_ACCESS, default MirrorNative.ACCESS_PIN
private boolean ownMdns;                      // hidden discovery mode (see 2.9)
private String streamMime = MediaFormat.MIMETYPE_VIDEO_AVC;
private View pinScreen; private TextView pinDigits;
private static final String PREF_IPHONE = "iphone_mirroring";
private static final String PREF_IPHONE_ACCESS = "iphone_access";
private static final String PREF_OWN_MDNS = "iphone_own_mdns";
/** iOS does not reconnect by itself: an iPhone that vanished is waited for briefly. */
private static final long IPHONE_LOST_FOR_MS = 10_000;
```
In `onCreate`, read the three preferences, then create `mirror = new MirrorReceiver(this, mirrorEvents)`
and `arbiter = new SourceArbiter(this::releaseSource)`.

### 2.2 Lifecycle
- **`onStart`, after `receiver.start()`:**
  - Acquire the multicast lock:
    `multicastLock = getSystemService(WifiManager.class).createMulticastLock("NimovoTv-mDNS")`,
    then `setReferenceCounted(false)` and `acquire()`. Wrap it in try/catch.
  - If `iphoneEnabled && MirrorReceiver.available()`, start the mirror receiver off the main thread:
    ```java
    new Thread(() -> {
        MirrorProfile profile = MirrorProfile.detect(this, false);   // H.265 probe + display (blocking)
        ui.post(() -> {
            if (!isStarted) return;                                  // onStop came first
            mirror.start(new MirrorReceiver.Config().name("Nimovo TV " + tvName)
                    .access(iphoneAccess).forceOwnResponder(ownMdns).profile(profile));
        });
    }, "NimovoTv-mirror-start").start();
    ```
    Use the same display name as `_nimovo._tcp` (`"Nimovo TV " + tvName`); the receiver cleans it.
    Keep an `isStarted` flag that is set in `onStart` and cleared in `onStop`.
- **`onStop`, before `receiver.stop()`:**
  - Call `mirror.stop()`.
  - Release `multicastLock`.
  - Set `iphoneSource = false` and reset the arbiter.
  - Hide the PIN screen.
- **`watchNetwork().onAvailable`:** next to `receiver.reannounce()`, add `mirror.reannounce()`. All
  three services (`_nimovo`, `_airplay`, `_raop`) are then announced again.

### 2.3 Routing the existing stream through the arbiter
- **`onStreamStarted` (UI post):**
  - Call `arbiter.claim(Source.PHONE)`.
  - Set `iphoneSource = false` and `streamMime = AVC`.
  - Keep the rest of the existing code.
- **`onStreamEnded`:** only act if `arbiter.ended(Source.PHONE)`. Otherwise an iPhone took over and
  the phone's late end must not blank it.
- **`onFrame`/`onAudio`:** return at once when `iphoneSource` is true.
- **Keyframe requests:** the current calls are `receiver.requestKeyFrame()` at lines 636 and 964
  and `current.requestKeyFrame()` at line 682. Route them through `requestKeyFrame()`:
  ```java
  private void requestKeyFrame() {
      if (iphoneSource) { recoverIphoneDecoder(); } else if (receiver != null) { receiver.requestKeyFrame(); }
  }
  ```

### 2.4 `MirrorReceiver.Listener` in the activity
```java
private final MirrorReceiver.Listener mirrorEvents = new MirrorReceiver.Listener() {
	@Override public void onMirrorStarted(int w, int h, boolean hevc) {      // main
		arbiter.claim(SourceArbiter.Source.IPHONE);
		iphoneSource = true;
		hidePin();
		streamMime = hevc ? MediaFormat.MIMETYPE_VIDEO_HEVC : MediaFormat.MIMETYPE_VIDEO_AVC;
		streamWidth = w; streamHeight = h; showing = false;
		setPhase(Phase.CONNECTING);
		fitVideo();
		startDecoder();                       // primes with mirror.latestKeyFrame(), see 3.5
	}
	@Override public void onMirrorFrame(ByteBuffer data, int size, int configSize, long ptsUs, int flags) {
		if (!iphoneSource) return;
		if (!decoder.submit(data, size, ptsUs, flags)) recoverIphoneDecoder();
	}
	@Override public void onMirrorAudioStarted(int ct, byte[] asc) { audio.startAac(ct, asc); }
	@Override public void onMirrorAudio(ByteBuffer data, int size, long ptsUs) { if (iphoneSource) audio.onAac(data, size, ptsUs); }
	@Override public void onMirrorAudioFlush() { audio.flush(); }
	@Override public void onMirrorVolume(float gain) { audio.setGain(gain); }
	@Override public void onMirrorPaused(boolean paused) { /* keep the last frame; nothing to show */ }
	@Override public void onMirrorEnded(boolean lost) {                       // main
		if (!arbiter.ended(SourceArbiter.Source.IPHONE)) return;
		iphoneSource = false;
		audio.stop();
		decoder.stop();
		streamWidth = 0; showing = false;
		setPhase(lost ? Phase.LOST : Phase.WAITING);
	}
	@Override public void onPinRequested(String pin) { showPin(pin); }
	@Override public void onPinDone() { hidePin(); }
	@Override public void onReceiverFailed(String reason) { Log.w(TAG, "iPhone mirroring not discoverable: " + reason); }
};
```
`releaseSource(Source old)` is the arbiter's owner. For `PHONE` it calls `receiver.dropClient()`;
for `IPHONE` it calls `mirror.disconnect()`, `hidePin()` and sets `iphoneSource = false`. In both
cases it then calls `decoder.stop(); audio.stop();`.

### 2.5 Phases
- **LOST:** the timeout is `IPHONE_LOST_FOR_MS` (10 s) when the lost source was the iPhone, and
  `LOST_FOR_MS` (120 s) otherwise.
  - Store `lostWasIphone` in `onMirrorEnded`.
  - Use it in `dotsTick`: `long limit = lostWasIphone ? IPHONE_LOST_FOR_MS : LOST_FOR_MS;`.
  - In LOST for an iPhone, set the subtitle to the new `R.string.iphone_lost_sub`. The phone text
    "comes back by itself once the game reconnects" is wrong for an iPhone.
- **CONNECTING / SHOWING:** unchanged. `onRendered` moves to SHOWING.
- **`refreshKeepOn`:** unchanged, because any phase other than WAITING keeps the screen on. The PIN
  screen also keeps it on: add `|| pinShown`.

### 2.6 Remote keys and menu
- **OK / Play-Pause while SHOWING an iPhone:** do nothing, or open the menu. Never send
  `REMOTE pause_toggle`. In `onKeyDown`:
  `if (phase == Phase.SHOWING && !iphoneSource) sendPauseToggle(); else openMenu();`
- **Back during the PIN screen:** hide the PIN and call `mirror.disconnect()`.
- **`menuPause`:** visible only when `phase == SHOWING && !iphoneSource` (in `refreshMenu`).
- **Two new menu items**, added after `menuDetails` in `buildMenu`:
  - `menuIphone`: "iPhone ekran yansıtma: Açık/Kapalı".
    - Toggles `iphoneEnabled` and saves the preference.
    - When turned off: `mirror.stop()`. If `iphoneSource`, also run the same code as
      `onMirrorEnded(false)`.
    - When turned on: run the onStart start block from 2.2.
  - `menuIphoneAccess`: "iPhone erişimi: İlk bağlantıda PIN / Herkes".
    - Cycles `iphoneAccess` between `ACCESS_PIN` and `ACCESS_OPEN` and saves the preference.
    - Then `mirror.restart(new Config()...)` with the same profile; keep the last `MirrorProfile`
      in a field.
    - **Decision:** switching to "Herkes" keeps the remembered pairings. Forgetting them is
      `mirror.forgetPairedSenders()`. Wire it to a menu item only if the owner asks: the design
      says two items.
  - Hide both items when `!MirrorReceiver.available()`.

### 2.7 PIN screen
- **Layout:** a full-screen `FrameLayout`, added to `root` above `idle` and below `menu`. It holds:
  - the backdrop;
  - a title, `R.string.iphone_pin_title`, 30 sp;
  - the 4 digits, 120 sp, `sans-serif-light`, spaced letter by letter;
  - the TV name, muted, 20 sp.
- `showPin(pin)` sets the digits, makes the screen visible and keeps the screen on.
- `hidePin()` hides it.
- No timer is needed: `onPinDone` always follows, either on pairing (`onMirrorStarted`) or when the
  sender gives up (session end).

### 2.8 Waiting hint
- One quiet line under the subtitle in WAITING, only when `mirror.isRunning()`:
  `getString(R.string.iphone_hint, mirror.advertisedName())`.
- Use a new `TextView iphoneHint`, 16 sp, `FAINT`, `GONE` unless WAITING and running.
- Do not show it while a pairing code is on screen (`codeShown`). That screen has one instruction
  already.

### 2.9 Hidden discovery mode
Some TV boxes misbehave with NsdManager without failing (jq #101: Android 14 sends replies over
1500 bytes). For them, a launch extra turns on the own responder:
```
adb shell am start -n com.nimovo.tv/.MainActivity --ez own_mdns true    # false to turn it off
```
In `onCreate`/`onNewIntent`, if the intent has `own_mdns`, store it in `PREF_OWN_MDNS` and restart
the receiver. This needs no UI.

### 2.10 Stats overlay
- When `iphoneSource`, replace the phone line
  `"lag (drawn on phone -> shown) …\nround trip …\nframes … lost …"` with:
  - `decoder latency %.0f ms`: input queued → output released, measured in `VideoDecoder` (3.6);
  - `iPhone · ` + `mirror.describe()`.
- The phone-clock lag shows "–".
- In `onRendered`, do not use `receiver.toPhoneUs` for an iPhone. `ptsUs` is on the iPhone's clock.

## 3. `VideoDecoder` changes

### 3.1 MIME and decoder choice
```java
synchronized void start(Surface surface, String mime, int width, int height, boolean lowLatency) throws Exception
```
- `mime` is `video/avc` or `video/hevc`. The old 4-argument overload calls it with AVC.
- Pick the decoder by name:
  - take the first entry of `new MediaCodecList(REGULAR_CODECS)` that is not an encoder, supports
    `mime`, is not an alias (API 29+) and is not
    `DecoderQuirks.blacklisted(name, SDK_INT, isEmulator)`;
  - with API 29+, prefer `isHardwareAccelerated()`;
  - fall back to `createDecoderByType`.
  - `isEmulator` is `Build.HARDWARE.equals("ranchu") || Build.HARDWARE.equals("cheets")`.

### 3.2 Retry configure without the risky keys (CastBay #356, Rockchip)
```java
boolean standard = SDK_INT >= 30 && caps.isFeatureSupported(FEATURE_LowLatency);
for (int tryNum = 0; ; tryNum++) {
	codec = MediaCodec.createByCodecName(name);
	MediaFormat format = MediaFormat.createVideoFormat(mime, width, height);
	if (lowLatency) for (Map.Entry<String, Integer> e : DecoderQuirks.lowLatencyKeys(name, SDK_INT, tryNum, standard).entrySet())
		format.setInteger(e.getKey(), e.getValue());
	if (DecoderQuirks.adaptivePlaybackOk(name) && caps.isFeatureSupported(FEATURE_AdaptivePlayback)) {
		format.setInteger(MediaFormat.KEY_MAX_WIDTH, Math.max(width, height));   // rotation without a new codec
		format.setInteger(MediaFormat.KEY_MAX_HEIGHT, Math.max(width, height));
	}
	try { codec.configure(format, surface, null, 0); break; }
	catch (Exception e) {
		codec.release(); codec = null;
		if (!lowLatency || tryNum >= DecoderQuirks.MAX_TRIES) throw e;
		Log.w(TAG, "configure try " + tryNum + " failed, retrying with fewer keys", e);
	}
}
codec.setVideoScalingMode(MediaCodec.VIDEO_SCALING_MODE_SCALE_TO_FIT);
```
- The existing Amlogic keys (`vendor.low-latency.enable`, `vdec-lowlatency`) are part of
  `DecoderQuirks` now. Remove the hand-written ones.
- Keep `description` showing which try succeeded.

### 3.3 ByteBuffer submit
```java
boolean submit(ByteBuffer data, int size, long ptsUs, int flags)
```
- Copy with `input.put(data)`, where `data` has limit `size`.
- Queue flags:
  - `BUFFER_FLAG_CODEC_CONFIG` only when the unit is parameter sets alone (`configSize == size`);
  - `BUFFER_FLAG_KEY_FRAME` for `MirrorNative.FLAG_KEY`;
  - otherwise 0.
- MediaCodec accepts parameter sets inline before an IDR in Annex B.
- The `byte[]` overload stays for the phone stream.

### 3.4 Output format change and crop (iPhone rotation; CastBay #432 on MTK)
In `drain()`, handle `index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED`:
```java
MediaFormat out = codec.getOutputFormat();
int w = out.containsKey("crop-right") ? out.getInteger("crop-right") - out.getInteger("crop-left") + 1 : out.getInteger(MediaFormat.KEY_WIDTH);
int h = out.containsKey("crop-bottom") ? out.getInteger("crop-bottom") - out.getInteger("crop-top") + 1 : out.getInteger(MediaFormat.KEY_HEIGHT);
codec.setVideoScalingMode(MediaCodec.VIDEO_SCALING_MODE_SCALE_TO_FIT);   // MTK forgets it
listener.onPictureSize(w, h);   // new Listener method -> activity: streamWidth/Height = w/h; ui.post(fitVideo)
```

### 3.5 Starting late: prime from the cached key frame
- iPhones send key frames rarely, and the TV cannot ask for one.
- After `start()` for the iPhone source, feed the cached key frame first:
  ```java
  MirrorReceiver.KeyFrame k = mirror.latestKeyFrame();
  if (k != null) decoder.submit(ByteBuffer.wrap(k.data), k.data.length, k.ptsUs, k.flags);
  ```
- `onMirrorStarted` is posted to the main thread, so the first IDR usually arrives before the
  decoder exists. This step is required.

### 3.6 Recovery and IDR watchdog
`recoverIphoneDecoder()` replaces "request a key frame" for the iPhone. It runs on the main
thread; post to it from the protocol thread.
- `decoder.flush()`: add `flush()`, which calls `codec.flush()` under the lock.
- Re-feed `mirror.latestKeyFrame()`.
- If no frame was rendered within 3 s of that, restart the decoder (`startDecoder()`), which primes
  again.
- Log every recovery. If recoveries pile up on a TV, compare it with the 30-minute soak test.

### 3.7 Threads and latency
- **Output:** keep `releaseOutputBuffer(i, true)`. Do not schedule a render time.
- **Thread priority:** add `Process.setThreadPriority(Process.THREAD_PRIORITY_DISPLAY)` as the
  first line of `drain()`.
  - Do the same in the activity's `onMirrorFrame` path, once per protocol thread, through a
    `ThreadLocal<Boolean>`.
- **Decoder latency for the stats overlay:**
  - Keep a small ring of `ptsUs → System.nanoTime()` at queue time.
  - On release, look up `info.presentationTimeUs`.
  - Keep a moving average, the same way as `lagMsAverage`.

## 4. `AudioPlayer` changes (AAC-ELD / AAC-LC for the iPhone)

- **`void startAac(int ct, byte[] asc)`:** it runs on a protocol thread, inside `lock`.
  - Stop whatever plays, then create the decoder:
    `MediaFormat.createAudioFormat(MIMETYPE_AUDIO_AAC, MirrorAudio.SAMPLE_RATE, MirrorAudio.CHANNELS)`.
  - Format keys:
    - `KEY_IS_ADTS` = 0;
    - `KEY_AAC_PROFILE` = `ct == AUDIO_CT_AAC_ELD ? AACObjectELD : AACObjectLC`;
    - `csd-0` = `ByteBuffer.wrap(asc)`;
    - `KEY_PRIORITY` = 0.
  - Build a track with **`USAGE_MEDIA` / `CONTENT_TYPE_MOVIE`** at 44100 Hz, stereo, 16-bit, with
    `PERFORMANCE_MODE_LOW_LATENCY`. The game path keeps `USAGE_GAME`, so `buildTrack` takes
    `(rate, usage, contentType)`.
  - Reuse `drainOutput()`. Make `RATE` a field: 48000 for Opus, 44100 for AAC.
- **`void onAac(ByteBuffer data, int size, long ptsUs)`:**
  - Drop the packet when `mirrorClock.lateUs(ptsUs, elapsedRealtimeNanos()/1000) > MAX_LATE_US`
    (150 ms), as the phone path does with `StreamReceiver.toPhoneUs`.
  - Otherwise `input.put(data)` and queue it.
  - Keep `MAX_QUEUED_MS = 120`.
- **`void flush()`:** `decoder.flush()`, `track.pause(); track.flush(); track.play()`,
  `mirrorClock.reset()`, `framesWritten = 0`.
- **`void setGain(float gain)`:** `track.setVolume(gain)`. Keep the value and apply it to new tracks.
- **Audio focus:**
  - The activity requests focus while the iPhone source plays, from the first `onMirrorAudioStarted`
    until `onMirrorEnded` or release.
  - API 26+: `AudioFocusRequest.Builder(AUDIOFOCUS_GAIN)` with the same `USAGE_MEDIA` attributes.
  - Before 26: `requestAudioFocus(null, STREAM_MUSIC, AUDIOFOCUS_GAIN)`.
  - Abandon focus when the source ends. Today nothing requests focus; the game path can stay
    without it.
- **`lagMs()` for the iPhone:** report `mirrorClock`'s lateness, the queue plus the network part.
  The overlay calls it "audio delay". `logSync` should log it only for the phone source.

## 5. Strings (both files; en first, tr second)

| Key | en | tr |
|---|---|---|
| `menu_iphone_on` | iPhone screen mirroring: on | iPhone ekran yansıtma: Açık |
| `menu_iphone_off` | iPhone screen mirroring: off | iPhone ekran yansıtma: Kapalı |
| `menu_iphone_access_pin` | iPhone access: PIN on first connection | iPhone erişimi: İlk bağlantıda PIN |
| `menu_iphone_access_open` | iPhone access: anyone | iPhone erişimi: Herkes |
| `iphone_hint` | iPhone: Control Center → Screen Mirroring → %1$s | iPhone: Denetim Merkezi → Ekran Yansıtma → %1$s |
| `iphone_pin_title` | Enter this code on your iPhone | Bu kodu iPhone\'unuza girin |
| `iphone_lost_sub` | Start Screen Mirroring again on the iPhone | iPhone\'da Ekran Yansıtma\'yı yeniden başlatın |

Grep gate before you finish:
```
grep -rniE "airplay|apple ?tv" src/main/res
```
It must print nothing.

## 6. Build, test, verify

- **Build:**
  `JAVA_HOME=<Android Studio JBR 21> ANDROID_HOME=<Android SDK> ./gradlew --no-daemon :mirror:testDebugUnitTest assembleDebug`
  from the repository root.
  - `mirror/third_party` and `mirror/prebuilt` must exist (`git -c core.autocrlf=false submodule update --init --depth 1`,
    `mirror/tools/build_openssl_docker.sh`).
- **Smoke test** on the TV or an emulator, with no iPhone needed:
  `ANDROID_SERIAL=<tv> ./gradlew :mirror:connectedDebugAndroidTest`. It starts the receiver,
  answers GET /info, announces it, then stops and restarts 5 times.
  `MirrorPinAccessTest` (same task) checks the PIN gate (patches/0004): legacy pair-setup,
  SETUP without pairing and a repeated pair-verify with an unknown key are all refused.
- **Device tests:** the functional cases, a latency measurement and a 30-minute soak on a real TV.

## 7. Known gaps to keep in mind

- **UxPlay #647 is still open:** the mirror data socket leaks when the mirror thread exits by
  itself. Test 20 connect/disconnect cycles. If file descriptors grow (`ls /proc/<pid>/fd | wc -l`),
  port the fix once upstream has one.
- **Takeover is off by default.** A second iPhone gets "busy". UxPlay decides takeover before
  pairing, so "takeover only for paired senders" would need a protocol patch.
- **ALAC (audio-only streaming) is not played.** The sender may offer it when it streams music
  without mirroring; `MirrorReceiver` logs it and drops it.
- **The H.265 self-test runs once per process.** A decoder that passes it but fails on real streams
  would show a black picture for an iOS 27 sender. After one H.265 session on that TV that never
  rendered a frame, keep a preference and from then on start with `profile.withoutHevc()`.
