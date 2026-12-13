// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 Apadev
package com.nimovo.tv;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

/** TV-02: the pairing link stays a version 3 code, so the home QR keeps at least 13 px a module at 1080. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, qualifiers = "w960dp-h540dp-land-television-xhdpi")
public class QrTest {
	/** The link TvLink gets from nimovo.store (ScreenShotsTest pairs with the same). */
	private static final String PAIR_URL = "https://nimovo.store/tv?code=123456";

	@Test
	public void pairingLinkIsVersion3WithItsQuietZone() throws Exception {
		assertEquals("29 modules + 4 quiet on each side", 37, TvStyle.qrBits(PAIR_URL).getWidth());
	}

	@Test
	public void homeQrHasThirteenPixelsAModuleAt1080() throws Exception {
		TvStyle style = new TvStyle(RuntimeEnvironment.getApplication());
		int modules = TvStyle.qrBits(PAIR_URL).getWidth();
		assertTrue(style.px(MainActivity.QR_SIZE) / modules >= 13);
		assertEquals(modules * 13, TvStyle.qr(PAIR_URL, style.px(MainActivity.QR_SIZE)).getWidth());
	}
}
