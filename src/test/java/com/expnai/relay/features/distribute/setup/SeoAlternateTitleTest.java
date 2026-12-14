package com.expnai.relay.features.distribute.setup;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

import com.expnai.relay.common.exception.BusinessRuleException;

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

	@Test
	void keepsTypedTitlesWhenBothArePresent() {
		String[] titles = DistributeChannelSetupStub.customSeoTitles(
				"  Surviving the swarm  ",
				"Autonomous agent checklist");
		assertEquals("Surviving the swarm", titles[0]);
		assertEquals("Autonomous agent checklist", titles[1]);
	}

	@Test
	void blankCustomTitlesStayOnTheNormalPath() {
		assertNull(DistributeChannelSetupStub.customSeoTitles("  ", null));
	}

	@Test
	void rejectsIdenticalCustomTitles() {
		assertThrows(BusinessRuleException.class,
				() -> DistributeChannelSetupStub.customSeoTitles("Same title", "same title"));
	}
}
