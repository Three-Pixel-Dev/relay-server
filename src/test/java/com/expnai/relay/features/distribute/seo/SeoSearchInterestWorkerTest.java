package com.expnai.relay.features.distribute.seo;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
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

import com.expnai.relay.domain.entity.RelayBrand;
import com.expnai.relay.domain.entity.RelayChannel;
import com.expnai.relay.domain.entity.RelayProduct;
import com.expnai.relay.domain.repository.RelayBrandRepository;
import com.expnai.relay.domain.repository.RelayChannelRepository;
import com.expnai.relay.features.market.ApifyGoogleMarketClient;
import com.expnai.relay.features.market.MarketResearchPack.GoogleTrendsResult;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

class SeoSearchInterestWorkerTest {

	private RelayChannelRepository channels;
	private RelayBrandRepository brands;
	private ApifyGoogleMarketClient apify;
	private ObjectMapper objectMapper;
	private SeoSearchInterestWorker worker;

	private RelayProduct product;
	private RelayChannel channel;

	@BeforeEach
	void setUp() {
		channels = mock(RelayChannelRepository.class);
		brands = mock(RelayBrandRepository.class);
		apify = mock(ApifyGoogleMarketClient.class);
		objectMapper = new ObjectMapper();
		PlatformTransactionManager txManager = mock(PlatformTransactionManager.class);
		when(txManager.getTransaction(any())).thenReturn(mock(TransactionStatus.class));
		worker = new SeoSearchInterestWorker(
				channels, brands, apify, objectMapper, new TransactionTemplate(txManager));

		product = new RelayProduct();
		product.setId(9L);
		product.setName("Fallback name");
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
	void refreshStoresLatestInterestForTheActiveTitle() throws Exception {
		when(apify.fetchGoogleTrends("The quiet desk rule")).thenReturn(
				new GoogleTrendsResult("The quiet desk rule", 30, 42, 80, "rising", "Jan – Dec", "2026-12-01"));

		worker.refreshIfStale(9L);

		verify(apify).fetchGoogleTrends("The quiet desk rule");
		JsonNode stored = lastSavedSettings();
		assertEquals(42, stored.path("searchInterest").asInt());
		assertEquals("rising", stored.path("searchInterestDirection").asText());
		assertEquals("The quiet desk rule", stored.path("searchInterestKeyword").asText());
		assertFalse(stored.has("searchInterestError"));
		assertTrue(stored.has("searchInterestAt"));
	}

	@Test
	void refreshKeepsPreviousScoreWhenTrendsFails() throws Exception {
		channel.setSettingsJson("""
				{"searchInterest":40,"searchInterestDirection":"steady","searchInterestAt":"2020-01-01T00:00:00Z","titleVariants":[{"id":"A","title":"Quiet desks","active":true}]}
				""");
		when(apify.fetchGoogleTrends("Quiet desks"))
				.thenThrow(new IllegalStateException("Apify account lacks credits (HTTP 402)"));

		worker.refreshIfStale(9L);

		JsonNode stored = lastSavedSettings();
		assertEquals(40, stored.path("searchInterest").asInt());
		assertEquals("steady", stored.path("searchInterestDirection").asText());
		assertEquals("Apify account lacks credits (HTTP 402)", stored.path("searchInterestError").asText());
		assertEquals("2020-01-01T00:00:00Z", stored.path("searchInterestAt").asText());
	}

	@Test
	void refreshSkipsAFreshScore() {
		channel.setSettingsJson("""
				{"searchInterest":55,"searchInterestAt":"%s"}
				""".formatted(Instant.now().truncatedTo(ChronoUnit.SECONDS).toString()));

		worker.refreshIfStale(9L);

		verify(apify, never()).fetchGoogleTrends(any());
	}

	@Test
	void keywordFallsBackToBrandThenProductName() {
		channel.setSettingsJson("{}");
		RelayBrand brand = new RelayBrand();
		brand.setTitle("Brand title");
		when(brands.findByProductId(9L)).thenReturn(Optional.of(brand));
		assertEquals("Brand title", worker.resolveKeyword(channel));

		when(brands.findByProductId(9L)).thenReturn(Optional.empty());
		assertEquals("Fallback name", worker.resolveKeyword(channel));
	}

	@Test
	void longTitleFallsBackToAShorterTrendsPhrase() throws Exception {
		channel.setSettingsJson("""
				{"titleVariants":[{"id":"B","title":"I help Engineering Leads orchestrate autonomous coding agent swarms","active":true}]}
				""");
		when(apify.fetchGoogleTrends("I help Engineering Leads orchestrate autonomous coding agent swarms"))
				.thenThrow(new IllegalStateException("Apify Google Trends returned no timeline data for \"phrase\""));
		when(apify.fetchGoogleTrends("coding agent swarms"))
				.thenReturn(new GoogleTrendsResult("coding agent swarms", 20, 35, 40, "steady", "Jan – Dec", "2026-12-01"));

		worker.refreshIfStale(9L);

		JsonNode stored = lastSavedSettings();
		assertEquals(35, stored.path("searchInterest").asInt());
		assertEquals("coding agent swarms", stored.path("searchInterestKeyword").asText());
		assertFalse(stored.has("searchInterestError"));
	}

	private JsonNode lastSavedSettings() throws Exception {
		ArgumentCaptor<RelayChannel> captor = ArgumentCaptor.forClass(RelayChannel.class);
		verify(channels, org.mockito.Mockito.atLeastOnce()).save(captor.capture());
		RelayChannel saved = captor.getValue();
		return objectMapper.readTree(saved.getSettingsJson());
	}
}
