# Local UxPlay patches

<!-- SPDX-License-Identifier: GPL-3.0-or-later -->

Target: UxPlay `6bcf38ee941127c4985ca77e8c91f4a33a9efe62` (master, 2026-12-12; pinned in
`../third_party/VERSIONS`).

`src/main/cpp/CMakeLists.txt` copies the touched files (`httpd.c`, `raop.c`, `raop_rtp.c`,
`raop_rtp_mirror.c`, and the header `raop_handlers.h` that `raop.c` includes) into the build directory and applies these patches there in name order,
so the `third_party/UxPlay` checkout stays pristine. A patch that no longer applies stops the
configure step with its name.

| Patch | Origin | What it does | Drop when |
|---|---|---|---|
| `0001-poll-instead-of-select.patch` | CastBay `airplay/patches/uxplay-high-fd-poll.patch` (target e3599e8), poll hunks only; the HLS-language hunk in `airplay_video.c` is left out (no HLS here). Re-merged by hand onto 6bcf38e: upstream's dead-connection timeout in `httpd_thread` is kept, and `raop_rtp.c` keeps upstream's `recvfrom` path. | `select()`/`FD_SET` → `poll()` in the HTTP listener, the RAOP RTP thread and the mirror thread. Android hands out descriptors above `FD_SETSIZE` (1024) and `FD_SET` on them aborts the process. | upstream merges FDH2/UxPlay#653 |
| `0002-httpd-stop-wakeup.patch` | CastBay `airplay/src/main/cpp/httpd-stop-wakeup.patch`; needs 0001. | An `eventfd` in the listener's poll set, written on stop, so stopping does not wait for the poll timeout (~1 s). | upstream merges #644 |
| `0003-keep-session-on-ble-probe.patch` | jqssun/android-airplay-server `patches/UxPlay/0007` (a46cca0), applies unchanged. | With takeover ("nohold") on, an iPhone's Bluetooth LE discovery probe no longer drops the session being mirrored. | upstream handles BLE probes under nohold |
| `0004-pin-access-requires-verified-pairing.patch` | Ours (2026-12-13, review finding); `raop.c` + `raop_handlers.h` only, no pairing or FairPlay crypto touched. To be reported upstream (FDH2/UxPlay issue: "-pin: legacy pair-setup, a repeated pair-verify or no pairing at all skips check_register"). | With a PIN set (`use_pin`): plain `POST /pair-setup` gets 403; pair-verify checks the sender's key on every attempt unless this connection just finished `pair-setup-pin` (a refused attempt left the session in `STATUS_HANDSHAKE`, so a second attempt skipped the check); `SETUP` gets 403 unless pair-verify on this connection finished after passing that check (otherwise a sender that skips pairing is set up in legacy mode). Test: `src/androidTest/.../MirrorPinAccessTest.java`. | upstream closes the same holes |

Reviewed and **not** taken:
- jqssun `0005` (signal video reset on an abandoned HLS play connection): HLS / AirPlay video only, which this receiver does not offer (feature bits 0 and 4 off); it also changes `raop.h`'s `reset_type_t`.
- jqssun `0008` (PIN pairing proof length): fixed upstream in 3af5c23.

To move the UxPlay pin: fetch the new commit, rebuild each patch on it (`git cherry-pick` of the
patch commits, resolve, `git diff`), update this table and `VERSIONS`, then build and run the
reconnect test (20 connects in a row, UxPlay #647).

Never patch `lib/playfair/`, `lib/fairplay_v2/` or `lib/fairplay_playfair.c`: they are used as
upstream ships them.
