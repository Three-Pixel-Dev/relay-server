package com.expnai.relay.features.market;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.expnai.relay.features.ai.PocketLlmService.GeneratedPocket;
import com.expnai.relay.features.ai.PocketLlmService.GeneratedPocketScores;
import com.expnai.relay.features.market.MarketResearchPack.EtsyKeywordResult;
import com.expnai.relay.features.market.MarketResearchPack.GoogleSearchResult;
import com.expnai.relay.features.market.MarketResearchPack.GoogleTrendsResult;
import com.expnai.relay.features.product.dto.response.RelayProductResponse.PocketScoresDto;

class PocketScoreCalculatorTest {

	private final PocketScoreCalculator calculator = new PocketScoreCalculator();

	private GeneratedPocket pocket(String keyword) {
		return new GeneratedPocket(
				"I help owners with " + keyword,
				"Pet Care",
				keyword,
				"Step-by-step prep",
				"First-time owners feel anxious.",
				new GeneratedPocketScores(80, 80, 80, 80),
				List.of(),
				false,
				true);
	}

	@Test
	void painReasonWithFewEtsyListingsSaysLimitedNotStrong() {
		EtsyKeywordResult etsy = new EtsyKeywordResult(
				"dog boarding checklist", 8, new BigDecimal("19.00"), new BigDecimal("9.00"),
				new BigDecimal("35.00"), "USD", List.of("Boarding Prep"), "2026-12-13", "apify");
		MarketResearchPack pack = new MarketResearchPack(
				"2026-12-13", List.of("dog boarding checklist"),
				List.of(etsy), List.of(), List.of(), List.of());

		List<PocketScoresDto> scores = calculator.calculateAll(List.of(pocket("dog boarding checklist")), pack, null);

		String painWhy = scores.get(0).painWhy();
		assertTrue(painWhy.toLowerCase().contains("limited"),
				"8 Etsy listings should produce 'limited' wording, got: " + painWhy);
		assertFalse(painWhy.toLowerCase().contains("strong"),
				"8 Etsy listings must not say 'strong', got: " + painWhy);
		assertFalse(painWhy.toLowerCase().contains("indicate"),
				"8 Etsy listings must not say 'indicate', got: " + painWhy);
	}

	@Test
	void painReasonWithManyEtsyListingsSaysStrong() {
		EtsyKeywordResult etsy = new EtsyKeywordResult(
				"dog boarding checklist", 5000, new BigDecimal("19.00"), new BigDecimal("9.00"),
				new BigDecimal("35.00"), "USD", List.of("Boarding Prep"), "2026-12-13", "apify");
		MarketResearchPack pack = new MarketResearchPack(
				"2026-12-13", List.of("dog boarding checklist"),
				List.of(etsy), List.of(), List.of(), List.of());

		List<PocketScoresDto> scores = calculator.calculateAll(List.of(pocket("dog boarding checklist")), pack, null);

		String painWhy = scores.get(0).painWhy();
		assertTrue(painWhy.toLowerCase().contains("strong"),
				"5,000 Etsy listings should produce 'strong' wording, got: " + painWhy);
	}

	@Test
	void painReasonWithFewGoogleResultsSaysLimited() {
		GoogleSearchResult google = new GoogleSearchResult(
				"dog boarding checklist", 8L, List.of("Result"), List.of(), "2026-12-13");
		MarketResearchPack pack = new MarketResearchPack(
				"2026-12-13", List.of("dog boarding checklist"),
				List.of(), List.of(google), List.of(), List.of());

		List<PocketScoresDto> scores = calculator.calculateAll(List.of(pocket("dog boarding checklist")), pack, null);

		String painWhy = scores.get(0).painWhy();
		assertTrue(painWhy.toLowerCase().contains("limited"),
				"8 Google results should produce 'limited' wording, got: " + painWhy);
		assertFalse(painWhy.toLowerCase().contains("supports active problem searches"),
				"8 Google results must not claim active problem searches, got: " + painWhy);
	}

	@Test
	void painReasonWithOneEtsyListingUsesSingular() {
		EtsyKeywordResult etsy = new EtsyKeywordResult(
				"dog boarding checklist", 1, new BigDecimal("19.00"), new BigDecimal("9.00"),
				new BigDecimal("35.00"), "USD", List.of("Boarding Prep"), "2026-12-13", "apify");
		MarketResearchPack pack = new MarketResearchPack(
				"2026-12-13", List.of("dog boarding checklist"),
				List.of(etsy), List.of(), List.of(), List.of());

		List<PocketScoresDto> scores = calculator.calculateAll(List.of(pocket("dog boarding checklist")), pack, null);

		String painWhy = scores.get(0).painWhy();
		assertTrue(painWhy.contains("Only 1 active Etsy listing for"),
				"1 Etsy listing should use singular 'listing', got: " + painWhy);
		assertFalse(painWhy.contains("listings"),
				"1 Etsy listing must not contain plural 'listings', got: " + painWhy);
	}

	@Test
	void painReasonWithZeroEtsyListingsSaysNoActiveFound() {
		EtsyKeywordResult etsy = new EtsyKeywordResult(
				"dog boarding checklist", 0, new BigDecimal("19.00"), new BigDecimal("9.00"),
				new BigDecimal("35.00"), "USD", List.of("Boarding Prep"), "2026-12-13", "apify");
		MarketResearchPack pack = new MarketResearchPack(
				"2026-12-13", List.of("dog boarding checklist"),
				List.of(etsy), List.of(), List.of(), List.of());

		List<PocketScoresDto> scores = calculator.calculateAll(List.of(pocket("dog boarding checklist")), pack, null);

		String painWhy = scores.get(0).painWhy();
		assertTrue(painWhy.contains("No active Etsy listings found"),
				"0 Etsy listings should say 'No active Etsy listings found', got: " + painWhy);
		assertFalse(painWhy.contains("Only 0"),
				"0 Etsy listings must not say 'Only 0', got: " + painWhy);
	}

	@Test
	void painReasonWithOneGoogleResultUsesSingular() {
		GoogleSearchResult google = new GoogleSearchResult(
				"dog boarding checklist", 1L, List.of("Result"), List.of(), "2026-12-13");
		MarketResearchPack pack = new MarketResearchPack(
				"2026-12-13", List.of("dog boarding checklist"),
				List.of(), List.of(google), List.of(), List.of());

		List<PocketScoresDto> scores = calculator.calculateAll(List.of(pocket("dog boarding checklist")), pack, null);

		String painWhy = scores.get(0).painWhy();
		assertTrue(painWhy.contains("1 Google result for"),
				"1 Google result should use singular 'result', got: " + painWhy);
		assertFalse(painWhy.contains("results"),
				"1 Google result must not contain plural 'results', got: " + painWhy);
	}

	@Test
	void painReasonWithZeroGoogleResultsSaysNoResultsFound() {
		GoogleSearchResult google = new GoogleSearchResult(
				"dog boarding checklist", 0L, List.of("Result"), List.of(), "2026-12-13");
		MarketResearchPack pack = new MarketResearchPack(
				"2026-12-13", List.of("dog boarding checklist"),
				List.of(), List.of(google), List.of(), List.of());

		List<PocketScoresDto> scores = calculator.calculateAll(List.of(pocket("dog boarding checklist")), pack, null);

		String painWhy = scores.get(0).painWhy();
		assertTrue(painWhy.contains("No Google results found"),
				"0 Google results should say 'No Google results found', got: " + painWhy);
		assertFalse(painWhy.contains("~0"),
				"0 Google results must not contain '~0', got: " + painWhy);
	}

	@Test
	void worseReasonDoesNotSayRisingWhenLatestIsFarBelowAverage() {
		// latest 2, avg 59 — direction must NOT be "rising" after reconciliation.
		GoogleTrendsResult trends = new GoogleTrendsResult(
				"dog boarding checklist", 59, 2, 80, "declining",
				"Jan 2026 – Dec 2026", "2026-12-13");
		MarketResearchPack pack = new MarketResearchPack(
				"2026-12-13", List.of("dog boarding checklist"),
				List.of(), List.of(), List.of(trends), List.of());

		List<PocketScoresDto> scores = calculator.calculateAll(List.of(pocket("dog boarding checklist")), pack, null);

		String worseWhy = scores.get(0).worseWhy();
		assertFalse(worseWhy.toLowerCase().contains("rising"),
				"worseWhy must not contain 'rising' when latest=2 avg=59, got: " + worseWhy);
		assertTrue(worseWhy.contains("latest 2/100 vs avg 59/100"),
				"worseWhy should display the actual numbers, got: " + worseWhy);
	}
}