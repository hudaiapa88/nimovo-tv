// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 Apadev
package com.nimovo.tv;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

/** The licence viewer joins hard-wrapped paragraph lines and keeps everything else. */
public class ReflowTest {
	private static final String LONG = "This program is free software: you can redistribute it and/or modify";

	@Test
	public void joinsALongLineWithTheNextWord() {
		assertEquals(LONG + " it under the terms", AboutScreen.reflow(LONG + "\nit under the terms"));
	}

	@Test
	public void keepsBlankLinesShortLinesAndLists() {
		assertEquals(LONG + "\n\nNext", AboutScreen.reflow(LONG + "\n\nNext"));
		assertEquals("Copyright (c) 2026\nApadev", AboutScreen.reflow("Copyright (c) 2026\nApadev"));
		assertEquals(LONG + "\n  indented", AboutScreen.reflow(LONG + "\n  indented"));
		assertEquals(LONG + "\n- item", AboutScreen.reflow(LONG + "\n- item"));
		assertEquals(LONG + "\n1. item", AboutScreen.reflow(LONG + "\n1. item"));
	}
}
