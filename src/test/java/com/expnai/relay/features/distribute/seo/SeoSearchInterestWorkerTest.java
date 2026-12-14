package com.expnai.relay.features.distribute.seo;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

import com.expnai.relay.domain.entity.RelayChannel;
import com.expnai.relay.domain.entity.RelayProduct;
import com.expnai.relay.domain.repository.RelayChannelRepository;
import com.expnai.relay.features.market.ApifyGoogleMarketClient;
import com.expnai.relay.features.market.MarketResearchPack.GoogleTrendsResult;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

class SeoSearchInterestWorkerTest {

	private RelayChannelRepository channels;
	private ApifyGoogleMarketClient apify;
	private ObjectMapper objectMapper;
	private SeoSearchInterestWorker worker;

	private RelayProduct product;
	private RelayChannel channel;

	@BeforeEach
	void setUp() {
		channels = mock(RelayChannelRepository.class);
		apify = mock(ApifyGoogleMarketClient.class);
		objectMapper = new ObjectMapper();
		PlatformTransactionManager txManager = mock(PlatformTransactionManager.class);
		when(txManager.getTransaction(any())).thenReturn(mock(TransactionStatus.class));
		worker = new SeoSearchInterestWorker(
				channels, apify, objectMapper, new TransactionTemplate(txManager));

		product = new RelayProduct();
		product.setId(9L);
		channel = new RelayChannel();
		channel.setId(4L);
		channel.setProduct(product);
		channel.setChannelType("seo");
		channel.setEnabled(true);
		channel.setSettingsJson("""
				{"titleVariants":[{"id":"A","title":"Quiet desks","active":false},{"id":"B","title":"The quiet desk rule","active":true}]}
				""");
		when(channels.findByProductIdAndChannelTypeIgnoreCase(9L, "seo")).thenReturn(Optional.of(channel));
		when(channels.findById(4L)).thenReturn(Optional.of(channel));
		when(channels.save(any())).thenAnswer(inv -> inv.getArgument(0));
	}

	@Test
	void titleBGetsItsOwnScoreOnceItGoesLive() throws Exception {
		channel.setSettingsJson("""
				{"abTest":{"phase":"A"},"titleVariants":[{"id":"A","title":"Quiet desks","active":true},{"id":"B","title":"The quiet desk rule","active":false}]}
				""");
		when(apify.fetchGoogleTrends("Quiet desks")).thenReturn(trend("Quiet desks", 42));

		worker.refreshIfStale(9L);

		assertEquals(42, lastSavedSettings().path("titleInterest").path("A").path("score").asInt());
		verify(apify, never()).fetchGoogleTrends("The quiet desk rule");

		channel.setSettingsJson(channel.getSettingsJson().replace("\"phase\":\"A\"", "\"phase\":\"B\""));
		when(apify.fetchGoogleTrends("The quiet desk rule")).thenReturn(trend("The quiet desk rule", 7));

		worker.refreshIfStale(9L);

		JsonNode interest = lastSavedSettings().path("titleInterest");
		assertEquals(42, interest.path("A").path("score").asInt());
		assertEquals(7, interest.path("B").path("score").asInt());
		verify(apify, times(1)).fetchGoogleTrends("Quiet desks");
	}

	@Test
	void refreshKeepsPreviousScoreWhenTrendsFails() throws Exception {
		channel.setSettingsJson("""
				{"titleInterest":{"A":{"title":"Quiet desks","score":40,"at":"2020-01-01T00:00:00Z"}},"titleVariants":[{"id":"A","title":"Quiet desks","active":true}]}
				""");
		when(apify.fetchGoogleTrends("Quiet desks"))
				.thenThrow(new IllegalStateException("Apify account lacks credits (HTTP 402)"));

		worker.refreshIfStale(9L);

		JsonNode stored = lastSavedSettings().path("titleInterest").path("A");
		assertEquals(40, stored.path("score").asInt());
		assertEquals("Apify account lacks credits (HTTP 402)", stored.path("error").asText());
		assertEquals("2020-01-01T00:00:00Z", stored.path("at").asText());
	}

	@Test
	void refreshSkipsAFreshScore() {
		channel.setSettingsJson("""
				{"titleInterest":{"A":{"title":"Quiet desks","score":55,"at":"%s"}},"titleVariants":[{"id":"A","title":"Quiet desks","active":true}]}
				""".formatted(Instant.now().truncatedTo(ChronoUnit.SECONDS).toString()));

		worker.refreshIfStale(9L);

		verify(apify, never()).fetchGoogleTrends(any());
	}

	@Test
	void longTitleFallsBackToAShorterTrendsPhrase() throws Exception {
		channel.setSettingsJson("""
				{"titleVariants":[{"id":"A","title":"I help Engineering Leads orchestrate autonomous coding agent swarms","active":true}]}
				""");
		when(apify.fetchGoogleTrends("I help Engineering Leads orchestrate autonomous coding agent swarms"))
				.thenThrow(new IllegalStateException("Apify Google Trends returned no timeline data for \"phrase\""));
		when(apify.fetchGoogleTrends("coding agent swarms")).thenReturn(trend("coding agent swarms", 35));

		worker.refreshIfStale(9L);

		JsonNode stored = lastSavedSettings().path("titleInterest").path("A");
		assertEquals(35, stored.path("score").asInt());
		assertEquals("coding agent swarms", stored.path("keyword").asText());
		assertFalse(stored.has("error"));
	}

	private static GoogleTrendsResult trend(String keyword, int latest) {
		return new GoogleTrendsResult(keyword, 20, latest, 80, "steady", "Jan – Dec", "2026-12-01");
	}

	private JsonNode lastSavedSettings() throws Exception {
		ArgumentCaptor<RelayChannel> captor = ArgumentCaptor.forClass(RelayChannel.class);
		verify(channels, org.mockito.Mockito.atLeastOnce()).save(captor.capture());
		RelayChannel saved = captor.getValue();
		return objectMapper.readTree(saved.getSettingsJson());
	}
}
