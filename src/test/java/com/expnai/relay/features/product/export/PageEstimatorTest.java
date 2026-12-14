package com.expnai.relay.features.product.export;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import com.expnai.relay.domain.enums.RelayProductType;
import com.expnai.relay.features.product.ingest.ManuscriptBudgetService;
import com.expnai.relay.features.product.ingest.ManuscriptBudgetService.ManuscriptBudget;
import com.expnai.relay.features.product.ingest.SourceQualityService.SourceMass;

class PageEstimatorTest {

	@Test
	void estimatesPagesWith250WordsPerPageAndMin3() {
		assertEquals(3, PageEstimator.estimate(0, 0));
		assertEquals(5, PageEstimator.estimate(100, 3));
		assertEquals(20, PageEstimator.estimate(2500, 8)); // 10 + 8 + 2 = 20
	}

	@Test
	void estimatesRangeFromBudget() {
		ManuscriptBudget thinBudget = ManuscriptBudgetService.computeBudget(
				new SourceMass(24.0 * 60.0, 3400), RelayProductType.EBOOK);
		String range = PageEstimator.estimateRangeForBudget(thinBudget, "pages");
		assertTrue(range.startsWith("Est. "));
		assertTrue(range.endsWith(" pages"));
		assertTrue(PageEstimator.estimateRangeForBudget(thinBudget, "templates").endsWith(" templates"));
	}
}

