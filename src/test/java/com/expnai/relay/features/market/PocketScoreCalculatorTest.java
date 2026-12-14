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
				"dog boarding checklist", 0L, List.of(), List.of(), "2026-12-13");
		MarketResearchPack pack = new MarketResearchPack(
				"2026-12-13", List.of("dog boarding checklist"),
				List.of(), List.of(google), List.of(), List.of());

		List<PocketScoresDto> scores = calculator.calculateAll(List.of(pocket("dog boarding checklist")), pack, null);

		String painWhy = scores.get(0).painWhy();
		assertTrue(painWhy.contains("No Google results found"),
				"0 Google results with no organic or related should say 'No Google results found', got: " + painWhy);
		assertFalse(painWhy.contains("~0"),
				"0 Google results must not contain '~0', got: " + painWhy);
	}

	@Test
	void painReasonWithZeroTotalButOrganicPageOneResultsShowsOrganicCount() {
		GoogleSearchResult google = new GoogleSearchResult(
				"visual content workflow template", 0L,
				List.of("Top Result 1", "Top Result 2"),
				List.of("visual content calendar", "content workflow notion"),
				"2026-12-13", 9);
		MarketResearchPack pack = new MarketResearchPack(
				"2026-12-13", List.of("visual content workflow template"),
				List.of(), List.of(google), List.of(), List.of());

		List<PocketScoresDto> scores = calculator.calculateAll(
				List.of(pocket("visual content workflow template")), pack, null);

		String painWhy = scores.get(0).painWhy();
		assertTrue(painWhy.contains("9 results on page 1"),
				"total=0 with 9 organic results should mention '9 results on page 1', got: " + painWhy);
		assertTrue(painWhy.contains("People also search related terms."),
				"Non-empty related queries should append related terms sentence, got: " + painWhy);
		assertFalse(painWhy.contains("No Google results"),
				"total=0 with 9 organic results must not say 'No Google results', got: " + painWhy);
	}

	@Test
	void painReasonWithZeroTotalAndOneOrganicResultUsesSingular() {
		GoogleSearchResult google = new GoogleSearchResult(
				"visual content workflow template", 0L,
				List.of("Top Result 1"), List.of(), "2026-12-13", 1);
		MarketResearchPack pack = new MarketResearchPack(
				"2026-12-13", List.of("visual content workflow template"),
				List.of(), List.of(google), List.of(), List.of());

		List<PocketScoresDto> scores = calculator.calculateAll(
				List.of(pocket("visual content workflow template")), pack, null);

		String painWhy = scores.get(0).painWhy();
		assertTrue(painWhy.contains("1 result on page 1"),
				"1 organic result should use singular 'result', got: " + painWhy);
		assertFalse(painWhy.contains("1 results"),
				"1 organic result must not use plural 'results', got: " + painWhy);
		assertFalse(painWhy.contains("People also search related terms"),
				"Empty related queries should not mention related terms, got: " + painWhy);
	}

	@Test
	void painReasonWithZeroTotalZeroOrganicAndRelatedQueriesMentionsRelatedSearches() {
		GoogleSearchResult google = new GoogleSearchResult(
				"visual content workflow template", 0L,
				List.of(), List.of("visual content calendar"), "2026-12-13", 0);
		MarketResearchPack pack = new MarketResearchPack(
				"2026-12-13", List.of("visual content workflow template"),
				List.of(), List.of(google), List.of(), List.of());

		List<PocketScoresDto> scores = calculator.calculateAll(
				List.of(pocket("visual content workflow template")), pack, null);

		String painWhy = scores.get(0).painWhy();
		assertTrue(painWhy.contains("related searches"),
				"total=0, organic=0 with relatedQueries should mention 'related searches', got: " + painWhy);
		assertFalse(painWhy.contains("No Google results"),
				"Should not say 'No Google results' when related searches exist, got: " + painWhy);
	}

	@Test
	void worseReasonWithInsufficientTrendsIncludesKeywordForEtsyAndNonEtsy() {
		GoogleTrendsResult insufficientTrends = new GoogleTrendsResult(
				"visual content workflow template", 0, 0, 0, "insufficient",
				"Jan 2026 – Dec 2026", "2026-12-13", true);
		EtsyKeywordResult etsy = new EtsyKeywordResult(
				"visual content workflow template", 120, new BigDecimal("19.00"), new BigDecimal("9.00"),
				new BigDecimal("35.00"), "USD", List.of("Template"), "2026-12-13", "etsy");

		MarketResearchPack withEtsy = new MarketResearchPack(
				"2026-12-13", List.of("visual content workflow template"),
				List.of(etsy), List.of(), List.of(insufficientTrends), List.of());
		String worseWithEtsy = calculator.calculateAll(
				List.of(pocket("visual content workflow template")), withEtsy, null).get(0).worseWhy();
		assertTrue(worseWithEtsy.contains("\"visual content workflow template\""),
				"Insufficient trends with Etsy should include keyword, got: " + worseWithEtsy);
		assertTrue(worseWithEtsy.contains("too little search volume"),
				"Insufficient trends with Etsy should mention too little search volume, got: " + worseWithEtsy);
		assertTrue(worseWithEtsy.contains("score uses Etsy competition and your sources."),
				"Insufficient trends with Etsy should note Etsy + sources without 'only', got: " + worseWithEtsy);
		assertFalse(worseWithEtsy.contains("only"),
				"worseWhy should not contain 'only', got: " + worseWithEtsy);

		MarketResearchPack withoutEtsy = new MarketResearchPack(
				"2026-12-13", List.of("visual content workflow template"),
				List.of(), List.of(), List.of(insufficientTrends), List.of());
		String worseWithoutEtsy = calculator.calculateAll(
				List.of(pocket("visual content workflow template")), withoutEtsy, null).get(0).worseWhy();
		assertTrue(worseWithoutEtsy.contains("\"visual content workflow template\""),
				"Insufficient trends without Etsy should include keyword, got: " + worseWithoutEtsy);
		assertTrue(worseWithoutEtsy.contains("momentum estimated from your sources."),
				"Insufficient trends without Etsy should note momentum estimated from sources, got: " + worseWithoutEtsy);
		assertFalse(worseWithoutEtsy.contains("only"),
				"worseWhy should not contain 'only', got: " + worseWithoutEtsy);
	}

	@Test
	void worseReasonWhenTrendsNullDropsOnly() {
		EtsyKeywordResult etsy = new EtsyKeywordResult(
				"dog boarding checklist", 120, new BigDecimal("19.00"), new BigDecimal("9.00"),
				new BigDecimal("35.00"), "USD", List.of("Prep"), "2026-12-13", "etsy");

		MarketResearchPack withEtsy = new MarketResearchPack(
				"2026-12-13", List.of("dog boarding checklist"),
				List.of(etsy), List.of(), List.of(), List.of());
		String worseWithEtsy = calculator.calculateAll(
				List.of(pocket("dog boarding checklist")), withEtsy, null).get(0).worseWhy();
		assertTrue(worseWithEtsy.contains("Trends data unavailable — score uses Etsy competition and your sources."),
				"Null trends with Etsy should drop 'only', got: " + worseWithEtsy);
		assertFalse(worseWithEtsy.contains("only"),
				"Null trends with Etsy must not contain 'only', got: " + worseWithEtsy);

		MarketResearchPack withoutEtsy = new MarketResearchPack(
				"2026-12-13", List.of("dog boarding checklist"),
				List.of(), List.of(), List.of(), List.of());
		String worseWithoutEtsy = calculator.calculateAll(
				List.of(pocket("dog boarding checklist")), withoutEtsy, null).get(0).worseWhy();
		assertTrue(worseWithoutEtsy.contains("Trends data unavailable — estimated from your sources."),
				"Null trends without Etsy should drop 'only', got: " + worseWithoutEtsy);
		assertFalse(worseWithoutEtsy.contains("only"),
				"Null trends without Etsy must not contain 'only', got: " + worseWithoutEtsy);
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