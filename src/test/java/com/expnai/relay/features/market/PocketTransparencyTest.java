package com.expnai.relay.features.market;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.expnai.relay.domain.entity.RelaySourceProfile;
import com.expnai.relay.features.ai.PocketLlmService.GeneratedPocket;
import com.expnai.relay.features.ai.PocketLlmService.GeneratedPocketScores;
import com.expnai.relay.features.market.MarketResearchPack.EtsyKeywordResult;
import com.expnai.relay.features.product.dto.response.RelayProductResponse.PocketScoresDto;

class PocketTransparencyTest {

	private final PocketEvidenceAssembler assembler = new PocketEvidenceAssembler();
	private final PocketScoreCalculator calculator = new PocketScoreCalculator();

	@Test
	void marketResearchPackCoverageHelpersReportMissingProviders() {
		EtsyKeywordResult etsy = new EtsyKeywordResult(
				"dog boarding checklist", 1200, new BigDecimal("19.00"), new BigDecimal("9.00"),
				new BigDecimal("35.00"), "USD", List.of("Dog Boarding Prep"), "2026-11-29", "apify");
		MarketResearchPack pack = new MarketResearchPack(
				"2026-11-29",
				List.of("dog boarding checklist"),
				List.of(etsy),
				List.of(),
				List.of(),
				List.of("Google Search (SERPAPI_API_KEY not configured)", "Google Trends (no timeline data)"));

		assertTrue(pack.hasEtsy());
		assertFalse(pack.hasGoogle());
		assertFalse(pack.hasTrends());
		List<String> unavailable = pack.userFacingUnavailable();
		assertEquals(2, unavailable.size());
		assertTrue(unavailable.stream().anyMatch(l -> l.contains("Google Search")));
		assertTrue(unavailable.stream().anyMatch(l -> l.contains("Google Trends")));
		// Ensure raw env var name is not leaked to the user
		assertTrue(unavailable.stream().noneMatch(l -> l.contains("SERPAPI_API_KEY")));
	}

	@Test
	void evidenceAssemblerStripsFakeGoogleAndTrendsInjectsEtsyAndUnavailable() {
		EtsyKeywordResult etsy = new EtsyKeywordResult(
				"dog boarding checklist", 1200, new BigDecimal("19.00"), new BigDecimal("9.00"),
				new BigDecimal("35.00"), "USD", List.of("Dog Boarding Prep"), "2026-11-29", "apify");
		MarketResearchPack pack = new MarketResearchPack(
				"2026-11-29",
				List.of("dog boarding checklist"),
				List.of(etsy),
				List.of(),
				List.of(),
				List.of("Google Search not configured", "Google Trends no timeline data"));

		GeneratedPocket pocket = new GeneratedPocket(
				"I help nervous dog owners prep for boarding without guilt",
				"Pet Care",
				"dog boarding checklist",
				"Step-by-step boarding prep",
				"First-time dog owners feel anxious leaving their dog overnight.",
				new GeneratedPocketScores(86, 80, 78, 88),
				List.of(
						"Google / SerpAPI (2026-11-29): ~500,000 fake results",
						"Google Trends (2026-11-29): rising 85/100 fake",
						"Your sources: Warm dog-boarding positioning"),
				true,
				true);

		RelaySourceProfile profile = new RelaySourceProfile();
		profile.setNiche("Dog boarding preparation");
		profile.setAudience("First-time dog owners");

		List<String> src = assembler.assemble(pocket, pack, profile);

		assertTrue(src.stream().noneMatch(l -> l.contains("500,000 fake")));
		assertTrue(src.stream().noneMatch(l -> l.contains("rising 85/100 fake")));
		assertTrue(src.stream().anyMatch(l -> l.startsWith("Etsy") && l.contains("1,200 active listings")));
		assertTrue(src.stream().anyMatch(l -> l.startsWith("Your sources:")));
		assertTrue(src.stream().anyMatch(l -> l.contains("Google Search —")));
		assertTrue(src.stream().anyMatch(l -> l.contains("Google Trends —")));
	}

	@Test
	void scoreCalculatorSpreadsFourPocketsReflectsPriceAndNotesMissingTrends() {
		EtsyKeywordResult cheap = new EtsyKeywordResult(
				"budget checklist", 80, new BigDecimal("5.00"), new BigDecimal("3.00"),
				new BigDecimal("9.00"), "USD", List.of(), "2026-11-29", "etsy");
		EtsyKeywordResult pricey = new EtsyKeywordResult(
				"premium playbook", 2400, new BigDecimal("39.00"), new BigDecimal("19.00"),
				new BigDecimal("69.00"), "USD", List.of(), "2026-11-29", "etsy");

		MarketResearchPack pack = new MarketResearchPack(
				"2026-11-29",
				List.of("budget checklist", "premium playbook"),
				List.of(cheap, pricey),
				List.of(),
				List.of(),
				List.of("Google Search unavailable", "Google Trends unavailable"));

		List<GeneratedPocket> pockets = List.of(
				new GeneratedPocket("I help A do premium playbook", "Biz", "premium playbook", "k", "Urgent costly problem that makes buyers stuck.", new GeneratedPocketScores(85, 84, 83, 86), List.of(), true, true),
				new GeneratedPocket("I help B do premium playbook", "Biz", "premium playbook", "k", "Moderate problem.", new GeneratedPocketScores(85, 84, 83, 86), List.of(), false, true),
				new GeneratedPocket("I help C do budget checklist", "Biz", "budget checklist", "k", "Simple issue.", new GeneratedPocketScores(85, 84, 83, 86), List.of(), false, true),
				new GeneratedPocket("I help D do budget checklist", "Biz", "budget checklist", "k", "Minor issue.", new GeneratedPocketScores(85, 84, 83, 86), List.of(), false, false));

		List<PocketScoresDto> scores = calculator.calculateAll(pockets, pack, null);

		assertEquals(4, scores.size());
		// Higher median price pocket has higher Power than cheap pocket
		assertTrue(scores.get(0).power() > scores.get(3).power(),
				"Higher median price should produce higher Power score");
		// Missing trends is explicitly noted in worseWhy
		assertNotNull(scores.get(0).worseWhy());
		assertTrue(scores.get(0).worseWhy().toLowerCase().contains("trends data unavailable"));
		// Composite spread across the 4 pockets is meaningful (not flat 76-90)
		double maxComp = scores.stream()
				.mapToDouble(s -> (s.pain() + s.worse() + s.power() + s.speed()) / 4.0)
				.max().orElse(0);
		double minComp = scores.stream()
				.mapToDouble(s -> (s.pain() + s.worse() + s.power() + s.speed()) / 4.0)
				.min().orElse(0);
		assertTrue(maxComp - minComp >= 10.0, "Expected >=10 point composite spread, got " + (maxComp - minComp));
	}
}

