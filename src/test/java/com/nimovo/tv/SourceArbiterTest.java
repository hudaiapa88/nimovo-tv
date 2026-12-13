// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 Apadev
package com.nimovo.tv;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

public class SourceArbiterTest {
	private final List<SourceArbiter.Source> released = new ArrayList<>();
	private final SourceArbiter arbiter = new SourceArbiter(released::add);

	@Test
	public void firstSourceTakesTheScreenWithoutReleasingAnything() {
		arbiter.claim(SourceArbiter.Source.PHONE);
		assertEquals(SourceArbiter.Source.PHONE, arbiter.current());
		assertTrue(released.isEmpty());
	}

	@Test
	public void newestSourceWinsAndThePreviousOneIsReleased() {
		arbiter.claim(SourceArbiter.Source.PHONE);
		arbiter.claim(SourceArbiter.Source.IPHONE);
		assertEquals(SourceArbiter.Source.IPHONE, arbiter.current());
		assertEquals(List.of(SourceArbiter.Source.PHONE), released);
		arbiter.claim(SourceArbiter.Source.PHONE);
		assertEquals(List.of(SourceArbiter.Source.PHONE, SourceArbiter.Source.IPHONE), released);
	}

	@Test
	public void sameSourceAgainIsNotReleased() {
		// a new phone replacing the old one is StreamReceiver's business; an iPhone rotating restarts itself
		arbiter.claim(SourceArbiter.Source.IPHONE);
		arbiter.claim(SourceArbiter.Source.IPHONE);
		assertTrue(released.isEmpty());
	}

	@Test
	public void lateEndOfAReleasedSourceIsIgnored() {
		arbiter.claim(SourceArbiter.Source.PHONE);
		arbiter.claim(SourceArbiter.Source.IPHONE);
		assertFalse(arbiter.ended(SourceArbiter.Source.PHONE));
		assertEquals(SourceArbiter.Source.IPHONE, arbiter.current());
	}

	@Test
	public void endOfTheOwnerFreesTheScreen() {
		arbiter.claim(SourceArbiter.Source.IPHONE);
		assertTrue(arbiter.ended(SourceArbiter.Source.IPHONE));
		assertEquals(SourceArbiter.Source.NONE, arbiter.current());
		assertFalse(arbiter.ended(SourceArbiter.Source.IPHONE));
		assertFalse(arbiter.ended(SourceArbiter.Source.NONE));
	}

	@Test
	public void dropReleasesTheOwnerOnce() {
		arbiter.claim(SourceArbiter.Source.PHONE);
		assertEquals(SourceArbiter.Source.PHONE, arbiter.drop());
		assertEquals(SourceArbiter.Source.NONE, arbiter.drop());
		assertEquals(List.of(SourceArbiter.Source.PHONE), released);
		assertFalse("a dropped source's own end comes late", arbiter.ended(SourceArbiter.Source.PHONE));
	}

	@Test
	public void resetForgetsWithoutReleasing() {
		arbiter.claim(SourceArbiter.Source.IPHONE);
		arbiter.reset();
		assertEquals(SourceArbiter.Source.NONE, arbiter.current());
		assertTrue(released.isEmpty());
	}
}
