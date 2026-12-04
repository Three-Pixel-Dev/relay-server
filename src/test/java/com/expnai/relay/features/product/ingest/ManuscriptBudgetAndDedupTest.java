package com.expnai.relay.features.product.ingest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;

import com.expnai.relay.domain.enums.RelayProductType;
import com.expnai.relay.features.product.ingest.ManuscriptBudgetService.ManuscriptBudget;
import com.expnai.relay.features.product.ingest.SourceQualityService.SourceMass;
import com.expnai.relay.features.product.serviceImpl.RelayProductServiceImpl;
import com.expnai.relay.features.retrieval.RetrievedPassage;

class ManuscriptBudgetAndDedupTest {

	@Test
	void twentyFourMinuteAudioScalesEbookDownToFiveSectionsAndLowCap() {
		SourceMass mass = new SourceMass(24.0 * 60.0, 3400);
		ManuscriptBudget budget = ManuscriptBudgetService.computeBudget(mass, RelayProductType.EBOOK);

		assertEquals(5, budget.targetSections());
		assertTrue(budget.scaledDown());
		assertTrue(budget.maxTotalWords() <= 4600, "24-min source should cap total words well below 11k, got " + budget.maxTotalWords());
		assertTrue(budget.maxWordsPerSection() <= 550);
	}

	@Test
	void twentyThousandWordsGetsFullEbookElevenSections() {
		SourceMass mass = new SourceMass(0.0, 20_000);
		ManuscriptBudget budget = ManuscriptBudgetService.computeBudget(mass, RelayProductType.EBOOK);

		assertEquals(11, budget.targetSections());
		assertFalse(budget.scaledDown());
		assertEquals(700, budget.minWordsPerSection());
		assertEquals(1050, budget.maxWordsPerSection());
	}

	@Test
	void veryThinSourceGetsThreeShortSections() {
		SourceMass mass = new SourceMass(0.0, 700);
		ManuscriptBudget budget = ManuscriptBudgetService.computeBudget(mass, RelayProductType.WORKBOOK);

		assertEquals(3, budget.targetSections());
		assertTrue(budget.scaledDown());
		assertTrue(budget.maxWordsPerSection() <= 380);
	}

	@Test
	void filterUnusedPassagesDropsPreviouslyCitedIdsAndFallsBackIfAllUsed() {
		List<RetrievedPassage> candidates = List.of(
				new RetrievedPassage(10L, "Parable A", "audio.mp3, 1", 1L, "audio.mp3", "FILE", 0.92),
				new RetrievedPassage(11L, "Framework B", "audio.mp3, 2", 1L, "audio.mp3", "FILE", 0.88),
				new RetrievedPassage(12L, "Checklist C", "audio.mp3, 3", 1L, "audio.mp3", "FILE", 0.85));

		List<RetrievedPassage> filtered = ManuscriptGenerationWorker.filterUnusedPassages(candidates, Set.of(10L), 8);
		assertEquals(2, filtered.size());
		assertTrue(filtered.stream().noneMatch(p -> Long.valueOf(10L).equals(p.passageId())));

		List<RetrievedPassage> fallback = ManuscriptGenerationWorker.filterUnusedPassages(
				candidates, Set.of(10L, 11L, 12L), 2);
		assertEquals(2, fallback.size());
	}

	@Test
	void authorDefaultPrefersClientNameForAgencyElseUserName() {
		assertEquals("Dr. Maya Lin", RelayProductServiceImpl.resolveDefaultAuthorName(true, "Dr. Maya Lin", "Agency User"));
		assertEquals("Agency User", RelayProductServiceImpl.resolveDefaultAuthorName(true, " ", "Agency User"));
		assertEquals("Alex Rivera", RelayProductServiceImpl.resolveDefaultAuthorName(false, "Client X", "Alex Rivera"));
		assertEquals("", RelayProductServiceImpl.resolveDefaultAuthorName(false, "", ""));
	}
}

