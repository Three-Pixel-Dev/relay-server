package com.expnai.relay.features.product.mapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import com.expnai.relay.features.product.dto.response.RelayProductResponse.MarketResearchCoverageDto;
import com.fasterxml.jackson.databind.ObjectMapper;

class RelayProductMapperCoverageTest {

	private final RelayProductMapper mapper = new RelayProductMapper(new ObjectMapper(), null);

	@Test
	void parsesCoverageFromPersistedMarketResearchJson() {
		String json = """
				{
				  "queriedAt": "2026-11-29",
				  "keywords": ["dog boarding"],
				  "etsyResults": [{"keyword": "dog boarding", "activeListingsCount": 500}],
				  "googleResults": [],
				  "trendsResults": [],
				  "missingProviders": ["Google Search not configured", "Google Trends no timeline data"]
				}
				""";

		MarketResearchCoverageDto cov = mapper.parseMarketCoverage(json, 1, true);
		assertNotNull(cov);
		assertTrue(cov.etsy());
		assertFalse(cov.google());
		assertFalse(cov.trends());
		assertEquals(2, cov.unavailable().size());
		assertNull(mapper.parseMarketCoverage(json, 0, false));
	}
}

