// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 Apadev
package com.nimovo.tv;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

public class LicencesTest {
	@Test
	public void everyBuildListsTheQrLibraryAndTheFonts() {
		List<Licences.Entry> base = Licences.all(Collections.emptyList());
		assertEquals(3, base.size());
		assertTrue(base.get(0).name.startsWith("ZXing"));
		assertEquals("Apache-2.0", base.get(0).licence);
	}

	@Test
	public void mirrorComponentsComeFirst() {
		List<Licences.Entry> all = Licences.all(List.of(new Licences.Entry("Nimovo TV", "GPL-3.0-or-later", "gpl-3.0.txt")));
		assertEquals("Nimovo TV", all.get(0).name);
		assertEquals("licences/gpl-3.0.txt", all.get(0).files.get(0));
	}

	@Test
	public void baseLicenceFilesShipInMainAssets() {
		for (Licences.Entry entry : Licences.base()) {
			for (String file : entry.files) {
				assertTrue(file + " is missing", new File("src/main/assets/" + file).isFile());
			}
		}
	}

	/** ADR-062: no protocol trademark in anything a person sees (strings, assets). */
	@Test
	public void noProtocolTrademarkInResourcesOrAssets() throws Exception {
		for (String dir : new String[]{"src/main/res", "src/main/assets", "src/debug/assets"}) {
			scan(new File(dir));
		}
	}

	private static void scan(File file) throws Exception {
		if (file.isDirectory()) {
			File[] children = file.listFiles();
			if (children != null) {
				for (File child : children) {
					scan(child);
				}
			}
			return;
		}
		String name = file.getName();
		if (!name.endsWith(".xml") && !name.endsWith(".txt")) {
			return;
		}
		String text = new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8).toLowerCase(Locale.ROOT);
		assertFalse(file + " names the protocol", text.contains("airplay"));
		assertFalse(file + " names the vendor's TV box", text.matches("(?s).*apple ?tv.*"));
	}
}
