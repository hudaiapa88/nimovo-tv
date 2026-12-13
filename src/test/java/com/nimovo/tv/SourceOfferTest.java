// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 Apadev
package com.nimovo.tv;

import static org.junit.Assert.assertTrue;

import org.junit.Assume;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

/** A build that bundles the GPL :mirror module shows where its source is (About's source QR). */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class SourceOfferTest {
	@Test
	public void mirrorBuildsOfferTheSource() {
		boolean mirrorBundled;
		try {
			Class.forName("com.nimovo.tv.UxIphoneMirror");  // the :mirror side, in every build
			mirrorBundled = true;
		} catch (ClassNotFoundException absent) {
			mirrorBundled = false;
		}
		Assume.assumeTrue("this build carries no GPL module", mirrorBundled);
		String url = RuntimeEnvironment.getApplication().getString(R.string.about_source_url);
		assertTrue("about_source_url is empty in a build with :mirror", url.startsWith("https://"));
	}
}
