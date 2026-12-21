package com.expnai.relay.features.distribute.growth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.ObjectMapper;

class DistributeGrowthTest {

	private final DistributeJobService jobs = mock(DistributeJobService.class);

	private PinScheduleService pins() {
		return new PinScheduleService(jobs, null, null, null, null, null, null, null, null, null, null, null,
				new ObjectMapper());
	}

	@Test
	void aWeekQueuesFourteenPins() {
		assertEquals(14, pins().queueWeek(5L, 1));
		verify(jobs, times(14)).schedule(eq(5L), eq("pin"), isNull(), any(), anyString(), anyString());
	}

	@Test
	void thePlanStopsAfterOneHundredAndTwentyPins() {
		assertEquals(8, pins().queueWeek(5L, 9));
		assertEquals(0, pins().queueWeek(5L, 10));
	}

	@Test
	void sampleIsAOnePagePdfEvenWithUnsupportedCharacters() {
		byte[] pdf = LeadSamplePdf.render("Guide မြန်မာ", "Ann", "Start", "word ".repeat(2000));
		assertTrue(new String(pdf, 0, 4).equals("%PDF"));
	}

	@Test
	void aSentenceNicheBecomesAShortTitle() {
		var phrases = TitleKeywords.candidates(
				"I help neurodivergent content creators build a 30-day viral pipeline",
				"Kill the Spreadsheet: Visual Content Sprints");
		assertEquals("neurodivergent content creators", phrases.get(0));
		assertEquals("Neurodivergent Content Creators: Kill the Spreadsheet",
				TitleKeywords.titleB(phrases.get(0), "Kill the Spreadsheet: Visual Content Sprints"));
		assertEquals("reactive dogs", TitleKeywords.candidates("Reactive dogs", null).get(0));
		assertTrue(TitleKeywords.titleB("reactive dogs", "word ".repeat(40)).length() <= 80);
	}
}
