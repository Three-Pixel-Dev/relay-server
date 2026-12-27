package com.expnai.relay.features.distribute.growth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.Test;

import com.expnai.relay.domain.entity.RelayChannel;
import com.expnai.relay.domain.entity.RelayDistributeJob;
import com.expnai.relay.domain.entity.RelayPocket;
import com.expnai.relay.domain.entity.RelayProduct;
import com.expnai.relay.domain.entity.RelayServiceConnection;
import com.expnai.relay.domain.entity.RelayUser;
import com.expnai.relay.domain.enums.RelayServiceStatus;
import com.expnai.relay.domain.repository.RelayChannelRepository;
import com.expnai.relay.domain.repository.RelayDistributeJobRepository;
import com.expnai.relay.domain.repository.RelayServiceConnectionRepository;
import com.expnai.relay.features.pinterest.PinterestApiClient;
import com.expnai.relay.features.pinterest.PinterestApiClient.PinStats;
import com.expnai.relay.features.pinterest.PinterestTokenService;
import com.fasterxml.jackson.core.type.TypeReference;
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

	@Test
	void resumedPinsStartNowAndKeepTheirSpacing() {
		var repository = mock(com.expnai.relay.domain.repository.RelayDistributeJobRepository.class);
		var first = new com.expnai.relay.domain.entity.RelayDistributeJob();
		var second = new com.expnai.relay.domain.entity.RelayDistributeJob();
		var old = java.time.Instant.now().minus(java.time.Duration.ofDays(3));
		first.setDueAt(old);
		second.setDueAt(old.plus(java.time.Duration.ofHours(8)));
		org.mockito.Mockito.when(repository.findByProductIdAndJobTypeAndStatus(5L, "pin", "CANCELLED"))
				.thenReturn(java.util.List.of(first, second));

		new DistributeJobService(repository, null, null, null, null).resume(5L, "pin");

		assertEquals("PENDING", first.getStatus());
		assertTrue(first.getDueAt().isAfter(old.plus(java.time.Duration.ofDays(2))));
		assertEquals(java.time.Duration.ofHours(8),
				java.time.Duration.between(first.getDueAt(), second.getDueAt()));
	}

	@Test
	void buildDescriptionStripsOldUtmKeepsKeywordsAndCutsAtWordWithin500Chars() {
		RelayProduct product = new RelayProduct();
		product.setMarketResearchJson("{\"keywords\":[\"reactive dogs\",\"loose leash walking\"]}");

		String stripped = PinScheduleService.buildDescription(
				new PinScheduleService.Image("k.png", "T",
						"Calm walks start here #utm_source=relay&utm_medium=pinterest"),
				product);
		assertFalse(stripped.contains("utm_source"));
		assertFalse(stripped.contains("utm_medium"));
		assertEquals("Calm walks start here Topics: reactive dogs, loose leash walking.", stripped);

		// Long caption WITH keywords: <= 500 chars, keywords intact, cut at word boundary.
		String longCaption = "alpha bravo charlie delta ".repeat(25).trim();
		String withKw = PinScheduleService.buildDescription(
				new PinScheduleService.Image("k.png", "T", longCaption), product);
		assertTrue(withKw.length() <= 500, "len=" + withKw.length());
		assertTrue(withKw.endsWith("Topics: reactive dogs, loose leash walking."));
		String prefixBeforeTopics = withKw.substring(0, withKw.indexOf(" Topics:"));
		assertTrue(prefixBeforeTopics.endsWith("alpha") || prefixBeforeTopics.endsWith("bravo")
				|| prefixBeforeTopics.endsWith("charlie") || prefixBeforeTopics.endsWith("delta"),
				"Cut mid-word: " + prefixBeforeTopics);

		// Long caption WITHOUT keywords: also <= 500 chars and cut at word boundary.
		RelayProduct noKwProduct = new RelayProduct();
		String withoutKw = PinScheduleService.buildDescription(
				new PinScheduleService.Image("k.png", "T", longCaption), noKwProduct);
		assertTrue(withoutKw.length() <= 500, "len=" + withoutKw.length());
		assertTrue(withoutKw.endsWith("alpha") || withoutKw.endsWith("bravo")
				|| withoutKw.endsWith("charlie") || withoutKw.endsWith("delta"),
				"Cut mid-word: " + withoutKw);
	}

	@Test
	void keywordsTextSkipsOverlongKeywordAndKeepsTheRest() {
		RelayProduct product = new RelayProduct();
		String huge = "superlongkeyword".repeat(12); // 192 chars > 140
		product.setMarketResearchJson("{\"keywords\":[\"" + huge + "\",\"calm walks\",\"leash training\"]}");
		RelayPocket pocket = new RelayPocket();
		pocket.setNiche("reactive dogs");
		product.setChosenPocket(pocket);

		String text = PinScheduleService.keywordsText(product);
		assertEquals("Topics: calm walks, leash training, reactive dogs.", text);
		assertTrue(text.length() <= 140);
	}

	@Test
	void refreshStatsWritesBestPinNoteAndHandlesZeroImpressionsAndFailures() throws Exception {
		ObjectMapper mapper = new ObjectMapper();
		RelayDistributeJobRepository jobRepo = mock(RelayDistributeJobRepository.class);
		RelayChannelRepository channelRepo = mock(RelayChannelRepository.class);
		RelayServiceConnectionRepository connRepo = mock(RelayServiceConnectionRepository.class);
		PinterestTokenService tokenService = mock(PinterestTokenService.class);
		PinterestApiClient pinterest = mock(PinterestApiClient.class);

		RelayUser user = new RelayUser();
		user.setId(7L);
		RelayProduct product = new RelayProduct();
		product.setId(5L);
		product.setUser(user);

		RelayChannel channel = new RelayChannel();
		channel.setId(11L);
		channel.setProduct(product);
		channel.setChannelType("pinterest");
		channel.setEnabled(true);
		channel.setSettingsJson(mapper.writeValueAsString(Map.of(
				"pinTitles", Map.of("pin-1", "First Tip", "pin-2", "Best Walk Guide"))));

		RelayServiceConnection conn = new RelayServiceConnection();
		when(connRepo.findFirstByUserIdAndServiceIdIgnoreCaseAndStatusOrderByCreatedAtDesc(
				7L, "pinterest", RelayServiceStatus.CONNECTED)).thenReturn(Optional.of(conn));
		when(tokenService.requireAccessToken(conn)).thenReturn("tok");
		when(channelRepo.findByChannelTypeIgnoreCaseAndEnabledTrue("pinterest")).thenReturn(List.of(channel));

		RelayDistributeJob j1 = new RelayDistributeJob();
		j1.setResult("pin-1");
		RelayDistributeJob j2 = new RelayDistributeJob();
		j2.setResult("pin-2");
		RelayDistributeJob skipped = new RelayDistributeJob();
		skipped.setResult("skipped: channel off");
		when(jobRepo.findByProductIdAndJobTypeAndStatus(5L, PinScheduleService.JOB, "DONE"))
				.thenReturn(List.of(j1, j2, skipped));

		PinScheduleService svc = new PinScheduleService(
				jobs, jobRepo, null, null, null, channelRepo, null, null, connRepo, tokenService, pinterest, null, mapper);

		// 1) Best pin with > 0 impressions and title in pinTitles -> includes formatted best-pin note.
		when(pinterest.getPinStats(eq("tok"), eq("pin-1"), any(), any())).thenReturn(new PinStats(250, 10, 5));
		when(pinterest.getPinStats(eq("tok"), eq("pin-2"), any(), any())).thenReturn(new PinStats(1900, 40, 12));

		svc.refreshStats();

		verify(channelRepo, times(1)).save(channel);
		Map<String, Object> saved = mapper.readValue(channel.getSettingsJson(), new TypeReference<>() {
		});
		assertEquals("Pinned 2 of 120. Best pin: 'Best Walk Guide' (1,900 impressions).", saved.get("note"));

		// 2) 0 impressions -> no best-pin suffix.
		when(pinterest.getPinStats(eq("tok"), eq("pin-1"), any(), any())).thenReturn(new PinStats(0, 0, 0));
		when(pinterest.getPinStats(eq("tok"), eq("pin-2"), any(), any())).thenReturn(new PinStats(0, 0, 0));

		svc.refreshStats();

		Map<String, Object> savedZero = mapper.readValue(channel.getSettingsJson(), new TypeReference<>() {
		});
		assertEquals("Pinned 2 of 120.", savedZero.get("note"));

		// 3) Stats call fails -> nothing written for that channel.
		String beforeFail = channel.getSettingsJson();
		when(pinterest.getPinStats(eq("tok"), eq("pin-2"), any(), any()))
				.thenThrow(new RuntimeException("Pinterest 503"));

		svc.refreshStats();

		verify(channelRepo, times(2)).save(channel); // still 2, not 3
		assertEquals(beforeFail, channel.getSettingsJson());
	}
}
