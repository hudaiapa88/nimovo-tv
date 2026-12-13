// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 Apadev
package com.nimovo.tv;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * The components the About screen lists, with their licence and the asset files holding the
 * text (assets/licences/, English originals: legal text, not translated). A build without
 * iPhone screen mirroring lists only what it ships. Pure Java.
 */
final class Licences {
	static final class Entry {
		final String name;
		final String licence;
		/** Shown one after the other in the licence viewer. */
		final List<String> files;

		Entry(String name, String licence, String... files) {
			this.name = name;
			this.licence = licence;
			List<String> list = new ArrayList<>();
			for (String file : files) {
				list.add("licences/" + file);
			}
			this.files = Collections.unmodifiableList(list);
		}
	}

	private Licences() {
	}

	/** What every build ships: the QR library and the two fonts. */
	static List<Entry> base() {
		List<Entry> list = new ArrayList<>();
		list.add(new Entry("ZXing core 3.5.3", "Apache-2.0", "apache-2.0.txt"));
		list.add(new Entry("Baloo 2", "OFL-1.1", "ofl_baloo2.txt"));
		list.add(new Entry("Nunito", "OFL-1.1", "ofl_nunito.txt"));
		return list;
	}

	/** The app itself and the iPhone screen mirroring components first, then {@link #base()}. */
	static List<Entry> all(List<Entry> mirror) {
		List<Entry> list = new ArrayList<>(mirror);
		list.addAll(base());
		return Collections.unmodifiableList(list);
	}
}
