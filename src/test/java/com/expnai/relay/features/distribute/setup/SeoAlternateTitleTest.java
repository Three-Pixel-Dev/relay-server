package com.expnai.relay.features.distribute.setup;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.Test;

class SeoAlternateTitleTest {

	@Test
	void skipsACopyOfTheSameTitle() {
		assertNull(DistributeChannelSetupStub.firstDistinct(
				"The Cure for Quiet Despair",
				"The Cure for Quiet Despair",
				"The Cure for Quiet Despair — start here"));
	}

	@Test
	void usesADifferentHeadline() {
		assertEquals(
				"Stop the quiet spiral before Monday",
				DistributeChannelSetupStub.firstDistinct(
						"The Cure for Quiet Despair",
						"The Cure for Quiet Despair",
						"Stop the quiet spiral before Monday"));
	}
}
