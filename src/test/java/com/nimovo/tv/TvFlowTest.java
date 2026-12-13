// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 Apadev
package com.nimovo.tv;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.List;

public class TvFlowTest {
	private static final SourceArbiter.Source PHONE = SourceArbiter.Source.PHONE;
	private static final SourceArbiter.Source IPHONE = SourceArbiter.Source.IPHONE;
	private final TvFlow flow = new TvFlow();

	@Test
	public void startsHomeAndBackLeavesTheApp() {
		assertEquals(TvFlow.Screen.HOME, flow.screen(0));
		assertEquals(TvFlow.Action.LEAVE_APP, flow.key(TvFlow.Key.BACK, 0));
		assertEquals(TvFlow.Action.OPEN_MENU, flow.key(TvFlow.Key.MENU, 0));
		assertEquals(TvFlow.Action.NONE, flow.key(TvFlow.Key.PLAY_PAUSE, 0));
		assertFalse(flow.keepsAwake(0));
		assertTrue(flow.buttons(0).isEmpty());
	}

	@Test
	public void phoneStreamConnectsThenPlaysAndOkPauses() {
		assertEquals(SourceArbiter.Source.NONE, flow.session(0));
		flow.streamStarted(PHONE, 1000);
		assertEquals(TvFlow.Screen.CONNECTING, flow.screen(1000));
		assertEquals("connecting already has its way out in the menu", PHONE, flow.session(1000));
		assertFalse("nothing to pause before the first frame", flow.playingPhone(1000));
		assertEquals(TvFlow.Action.NONE, flow.key(TvFlow.Key.OK, 1000));
		assertEquals(TvFlow.Action.OPEN_MENU, flow.key(TvFlow.Key.BACK, 1000));
		assertTrue(flow.rendered(1200));
		assertFalse("only the first frame ends CONNECTING", flow.rendered(1300));
		assertEquals(TvFlow.Screen.PLAYING, flow.screen(1300));
		assertTrue(flow.playingPhone(1300));
		assertEquals(PHONE, flow.session(1300));
		assertEquals(TvFlow.Action.PAUSE_TOGGLE, flow.key(TvFlow.Key.OK, 1300));
		assertEquals(TvFlow.Action.PAUSE_TOGGLE, flow.key(TvFlow.Key.PLAY_PAUSE, 1300));
		assertEquals(TvFlow.Action.OPEN_MENU, flow.key(TvFlow.Key.BACK, 1300));
		assertTrue(flow.keepsAwake(1300));
	}

	@Test
	public void iphoneNeverGetsThePauseCommand() {
		flow.streamStarted(IPHONE, 0);
		flow.rendered(10);
		assertEquals(IPHONE, flow.session(10));
		assertFalse(flow.playingPhone(10));
		assertEquals(TvFlow.Action.OPEN_MENU, flow.key(TvFlow.Key.OK, 10));
		assertEquals(TvFlow.Action.OPEN_MENU, flow.key(TvFlow.Key.BACK, 10));
		assertEquals(TvFlow.Action.OPEN_MENU, flow.key(TvFlow.Key.MENU, 10));
		assertEquals(TvFlow.Action.NONE, flow.key(TvFlow.Key.PLAY_PAUSE, 10));
	}

	@Test
	public void senderStoppingGoesHome() {
		flow.streamStarted(PHONE, 0);
		flow.rendered(1);
		flow.streamEnded(PHONE, false, 5);
		assertEquals(TvFlow.Screen.HOME, flow.screen(5));
		assertEquals(SourceArbiter.Source.NONE, flow.session(5));
	}

	@Test
	public void lostIsNoSessionForTheMenu() {
		flow.streamStarted(PHONE, 0);
		flow.streamEnded(PHONE, true, 10);
		assertEquals(SourceArbiter.Source.NONE, flow.session(10));
	}

	@Test
	public void lostPhoneWaitsTwoMinutesAndBackGoesHomeAtOnce() {
		flow.streamStarted(PHONE, 0);
		flow.rendered(1);
		flow.streamEnded(PHONE, true, 1000);
		assertEquals(TvFlow.Screen.LOST, flow.screen(1000));
		assertEquals(TvFlow.Action.GO_HOME, flow.key(TvFlow.Key.BACK, 1000));
		assertEquals(TvFlow.Action.OPEN_MENU, flow.key(TvFlow.Key.MENU, 1000));
		assertEquals(TvFlow.Timeout.NONE, flow.tick(1000 + TvFlow.LOST_FOR_MS - 1));
		assertEquals(TvFlow.Timeout.LOST_GAVE_UP, flow.tick(1000 + TvFlow.LOST_FOR_MS));
		assertEquals(TvFlow.Screen.HOME, flow.screen(1000 + TvFlow.LOST_FOR_MS));
	}

	@Test
	public void lostIphoneWaitsTenSeconds() {
		flow.streamStarted(IPHONE, 0);
		flow.rendered(1);
		flow.streamEnded(IPHONE, true, 100);
		assertEquals(TvFlow.IPHONE_LOST_FOR_MS, flow.lostLimit());
		assertEquals(TvFlow.Timeout.NONE, flow.tick(100 + TvFlow.IPHONE_LOST_FOR_MS - 1));
		assertEquals(TvFlow.Timeout.LOST_GAVE_UP, flow.tick(100 + TvFlow.IPHONE_LOST_FOR_MS));
	}

	@Test
	public void cableTipOnlyOnTheSecondPhoneDropWithinTenMinutes() {
		flow.streamStarted(PHONE, 0);
		flow.streamEnded(PHONE, true, 1000);
		assertFalse(flow.lostTip());
		flow.streamStarted(PHONE, 2000);
		flow.streamEnded(PHONE, true, 3000);
		assertTrue(flow.lostTip());
		flow.streamStarted(PHONE, 4000);
		flow.streamEnded(PHONE, true, 3000 + TvFlow.TIP_WINDOW_MS + 1);
		assertFalse("the window restarts from the last drop", flow.lostTip());
	}

	@Test
	public void iphoneDropNeverShowsTheCableTip() {
		flow.streamStarted(PHONE, 0);
		flow.streamEnded(PHONE, true, 10);
		flow.streamStarted(IPHONE, 20);
		flow.streamEnded(IPHONE, true, 30);
		assertFalse(flow.lostTip());
	}

	@Test
	public void noFrameInFifteenSecondsIsNoPictureThenHome() {
		flow.streamStarted(PHONE, 0);
		assertEquals(TvFlow.Timeout.NONE, flow.tick(TvFlow.CONNECTING_FOR_MS - 1));
		assertEquals(TvFlow.Timeout.NO_PICTURE, flow.tick(TvFlow.CONNECTING_FOR_MS));
		assertEquals(TvFlow.Screen.NO_PICTURE, flow.screen(TvFlow.CONNECTING_FOR_MS));
		assertEquals(TvFlow.Action.RETRY_PICTURE, flow.key(TvFlow.Key.OK, TvFlow.CONNECTING_FOR_MS));
		assertEquals(TvFlow.Action.GO_HOME, flow.key(TvFlow.Key.BACK, TvFlow.CONNECTING_FOR_MS));
		assertEquals(List.of(TvFlow.Action.RETRY_PICTURE, TvFlow.Action.GO_HOME),
				flow.buttons(TvFlow.CONNECTING_FOR_MS));
		long later = TvFlow.CONNECTING_FOR_MS + TvFlow.NO_PICTURE_FOR_MS;
		assertEquals(TvFlow.Timeout.NO_PICTURE_DONE, flow.tick(later));
		assertEquals(TvFlow.Screen.HOME, flow.screen(later));
	}

	@Test
	public void decoderFailureShowsNoPicture() {
		flow.streamStarted(IPHONE, 0);
		flow.decoderFailed(5);
		assertEquals(TvFlow.Screen.NO_PICTURE, flow.screen(5));
	}

	@Test
	public void tryAgainConnectsTheSameSourceWithAFreshTimeout() {
		flow.streamStarted(PHONE, 0);
		flow.tick(TvFlow.CONNECTING_FOR_MS);
		long retryAt = TvFlow.CONNECTING_FOR_MS + 2000;
		assertTrue(flow.retryPicture(retryAt));
		assertEquals(TvFlow.Screen.CONNECTING, flow.screen(retryAt));
		assertEquals(PHONE, flow.source());
		assertEquals(TvFlow.Timeout.NONE, flow.tick(retryAt + TvFlow.CONNECTING_FOR_MS - 1));
		assertEquals(TvFlow.Timeout.NO_PICTURE, flow.tick(retryAt + TvFlow.CONNECTING_FOR_MS));
	}

	@Test
	public void tryAgainOutsideNoPictureDoesNothing() {
		assertFalse(flow.retryPicture(0));
		flow.streamStarted(PHONE, 0);
		assertFalse(flow.retryPicture(1));
		assertEquals(TvFlow.Screen.CONNECTING, flow.screen(1));
	}

	@Test
	public void pinCoversEverythingAndBackCancelsIt() {
		flow.streamStarted(PHONE, 0);
		flow.rendered(1);
		flow.pinRequested();
		assertEquals(TvFlow.Screen.PIN, flow.screen(2));
		assertEquals(TvFlow.Action.CANCEL_PIN, flow.key(TvFlow.Key.BACK, 2));
		assertEquals(TvFlow.Action.NONE, flow.key(TvFlow.Key.MENU, 2));
		assertEquals(TvFlow.Action.NONE, flow.key(TvFlow.Key.OK, 2));
		assertTrue(flow.keepsAwake(2));
		flow.pinDone();
		assertEquals(TvFlow.Screen.PLAYING, flow.screen(3));
	}

	@Test
	public void noNetworkOnlyAfterThreeSecondsAndOnlyOnHome() {
		flow.network(false, 1000);
		assertEquals(TvFlow.Screen.HOME, flow.screen(1000 + TvFlow.OFFLINE_AFTER_MS - 1));
		assertEquals(TvFlow.Screen.NO_NETWORK, flow.screen(1000 + TvFlow.OFFLINE_AFTER_MS));
		flow.network(false, 9000);
		assertEquals("a second report does not restart the wait", TvFlow.Screen.NO_NETWORK, flow.screen(9000));
		assertEquals(TvFlow.Action.LEAVE_APP, flow.key(TvFlow.Key.BACK, 9000));
		assertEquals(TvFlow.Action.OPEN_MENU, flow.key(TvFlow.Key.MENU, 9000));
		assertEquals("Settings without a MENU key (TV-DM)", List.of(TvFlow.Action.NETWORK_SETTINGS,
				TvFlow.Action.OPEN_MENU), flow.buttons(9000));
		flow.streamStarted(PHONE, 9000);
		assertEquals(TvFlow.Screen.CONNECTING, flow.screen(9000));
		flow.goHome();
		flow.network(true, 9500);
		assertEquals(TvFlow.Screen.HOME, flow.screen(9500));
	}

	@Test
	public void receiverThatCannotStartSaysSoAndRetries() {
		flow.receiverStarted(false);
		assertEquals(TvFlow.Screen.START_FAILED, flow.screen(0));
		assertEquals(TvFlow.Action.RETRY_START, flow.key(TvFlow.Key.OK, 0));
		assertEquals(List.of(TvFlow.Action.RETRY_START), flow.buttons(0));
		assertEquals(TvFlow.Action.LEAVE_APP, flow.key(TvFlow.Key.BACK, 0));
		flow.receiverStarted(true);
		assertEquals(TvFlow.Screen.HOME, flow.screen(0));
	}

	@Test
	public void newSourceDuringLostConnectsAgain() {
		flow.streamStarted(PHONE, 0);
		flow.streamEnded(PHONE, true, 10);
		flow.streamStarted(IPHONE, 20);
		assertEquals(TvFlow.Screen.CONNECTING, flow.screen(20));
		assertEquals(IPHONE, flow.source());
	}

	@Test
	public void backHintNamesWhatBackDoesOnlyWhereNothingElseSaysIt() {
		assertEquals(TvFlow.Action.NONE, flow.backHint(0));
		flow.streamStarted(PHONE, 0);
		assertEquals(TvFlow.Action.NONE, flow.backHint(0));
		flow.rendered(1);
		assertEquals(TvFlow.Action.NONE, flow.backHint(1));
		flow.streamEnded(PHONE, true, 10);
		assertEquals(TvFlow.Action.GO_HOME, flow.backHint(10));
		flow.goHome();
		flow.pinRequested();
		assertEquals(TvFlow.Action.CANCEL_PIN, flow.backHint(20));
		flow.pinDone();
		flow.streamStarted(IPHONE, 30);
		flow.rendered(31);
		flow.streamEnded(IPHONE, true, 40);
		assertEquals(TvFlow.Action.GO_HOME, flow.backHint(40));
	}

	@Test
	public void secondFailureInARowAddsThePowerHintUntilAPictureShows() {
		flow.streamStarted(PHONE, 0);
		flow.tick(TvFlow.CONNECTING_FOR_MS);
		assertEquals(TvFlow.Screen.NO_PICTURE, flow.screen(TvFlow.CONNECTING_FOR_MS));
		assertFalse("not on the first failure", flow.repeatFailure(TvFlow.CONNECTING_FOR_MS));
		long retryAt = TvFlow.CONNECTING_FOR_MS + 10;
		flow.retryPicture(retryAt);
		assertFalse("connecting is no failure screen", flow.repeatFailure(retryAt));
		flow.decoderFailed(retryAt + 1);
		assertTrue(flow.repeatFailure(retryAt + 1));
		flow.retryPicture(retryAt + 2);
		flow.rendered(retryAt + 3);
		flow.decoderFailed(retryAt + 4);
		assertFalse("a picture ended the run", flow.repeatFailure(retryAt + 4));
	}

	@Test
	public void receiverFailingTwiceAddsThePowerHint() {
		flow.receiverStarted(false);
		assertFalse(flow.repeatFailure(0));
		flow.receiverStarted(false);
		assertTrue(flow.repeatFailure(0));
		flow.receiverStarted(true);
		assertFalse(flow.repeatFailure(0));
		flow.receiverStarted(false);
		assertFalse("a start in between ended the run", flow.repeatFailure(0));
	}
}
