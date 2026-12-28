package com.expnai.relay.features.trending;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

import com.expnai.relay.common.exception.BusinessRuleException;
import com.expnai.relay.common.web.ApiResponse;
import com.expnai.relay.domain.entity.RelayTrendingIdea;
import com.expnai.relay.domain.repository.RelayTrendingIdeaRepository;
import com.expnai.relay.features.market.ApifyGoogleMarketClient;
import com.expnai.relay.features.market.MarketResearchPack.EtsyKeywordResult;
import com.expnai.relay.features.market.MarketResearchPack.GoogleTrendsResult;
import com.expnai.relay.features.market.MarketResearchService;
import com.expnai.relay.features.trending.TrendingIdeaLlmService.IdeaCandidate;
import com.expnai.relay.features.trending.TrendingIdeaService.TrendingIdeasResponse;
import com.expnai.relay.features.trending.TrendingYouTubeClient.VideoSignal;

class TrendingIdeaServiceTest {

	private static final Instant NOW = Instant.parse("2026-12-28T10:00:00Z");

	private RelayTrendingIdeaRepository repository;
	private TrendingYouTubeClient youTubeClient;
	private TrendingIdeaLlmService llmService;
	private MarketResearchService marketResearchService;
	private ApifyGoogleMarketClient apifyGoogleClient;
	private TransactionTemplate tx;
	private TrendingIdeaService service;

	@BeforeEach
	void setUp() {
		repository = mock(RelayTrendingIdeaRepository.class);
		youTubeClient = mock(TrendingYouTubeClient.class);
		llmService = mock(TrendingIdeaLlmService.class);
		marketResearchService = mock(MarketResearchService.class);
		apifyGoogleClient = mock(ApifyGoogleMarketClient.class);
		tx = syncTx();

		when(youTubeClient.isConfigured()).thenReturn(true);
		when(llmService.isConfigured()).thenReturn(true);
		when(apifyGoogleClient.isConfigured()).thenReturn(true);

		service = new TrendingIdeaService(
				repository,
				youTubeClient,
				llmService,
				marketResearchService,
				apifyGoogleClient,
				tx,
				Clock.fixed(NOW, ZoneOffset.UTC));
	}

	@SuppressWarnings("unchecked")
	private static TransactionTemplate syncTx() {
		TransactionTemplate template = mock(TransactionTemplate.class);
		when(template.execute(any())).thenAnswer(inv -> {
			TransactionCallback<?> cb = inv.getArgument(0);
			return cb.doInTransaction(null);
		});
		doAnswer(inv -> {
			((java.util.function.Consumer<org.springframework.transaction.TransactionStatus>) inv.getArgument(0))
					.accept(null);
			return null;
		}).when(template).executeWithoutResult(any());
		return template;
	}

	private static EtsyKeywordResult etsy(
			String keyword,
			Integer listings,
			String price,
			String currency,
			boolean sampled) {
		return new EtsyKeywordResult(
				keyword,
				listings,
				price != null ? new BigDecimal(price) : null,
				new BigDecimal("3.00"),
				new BigDecimal("25.00"),
				currency,
				List.of("Sample listing"),
				"2026-12-28",
				"etsy",
				sampled,
				sampled ? 25 : 0);
	}

	private static GoogleTrendsResult trend(String keyword, String direction, boolean insufficient) {
		return new GoogleTrendsResult(keyword, 50, 60, 80, direction, "past 12 months", "2026-12-28", insufficient);
	}

	@Test
	@SuppressWarnings("unchecked")
	void filtersOrdersByViewsCapsTrendsAtNineBatchesEtsyByThreeAndSavesTopSix() {
		when(youTubeClient.fetchRecentVideos()).thenReturn(List.of(new VideoSignal("Dog tips", 10_000, "pet")));

		List<IdeaCandidate> candidates = new ArrayList<>();
		// 11 valid + 3 invalid = 14 candidates -> 5 Etsy batches (3,3,3,3,2)
		candidates.add(new IdeaCandidate("Zero views idea", "kw zero views", 0L));
		candidates.add(new IdeaCandidate("Too few listings idea", "kw tiny", 5_000_000L));
		candidates.add(new IdeaCandidate("Zero price idea", "kw free", 4_000_000L));
		candidates.add(new IdeaCandidate("Low views skipped one", "kw low1", 20_000L));
		candidates.add(new IdeaCandidate("Low views skipped two", "kw low2", 10_000L));
		candidates.add(new IdeaCandidate("High views declining idea", "kw high falling", 3_000_000L));
		candidates.add(new IdeaCandidate("Top rising sampled idea", "kw top rising", 2_400_000L));
		candidates.add(new IdeaCandidate("Second rising real idea", "kw mid rising", 1_500_000L));
		candidates.add(new IdeaCandidate("Top steady unknown count", "kw top steady", 2_000_000L));
		candidates.add(new IdeaCandidate("Unknown trend idea", "kw unknown", 1_200_000L));
		candidates.add(new IdeaCandidate("Error trend idea", "kw error", 900_000L));
		candidates.add(new IdeaCandidate("Mid steady idea", "kw mid steady", 800_000L));
		candidates.add(new IdeaCandidate("Lower steady two", "kw mid steady2", 500_000L));
		candidates.add(new IdeaCandidate("Lower steady three", "kw mid steady3", 400_000L));

		when(llmService.generateCandidates(anyList())).thenReturn(candidates);

		Map<String, EtsyKeywordResult> allEtsy = new LinkedHashMap<>();
		allEtsy.put("kw zero views", etsy("kw zero views", 500, "9.00", "USD", false));
		allEtsy.put("kw tiny", etsy("kw tiny", 19, "9.00", "USD", false));
		allEtsy.put("kw free", etsy("kw free", 500, "0.00", "USD", false));
		allEtsy.put("kw low1", etsy("kw low1", null, "10.00", "USD", true));
		allEtsy.put("kw low2", etsy("kw low2", 50_000, "10.00", "USD", false));
		allEtsy.put("kw high falling", etsy("kw high falling", 1_200, "8.00", "USD", false));
		allEtsy.put("kw top rising", etsy("kw top rising", null, "9.00", "USD", true));
		allEtsy.put("kw mid rising", etsy("kw mid rising", 4_100, "7.00", "USD", false));
		allEtsy.put("kw top steady", etsy("kw top steady", null, "6.00", "USD", false));
		allEtsy.put("kw unknown", etsy("kw unknown", 800, "11.00", "USD", true)); // sampled -> listings must be null
		allEtsy.put("kw error", etsy("kw error", 1_500, "12.00", "USD", false));
		allEtsy.put("kw mid steady", etsy("kw mid steady", 5_000, "7.50", "USD", false));
		allEtsy.put("kw mid steady2", etsy("kw mid steady2", 7_000, "8.50", "USD", false));
		allEtsy.put("kw mid steady3", etsy("kw mid steady3", 9_000, "9.50", "USD", false));

		List<Integer> etsyBatchSizes = new ArrayList<>();
		when(marketResearchService.searchMarketplaceKeywords(anyList())).thenAnswer(inv -> {
			List<String> batch = inv.getArgument(0);
			etsyBatchSizes.add(batch.size());
			Map<String, EtsyKeywordResult> out = new LinkedHashMap<>();
			for (String kw : batch) {
				if (allEtsy.containsKey(kw)) {
					out.put(kw, allEtsy.get(kw));
				}
			}
			return out;
		});

		when(apifyGoogleClient.fetchGoogleTrends("kw top rising")).thenReturn(trend("kw top rising", "rising", false));
		when(apifyGoogleClient.fetchGoogleTrends("kw mid rising")).thenReturn(trend("kw mid rising", "rising", false));
		when(apifyGoogleClient.fetchGoogleTrends("kw top steady")).thenReturn(trend("kw top steady", "steady", false));
		when(apifyGoogleClient.fetchGoogleTrends("kw unknown")).thenReturn(trend("kw unknown", "insufficient", true));
		when(apifyGoogleClient.fetchGoogleTrends("kw high falling"))
				.thenReturn(trend("kw high falling", "declining", false));
		when(apifyGoogleClient.fetchGoogleTrends("kw error")).thenThrow(new IllegalStateException("timeout"));
		when(apifyGoogleClient.fetchGoogleTrends("kw mid steady")).thenReturn(trend("kw mid steady", "steady", false));
		when(apifyGoogleClient.fetchGoogleTrends("kw mid steady2"))
				.thenReturn(trend("kw mid steady2", "steady", false));
		when(apifyGoogleClient.fetchGoogleTrends("kw mid steady3"))
				.thenReturn(trend("kw mid steady3", "steady", false));

		when(repository.count()).thenReturn(6L);

		service.refresh();

		// Max 3 keywords per Etsy call
		assertEquals(List.of(3, 3, 3, 3, 2), etsyBatchSizes);

		// Max 9 Google Trends calls (the 2 lowest-view candidates were ranked 10th and 11th so skipped)
		verify(apifyGoogleClient, times(9)).fetchGoogleTrends(anyString());
		verify(apifyGoogleClient, never()).fetchGoogleTrends("kw low1");
		verify(apifyGoogleClient, never()).fetchGoogleTrends("kw low2");

		// Replaced old rows in one transaction
		verify(repository).deleteAllInBatch();
		ArgumentCaptor<List<RelayTrendingIdea>> savedCaptor = ArgumentCaptor.forClass(List.class);
		verify(repository).saveAll(savedCaptor.capture());

		List<RelayTrendingIdea> saved = savedCaptor.getValue();
		assertEquals(6, saved.size());

		// Rising first (views desc), then steady/unknown (views desc), declining pushed out
		assertEquals("Top rising sampled idea", saved.get(0).getTitle());
		assertEquals(1, saved.get(0).getRank());
		assertEquals(2_400_000L, saved.get(0).getViews());
		assertNull(saved.get(0).getListings());
		assertEquals("rising", saved.get(0).getTrendDirection());

		assertEquals("Second rising real idea", saved.get(1).getTitle());
		assertEquals(2, saved.get(1).getRank());
		assertEquals(1_500_000L, saved.get(1).getViews());
		assertEquals(4_100, saved.get(1).getListings());

		assertEquals("Top steady unknown count", saved.get(2).getTitle());
		assertEquals(2_000_000L, saved.get(2).getViews());
		assertNull(saved.get(2).getListings());

		assertEquals("Unknown trend idea", saved.get(3).getTitle());
		assertEquals(1_200_000L, saved.get(3).getViews());
		assertNull(saved.get(3).getListings());
		assertNull(saved.get(3).getTrendDirection());

		assertEquals("Error trend idea", saved.get(4).getTitle());
		assertEquals(900_000L, saved.get(4).getViews());
		assertEquals(1_500, saved.get(4).getListings());
		assertNull(saved.get(4).getTrendDirection());

		assertEquals("Mid steady idea", saved.get(5).getTitle());
		assertEquals(6, saved.get(5).getRank());
		assertEquals(800_000L, saved.get(5).getViews());
		assertEquals(NOW, saved.get(5).getBatchAt());
	}

	@Test
	@SuppressWarnings("unchecked")
	void acceptsUnknownAndSampledListingCountsWithoutShowingThemAsListings() {
		when(youTubeClient.fetchRecentVideos()).thenReturn(List.of(new VideoSignal("Tips", 500_000L, "crafts")));
		List<IdeaCandidate> candidates = List.of(
				new IdeaCandidate("Unknown count planner", "unknown count planner", 900_000L),
				new IdeaCandidate("Sampled null count guide", "sampled null guide", 700_000L),
				new IdeaCandidate("Sampled numeric count checklist", "sampled num checklist", 500_000L));
		when(llmService.generateCandidates(anyList())).thenReturn(candidates);
		when(marketResearchService.searchMarketplaceKeywords(anyList())).thenReturn(Map.of(
				"unknown count planner", etsy("unknown count planner", null, "8.00", "USD", false),
				"sampled null guide", etsy("sampled null guide", null, "5.00", "USD", true),
				"sampled num checklist", etsy("sampled num checklist", 500, "6.00", "USD", true)));
		when(apifyGoogleClient.isConfigured()).thenReturn(false);
		when(repository.count()).thenReturn(0L);

		service.refresh();

		ArgumentCaptor<List<RelayTrendingIdea>> savedCaptor = ArgumentCaptor.forClass(List.class);
		verify(repository).saveAll(savedCaptor.capture());
		List<RelayTrendingIdea> saved = savedCaptor.getValue();
		assertEquals(3, saved.size());
		for (RelayTrendingIdea row : saved) {
			assertNull(row.getListings(), "Unknown or sampled listing count must be stored as null");
		}

		when(repository.findAllByOrderByRankAsc()).thenReturn(saved);
		TrendingIdeasResponse response = service.getTrendingIdeas();
		assertEquals(3, response.ideas().size());
		assertEquals("900K YouTube views · usually around $8", response.ideas().get(0).stats());
		assertEquals("700K YouTube views · usually around $5", response.ideas().get(1).stats());
		assertEquals("500K YouTube views · usually around $6", response.ideas().get(2).stats());
		for (var item : response.ideas()) {
			assertFalse(item.stats().contains("listings"));
			assertFalse(item.stats().contains("25"));
		}
	}

	@Test
	void geminiFailureKeepsOldListAndAllowsLaterRunToSucceed() {
		when(youTubeClient.fetchRecentVideos()).thenReturn(List.of(new VideoSignal("Tips", 500_000L, "crafts")));
		when(llmService.generateCandidates(anyList()))
				.thenThrow(new BusinessRuleException("Gemini quota exceeded"));
		when(repository.count()).thenReturn(6L);

		// First run fails in Gemini: must not throw, must keep old list, must release running flag
		service.refresh();

		verify(repository, never()).deleteAllInBatch();
		verify(repository, never()).saveAll(anyList());
		verifyNoInteractions(marketResearchService, apifyGoogleClient);

		// Later run succeeds
		reset(llmService);
		when(llmService.isConfigured()).thenReturn(true);
		setupSimpleCandidates(6);
		when(repository.count()).thenReturn(6L);

		service.refresh();

		verify(repository, times(1)).deleteAllInBatch();
		verify(repository, times(1)).saveAll(anyList());
	}

	@Test
	void keepsPreviousListWhenFewerThanSixGoodIdeas() {
		setupSimpleCandidates(5);
		when(repository.count()).thenReturn(6L);

		service.refresh();

		verify(repository, never()).deleteAllInBatch();
		verify(repository, never()).saveAll(anyList());
	}

	@Test
	@SuppressWarnings("unchecked")
	void savesFirstListWhenBetweenThreeAndFiveGoodIdeas() {
		setupSimpleCandidates(4);
		when(repository.count()).thenReturn(0L);

		service.refresh();

		verify(repository, never()).deleteAllInBatch();
		ArgumentCaptor<List<RelayTrendingIdea>> savedCaptor = ArgumentCaptor.forClass(List.class);
		verify(repository).saveAll(savedCaptor.capture());
		assertEquals(4, savedCaptor.getValue().size());
	}

	@Test
	void doesNotSaveFirstListWhenFewerThanThreeGoodIdeas() {
		setupSimpleCandidates(2);
		when(repository.count()).thenReturn(0L);

		service.refresh();

		verify(repository, never()).saveAll(anyList());
	}

	private void setupSimpleCandidates(int count) {
		when(youTubeClient.fetchRecentVideos()).thenReturn(List.of(new VideoSignal("Tips", 5000, "crafts")));
		List<IdeaCandidate> candidates = new ArrayList<>();
		Map<String, EtsyKeywordResult> map = new LinkedHashMap<>();
		for (int i = 1; i <= count; i++) {
			String kw = "craft planner " + i;
			candidates.add(new IdeaCandidate("Craft planner guide " + i, kw, 100_000L * i));
			map.put(kw, etsy(kw, 100 * i, "9.00", "USD", false));
		}
		when(llmService.generateCandidates(anyList())).thenReturn(candidates);
		when(marketResearchService.searchMarketplaceKeywords(anyList())).thenAnswer(inv -> {
			List<String> batch = inv.getArgument(0);
			Map<String, EtsyKeywordResult> out = new LinkedHashMap<>();
			for (String kw : batch) {
				if (map.containsKey(kw)) {
					out.put(kw, map.get(kw));
				}
			}
			return out;
		});
		when(apifyGoogleClient.isConfigured()).thenReturn(false);
	}

	@Test
	void doesNotOverlapConcurrentRuns() throws Exception {
		CountDownLatch entered = new CountDownLatch(1);
		CountDownLatch release = new CountDownLatch(1);

		when(youTubeClient.fetchRecentVideos()).thenAnswer(inv -> {
			entered.countDown();
			release.await(5, TimeUnit.SECONDS);
			return List.of();
		});

		Thread first = new Thread(service::refresh);
		first.start();
		assertTrue(entered.await(5, TimeUnit.SECONDS));

		// Second overlapping call returns immediately without calling YouTube
		service.refresh();

		release.countDown();
		first.join(5_000);

		verify(youTubeClient, times(1)).fetchRecentVideos();
	}

	@Test
	void refreshIfDueRespectsSixDaysTwelveHoursInterval() {
		RelayTrendingIdea recent = new RelayTrendingIdea();
		recent.setBatchAt(NOW.minus(Duration.ofDays(6).plusHours(11)));
		when(repository.findTopByOrderByBatchAtDesc()).thenReturn(Optional.of(recent));

		service.refreshIfDue();
		verify(youTubeClient, never()).fetchRecentVideos();

		RelayTrendingIdea stale = new RelayTrendingIdea();
		stale.setBatchAt(NOW.minus(Duration.ofDays(6).plusHours(13)));
		when(repository.findTopByOrderByBatchAtDesc()).thenReturn(Optional.of(stale));
		when(youTubeClient.fetchRecentVideos()).thenReturn(List.of());

		service.refreshIfDue();
		verify(youTubeClient, times(1)).fetchRecentVideos();
	}

	@Test
	void refreshIfDueRunsWhenListIsEmpty() {
		when(repository.findTopByOrderByBatchAtDesc()).thenReturn(Optional.empty());
		when(youTubeClient.fetchRecentVideos()).thenReturn(List.of());

		service.refreshIfDue();

		verify(youTubeClient, times(1)).fetchRecentVideos();
	}

	@Test
	void startupRunsOnDaemonThreadWhenEmptyAndSkipsWhenNotEmpty() throws Exception {
		RelayTrendingIdea existing = new RelayTrendingIdea();
		existing.setBatchAt(NOW);
		when(repository.findTopByOrderByBatchAtDesc()).thenReturn(Optional.of(existing));

		service.onApplicationReady();
		verify(youTubeClient, never()).fetchRecentVideos();

		// Now empty: runs on a daemon thread and swallows any exception
		when(repository.findTopByOrderByBatchAtDesc()).thenReturn(Optional.empty());
		CountDownLatch called = new CountDownLatch(1);
		AtomicBoolean wasDaemon = new AtomicBoolean(false);
		when(youTubeClient.fetchRecentVideos()).thenAnswer(inv -> {
			wasDaemon.set(Thread.currentThread().isDaemon());
			called.countDown();
			throw new RuntimeException("simulated startup failure");
		});

		service.onApplicationReady();

		assertTrue(called.await(5, TimeUnit.SECONDS));
		assertTrue(wasDaemon.get(), "Startup refresh must run on a daemon thread");
	}

	@Test
	void stopsImmediatelyWhenRequiredKeysAreMissing() {
		when(youTubeClient.isConfigured()).thenReturn(false);
		service.refresh();
		verify(youTubeClient, never()).fetchRecentVideos();
		verify(llmService, never()).generateCandidates(anyList());
		verifyNoInteractions(marketResearchService, apifyGoogleClient);

		when(youTubeClient.isConfigured()).thenReturn(true);
		when(llmService.isConfigured()).thenReturn(false);
		service.refresh();
		verify(youTubeClient, never()).fetchRecentVideos();
		verify(llmService, never()).generateCandidates(anyList());
		verifyNoInteractions(marketResearchService, apifyGoogleClient);
	}

	@Test
	void formatsStatsTextCases() {
		assertEquals(
				"Searches rising · 2.4M YouTube views · 4,100 listings · usually around $5",
				TrendingIdeaService.formatStats(2_400_000L, 4_100, new BigDecimal("5.20"), "USD", "rising"));

		assertEquals(
				"Steady searches · 850K YouTube views · 620 listings · usually around $9",
				TrendingIdeaService.formatStats(850_000L, 620, new BigDecimal("9.20"), "USD", "steady"));

		assertEquals(
				"Steady searches · 850K YouTube views · usually around 5 EUR",
				TrendingIdeaService.formatStats(850_000L, null, new BigDecimal("5.10"), "eur", "steady"));

		assertEquals(
				"9,400 YouTube views · usually around $1",
				TrendingIdeaService.formatStats(9_400L, null, new BigDecimal("0.40"), "USD", "declining"));

		assertEquals(
				"2M YouTube views · 4,100 listings",
				TrendingIdeaService.formatStats(2_000_000L, 4_100, new BigDecimal("12.00"), null, null));
	}

	@Test
	void formatsViewsBoundaries() {
		assertEquals("2.4M YouTube views", TrendingIdeaService.formatViews(2_400_000L));
		assertEquals("2M YouTube views", TrendingIdeaService.formatViews(2_000_000L));
		assertEquals("1M YouTube views", TrendingIdeaService.formatViews(1_040_000L));
		assertEquals("1M YouTube views", TrendingIdeaService.formatViews(999_600L));
		assertEquals("850K YouTube views", TrendingIdeaService.formatViews(850_000L));
		assertEquals("10K YouTube views", TrendingIdeaService.formatViews(10_000L));
		assertEquals("9,999 YouTube views", TrendingIdeaService.formatViews(9_999L));
		assertEquals("9,400 YouTube views", TrendingIdeaService.formatViews(9_400L));
	}

	@Test
	void controllerAndServiceReturnEmptyAndFilledResponsesFromDbOnly() {
		TrendingIdeaController controller = new TrendingIdeaController(service);

		when(repository.findAllByOrderByRankAsc()).thenReturn(List.of());
		ApiResponse<TrendingIdeasResponse> emptyResp = controller.getTrendingIdeas();
		assertTrue(emptyResp.isSuccess());
		assertNotNull(emptyResp.getData());
		assertTrue(emptyResp.getData().ideas().isEmpty());
		assertNull(emptyResp.getData().updatedAt());

		RelayTrendingIdea row1 = new RelayTrendingIdea();
		row1.setRank(1);
		row1.setTitle("Reactive-dog walking guides");
		row1.setKeyword("reactive dog guide");
		row1.setViews(2_400_000L);
		row1.setListings(null);
		row1.setMedianPrice(new BigDecimal("9.10"));
		row1.setCurrency("USD");
		row1.setTrendDirection("rising");
		row1.setBatchAt(NOW);

		RelayTrendingIdea row2 = new RelayTrendingIdea();
		row2.setRank(2);
		row2.setTitle("Weekly family meal planners");
		row2.setKeyword("family meal planner");
		row2.setViews(850_000L);
		row2.setListings(4_100);
		row2.setMedianPrice(new BigDecimal("7.40"));
		row2.setCurrency("EUR");
		row2.setTrendDirection("steady");
		row2.setBatchAt(NOW);

		when(repository.findAllByOrderByRankAsc()).thenReturn(List.of(row1, row2));
		ApiResponse<TrendingIdeasResponse> filledResp = controller.getTrendingIdeas();
		assertTrue(filledResp.isSuccess());
		assertEquals(2, filledResp.getData().ideas().size());
		assertEquals("Reactive-dog walking guides", filledResp.getData().ideas().get(0).title());
		assertEquals("Searches rising · 2.4M YouTube views · usually around $9",
				filledResp.getData().ideas().get(0).stats());
		assertEquals("Weekly family meal planners", filledResp.getData().ideas().get(1).title());
		assertEquals("Steady searches · 850K YouTube views · 4,100 listings · usually around 7 EUR",
				filledResp.getData().ideas().get(1).stats());
		assertEquals(NOW, filledResp.getData().updatedAt());

		verifyNoInteractions(youTubeClient, llmService, marketResearchService, apifyGoogleClient);
	}
}
