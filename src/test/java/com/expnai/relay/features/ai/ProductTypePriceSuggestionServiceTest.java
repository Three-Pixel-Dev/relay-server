package com.expnai.relay.features.ai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.expnai.relay.domain.entity.RelayPassage;
import com.expnai.relay.domain.entity.RelayProduct;
import com.expnai.relay.domain.entity.RelaySource;
import com.expnai.relay.domain.enums.RelayProductType;
import com.expnai.relay.domain.repository.RelayPassageRepository;
import com.expnai.relay.domain.repository.RelaySourceRepository;
import com.expnai.relay.features.ai.ProductTypePriceSuggestionService.TypePriceSuggestion;
import com.expnai.relay.features.market.MarketResearchService;
import com.expnai.relay.features.product.dto.response.RelayProductResponse.TypePriceSuggestionDto;
import com.expnai.relay.features.product.ingest.ManuscriptBudgetService;
import com.expnai.relay.features.product.ingest.ManuscriptBudgetService.ManuscriptBudget;
import com.expnai.relay.features.product.ingest.SourceQualityService;
import com.expnai.relay.features.product.ingest.SourceQualityService.SourceMass;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

class ProductTypePriceSuggestionServiceTest {

	private static final String MARKET_RESEARCH_JSON = """
			{
			  "etsyResults": [
			    {
			      "keyword": "habit tracker digital download",
			      "activeListingsCount": 120,
			      "medianPrice": 12.00,
			      "minPrice": 4.00,
			      "maxPrice": 29.00,
			      "currency": "USD",
			      "sampleTitles": ["Habit Tracker PDF"],
			      "queriedAt": "2026-12-17T00:00:00Z",
			      "source": "etsy",
			      "sampled": false,
			      "sampledCount": 20
			    }
			  ]
			}
			""";

	private static final String LLM_JSON = """
			{
			  "ebook": { "min": 9, "max": 22, "rationale": "Grounded in median." },
			  "workbook": { "min": 12, "max": 25, "rationale": "Grounded in median." },
			  "planner": { "min": 5, "max": 14, "rationale": "Grounded in median." },
			  "checklist": { "min": 3, "max": 9, "rationale": "Grounded in median." },
			  "templates": { "min": 9, "max": 21, "rationale": "Grounded in median." },
			  "minicourse": { "min": 17, "max": 39, "rationale": "Grounded in median." }
			}
			""";

	@Test
	void thinSourceMassScalesSuggestionsDownToBudgetTargetSections() {
		SourceMass thinMass = new SourceMass(0.0, 700);
		ProductTypePriceSuggestionService service = serviceForMass(thinMass);

		RelayProduct product = new RelayProduct();
		product.setId(99L);
		product.setMarketResearchJson(MARKET_RESEARCH_JSON);

		Map<String, TypePriceSuggestion> suggestions = service.suggestPrices(null, product, null);
		assertEquals(6, suggestions.size());

		for (RelayProductType type : RelayProductType.values()) {
			String key = type.getCode().toLowerCase();
			ManuscriptBudget expectedBudget = ManuscriptBudgetService.computeBudget(thinMass, type);
			TypePriceSuggestion suggestion = suggestions.get(key);
			assertNotNull(suggestion, "Missing suggestion for " + key);
			assertEquals(expectedBudget.targetSections(), suggestion.sections(),
					"Sections mismatch for " + key);
			assertEquals(Boolean.TRUE, suggestion.scaledDown(),
					"Expected scaledDown=true for thin mass on " + key);
		}

		assertEquals(3, suggestions.get("ebook").sections());
	}

	@Test
	void largeSourceMassProducesFullBudgetTargetSectionsAndNotScaledDown() {
		SourceMass largeMass = new SourceMass(0.0, 20_000);
		ProductTypePriceSuggestionService service = serviceForMass(largeMass);

		RelayProduct product = new RelayProduct();
		product.setId(100L);
		product.setMarketResearchJson(MARKET_RESEARCH_JSON);

		Map<String, TypePriceSuggestion> suggestions = service.suggestPrices(null, product, null);
		assertEquals(6, suggestions.size());

		for (RelayProductType type : RelayProductType.values()) {
			String key = type.getCode().toLowerCase();
			ManuscriptBudget expectedBudget = ManuscriptBudgetService.computeBudget(largeMass, type);
			TypePriceSuggestion suggestion = suggestions.get(key);
			assertNotNull(suggestion, "Missing suggestion for " + key);
			assertEquals(expectedBudget.targetSections(), suggestion.sections(),
					"Sections mismatch for " + key);
			assertEquals(Boolean.FALSE, suggestion.scaledDown(),
					"Expected scaledDown=false for large mass on " + key);
		}

		assertEquals(11, suggestions.get("ebook").sections());
		assertEquals(9, suggestions.get("workbook").sections());
		assertEquals(4, suggestions.get("checklist").sections());
		assertTrue(suggestions.get("ebook").sections() > 3);
	}

	@Test
	void parseLlmSuggestionsPopulatesSectionsAndScaledDownFromBudget() throws Exception {
		SourceMass thinMass = new SourceMass(0.0, 700);
		ProductTypePriceSuggestionService service = serviceForMass(thinMass);

		Map<String, TypePriceSuggestion> parsed = service.parseLlmSuggestions(
				LLM_JSON,
				BigDecimal.valueOf(12),
				"Etsy live search",
				thinMass);

		assertEquals(6, parsed.size());
		ManuscriptBudget ebookBudget = ManuscriptBudgetService.computeBudget(thinMass, RelayProductType.EBOOK);
		TypePriceSuggestion ebook = parsed.get("ebook");
		assertEquals("$9–22", ebook.price());
		assertEquals(ebookBudget.targetSections(), ebook.sections());
		assertTrue(Boolean.TRUE.equals(ebook.scaledDown()));

		SourceMass largeMass = new SourceMass(0.0, 20_000);
		Map<String, TypePriceSuggestion> largeParsed = service.parseLlmSuggestions(
				LLM_JSON,
				BigDecimal.valueOf(12),
				"Etsy live search",
				largeMass);
		ManuscriptBudget largeEbookBudget = ManuscriptBudgetService.computeBudget(largeMass, RelayProductType.EBOOK);
		assertEquals(largeEbookBudget.targetSections(), largeParsed.get("ebook").sections());
		assertFalse(Boolean.TRUE.equals(largeParsed.get("ebook").scaledDown()));
	}

	@Test
	void typePriceSuggestionDtoRoundTripsWithAndWithoutSections() throws Exception {
		ObjectMapper mapper = new ObjectMapper();
		TypePriceSuggestion full = new TypePriceSuggestion(
				"$9–22", BigDecimal.TEN, "~5–8 pages", "Grounded", "Etsy", 3, true);
		String json = mapper.writeValueAsString(Map.of("ebook", full));

		Map<String, TypePriceSuggestionDto> decoded = mapper.readValue(
				json, new TypeReference<Map<String, TypePriceSuggestionDto>>() {
				});
		TypePriceSuggestionDto dto = decoded.get("ebook");
		assertEquals(3, dto.sections());
		assertEquals(Boolean.TRUE, dto.scaledDown());

		// Legacy 5-field JSON without sections / scaledDown still deserializes cleanly
		String legacyJson = """
				{"ebook":{"price":"$9–22","median":10,"pages":"~5–8 pages","rationale":"Grounded","source":"Etsy"}}
				""";
		Map<String, TypePriceSuggestionDto> legacyDecoded = mapper.readValue(
				legacyJson, new TypeReference<Map<String, TypePriceSuggestionDto>>() {
				});
		assertNull(legacyDecoded.get("ebook").sections());
		assertNull(legacyDecoded.get("ebook").scaledDown());

		// Legacy 5-arg constructor compiles and delegates with nulls
		TypePriceSuggestion legacyCtor = new TypePriceSuggestion(
				"$9–22", BigDecimal.TEN, "~5–8 pages", "Grounded", "Etsy");
		assertNull(legacyCtor.sections());
		assertNull(legacyCtor.scaledDown());
	}

	private ProductTypePriceSuggestionService serviceForMass(SourceMass mass) {
		MarketResearchService marketResearchService = mock(MarketResearchService.class);
		RelaySourceRepository sourceRepository = mock(RelaySourceRepository.class);
		RelayPassageRepository passageRepository = mock(RelayPassageRepository.class);
		SourceQualityService sourceQualityService = mock(SourceQualityService.class);
		AiUsageMeter aiUsageMeter = mock(AiUsageMeter.class);
		ObjectMapper objectMapper = new ObjectMapper();

		List<RelaySource> sources = List.of(new RelaySource());
		List<RelayPassage> passages = List.of(new RelayPassage());
		when(sourceRepository.findByProductIdOrderByCreatedAtAsc(99L)).thenReturn(sources);
		when(passageRepository.findByProductIdOrderByIdAsc(99L)).thenReturn(passages);
		when(sourceRepository.findByProductIdOrderByCreatedAtAsc(100L)).thenReturn(sources);
		when(passageRepository.findByProductIdOrderByIdAsc(100L)).thenReturn(passages);
		when(sourceQualityService.measureMass(sources, passages)).thenReturn(mass);

		return new ProductTypePriceSuggestionService(
				marketResearchService,
				sourceRepository,
				passageRepository,
				sourceQualityService,
				aiUsageMeter,
				objectMapper);
	}
}
