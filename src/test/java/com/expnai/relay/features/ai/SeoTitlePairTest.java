package com.expnai.relay.features.ai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import org.junit.jupiter.api.Test;

class SeoTitlePairTest {

	@Test
	void stripsRepeatedStartHereSuffix() {
		assertEquals(
				"The Cure for Quiet Despair",
				ListingLlmService.stripStartHereSuffix(
						"The Cure for Quiet Despair — start here — start here"));
	}

	@Test
	void rejectsASuffixCopy() {
		String picked = ListingLlmService.firstDistinct(
				"The Cure for Quiet Despair",
				"The Cure for Quiet Despair — start here",
				"Stop the quiet spiral before Monday");
		assertEquals("Stop the quiet spiral before Monday", picked);
		assertFalse(picked.toLowerCase().contains("start here"));
	}
}
