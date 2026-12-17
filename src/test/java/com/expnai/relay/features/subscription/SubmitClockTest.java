package com.expnai.relay.features.subscription;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

import com.expnai.relay.common.exception.BusinessRuleException;

class SubmitClockTest {

	@Test
	void storesIanaZoneAndWallClockWithOffset() {
		SubmitClock.Captured clock = SubmitClock.parse("Asia/Yangon", "2026-12-18T00:15:30.123+06:30");
		assertEquals("Asia/Yangon", clock.timezone());
		assertEquals("2026-12-18T00:15:30.123+06:30", clock.localIso());
	}

	@Test
	void acceptsIanaAliasWithTheSameOffset() {
		SubmitClock.Captured clock = SubmitClock.parse("Asia/Rangoon", "2026-12-18T00:15:30.123+06:30");
		assertEquals("Asia/Rangoon", clock.timezone());
		assertEquals("2026-12-18T00:15:30.123+06:30", clock.localIso());
	}

	@Test
	void storesUtcBrowserAsZuluOffset() {
		SubmitClock.Captured clock = SubmitClock.parse("UTC", "2026-12-17T17:45:30.000Z");
		assertEquals("UTC", clock.timezone());
		assertEquals("2026-12-17T17:45:30.000Z", clock.localIso());
	}

	@Test
	void acceptsNumericZeroOffsetFromTheBrowser() {
		SubmitClock.Captured clock = SubmitClock.parse("UTC", "2026-12-17T17:45:30.123+00:00");
		assertEquals("UTC", clock.timezone());
		assertEquals("2026-12-17T17:45:30.123Z", clock.localIso());
	}

	@Test
	void rejectsOffsetThatDoesNotMatchTheZone() {
		assertThrows(BusinessRuleException.class,
				() -> SubmitClock.parse("Asia/Yangon", "2026-12-18T00:15:30.123Z"));
	}

	@Test
	void rejectsDatetimeWithoutOffset() {
		assertThrows(BusinessRuleException.class,
				() -> SubmitClock.parse("Asia/Yangon", "2026-12-18T00:15:30.123"));
	}

	@Test
	void rejectsNonIanaZone() {
		assertThrows(BusinessRuleException.class,
				() -> SubmitClock.parse("GMT+6:30", "2026-12-18T00:15:30.123+06:30"));
		assertThrows(BusinessRuleException.class,
				() -> SubmitClock.parse("GMT+06:30", "2026-12-18T00:15:30.123+06:30"));
		assertThrows(BusinessRuleException.class,
				() -> SubmitClock.parse("+06:30", "2026-12-18T00:15:30.123+06:30"));
	}
}
