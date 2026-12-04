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

	@Test
	void apifyGoogleFailureIsNeverMistakenForEtsyFailureAndLegacySerpApiRecordsStayCompatible() {
		EtsyKeywordResult etsy = new EtsyKeywordResult(
				"dog boarding checklist", 1200, new BigDecimal("19.00"), new BigDecimal("9.00"),
				new BigDecimal("35.00"), "USD", List.of("Dog Boarding Prep"), "2026-12-03", "etsy");
		MarketResearchPack apifyFailurePack = new MarketResearchPack(
				"2026-12-03",
				List.of("dog boarding checklist"),
				List.of(etsy),
				List.of(),
				List.of(),
				List.of(
						"Google Search via Apify (Apify account lacks credits (HTTP 402))",
						"Google Trends via Apify (Apify actor timed out after 120s)"));

		List<String> unavailable = apifyFailurePack.userFacingUnavailable();
		assertEquals(2, unavailable.size());
		assertTrue(unavailable.stream().noneMatch(l -> l.startsWith("Etsy")),
				"Apify Google failures must never be mislabeled as Etsy unavailable: " + unavailable);
		assertTrue(unavailable.stream().anyMatch(l -> l.startsWith("Google Search") && l.contains("temporarily unavailable")));
		assertTrue(unavailable.stream().anyMatch(l -> l.startsWith("Google Trends") && l.contains("temporarily unavailable")));

		// Legacy persisted SerpAPI record compatibility
		MarketResearchPack legacyPack = new MarketResearchPack(
				"2026-11-29",
				List.of("dog boarding checklist"),
				List.of(etsy),
				List.of(),
				List.of(),
				List.of(
						"Google Search via SerpAPI (SERPAPI_API_KEY not configured)",
						"Google Trends via SerpAPI (no timeline data)"));
		List<String> legacyUnavailable = legacyPack.userFacingUnavailable();
		assertEquals(2, legacyUnavailable.size());
		assertTrue(legacyUnavailable.stream().anyMatch(l -> l.startsWith("Google Search")));
		assertTrue(legacyUnavailable.stream().anyMatch(l -> l.startsWith("Google Trends")));

		// Prompt text uses GOOGLE SEARCH / GOOGLE TRENDS instead of SERPAPI
		String promptText = apifyFailurePack.toPromptText();
		assertFalse(promptText.toUpperCase().contains("SERPAPI"));
	}

	@Test
	void relatedQueriesAloneNeverReportOrganicResultsFound() {
		MarketResearchPack.GoogleSearchResult relatedOnly = new MarketResearchPack.GoogleSearchResult(
				"dog boarding checklist", 0L, List.of(), List.of("dog boarding pdf"), "2026-12-03");
		MarketResearchPack pack = new MarketResearchPack(
				"2026-12-03",
				List.of("dog boarding checklist"),
				List.of(),
				List.of(relatedOnly),
				List.of(),
				List.of());

		GeneratedPocket pocket = new GeneratedPocket(
				"I help dog owners prep for boarding",
				"Pet Care",
				"dog boarding checklist",
				"Boarding prep",
				"Owners feel anxious.",
				new GeneratedPocketScores(80, 80, 80, 80),
				List.of(),
				false,
				true);

		List<String> src = assembler.assemble(pocket, pack, null);
		assertTrue(src.stream().noneMatch(l -> l.contains("organic results found")),
				"Should not claim organic results found when topTitles is empty: " + src);
		assertTrue(src.stream().anyMatch(l -> l.contains("related searches found")));
		assertFalse(pack.toPromptText().contains("organic results found"));
	}
}

