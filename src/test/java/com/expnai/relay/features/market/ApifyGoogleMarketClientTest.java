package com.expnai.relay.features.market;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Flow;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import com.expnai.relay.common.exception.BusinessRuleException;
import com.expnai.relay.features.market.MarketResearchPack.EtsyKeywordResult;
import com.expnai.relay.features.market.MarketResearchPack.GoogleSearchResult;
import com.expnai.relay.features.market.MarketResearchPack.GoogleTrendsResult;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

class ApifyGoogleMarketClientTest {

	private static final String FAKE_TOKEN = "apify_api_secret_test_token_12345";
	private static final String BASE_URL = "https://apify.test/v2/acts/";

	private final ObjectMapper objectMapper = new ObjectMapper();

	private HttpResponse<String> mockResponse(int statusCode, String body) {
		return new HttpResponse<>() {
			@Override
			public int statusCode() {
				return statusCode;
			}

			@Override
			public HttpRequest request() {
				return null;
			}

			@Override
			public Optional<HttpResponse<String>> previousResponse() {
				return Optional.empty();
			}

			@Override
			public java.net.http.HttpHeaders headers() {
				return java.net.http.HttpHeaders.of(java.util.Map.of(), (a, b) -> true);
			}

			@Override
			public String body() {
				return body;
			}

			@Override
			public Optional<javax.net.ssl.SSLSession> sslSession() {
				return Optional.empty();
			}

			@Override
			public java.net.URI uri() {
				return java.net.URI.create(BASE_URL);
			}

			@Override
			public HttpClient.Version version() {
				return HttpClient.Version.HTTP_1_1;
			}
		};
	}

	private String readBody(HttpRequest request) {
		HttpRequest.BodyPublisher publisher = request.bodyPublisher().orElseThrow();
		StringBuilder sb = new StringBuilder();
		publisher.subscribe(new Flow.Subscriber<>() {
			@Override
			public void onSubscribe(Flow.Subscription subscription) {
				subscription.request(Long.MAX_VALUE);
			}

			@Override
			public void onNext(ByteBuffer item) {
				byte[] bytes = new byte[item.remaining()];
				item.get(bytes);
				sb.append(new String(bytes, StandardCharsets.UTF_8));
			}

			@Override
			public void onError(Throwable throwable) {
				throw new RuntimeException(throwable);
			}

			@Override
			public void onComplete() {
			}
		});
		return sb.toString();
	}

	@Test
	@SuppressWarnings("unchecked")
	void searchSendsExpectedApifyRequestAndMapsPublishedOutputSchema() throws Exception {
		HttpClient http = mock(HttpClient.class);
		String longTitle = "A Very Long Organic Result Title That Exceeds Seventy Five Characters Easily For Truncation Verification";
		String fixture = """
				[
				  {
				    "searchQuery": { "term": "dog boarding checklist", "countryCode": "US", "languageCode": "en" },
				    "resultsTotal": 148000,
				    "organicResults": [
				      { "title": "%s", "url": "https://example.com/1", "position": 1 },
				      { "title": "Ultimate Dog Boarding Packing List", "url": "https://example.com/2", "position": 2 },
				      { "title": "Dog Boarding Prep Guide", "url": "https://example.com/3", "position": 3 },
				      { "title": "First Time Boarding Your Dog", "url": "https://example.com/4", "position": 4 },
				      { "title": "Fifth Title Should Be Ignored", "url": "https://example.com/5", "position": 5 }
				    ],
				    "relatedQueries": [
				      { "title": "dog boarding checklist pdf" },
				      { "title": "what to pack for dog boarding" },
				      { "title": "dog boarding anxiety tips" },
				      { "title": "overnight dog boarding prep" },
				      { "title": "dog kennel checklist" },
				      { "title": "sixth related query ignored" }
				    ]
				  }
				]
				""".formatted(longTitle);
		when(http.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class)))
				.thenReturn(mockResponse(200, fixture));

		ApifyGoogleMarketClient client = new ApifyGoogleMarketClient(
				objectMapper, BASE_URL, FAKE_TOKEN,
				"apify~google-search-scraper", "apify~google-trends-scraper", 90, http);

		GoogleSearchResult result = client.searchGoogle("dog boarding checklist");

		ArgumentCaptor<HttpRequest> reqCap = ArgumentCaptor.forClass(HttpRequest.class);
		verify(http).send(reqCap.capture(), any(HttpResponse.BodyHandler.class));
		HttpRequest sent = reqCap.getValue();

		// Auth via header, never in URI
		assertEquals("Bearer " + FAKE_TOKEN, sent.headers().firstValue("Authorization").orElse(""));
		assertFalse(sent.uri().toString().contains(FAKE_TOKEN));
		assertEquals(BASE_URL + "apify~google-search-scraper/run-sync-get-dataset-items?timeout=90", sent.uri().toString());

		// Request payload disables paid add-ons and bounds to 1 page / 10 results
		JsonNode payload = objectMapper.readTree(readBody(sent));
		assertEquals("dog boarding checklist", payload.path("queries").asText());
		assertEquals(1, payload.path("maxPagesPerQuery").asInt());
		assertEquals(10, payload.path("resultsPerPage").asInt());
		assertEquals("us", payload.path("countryCode").asText());
		assertEquals("en", payload.path("languageCode").asText());
		assertFalse(payload.path("includeUnfilteredResults").asBoolean());
		assertFalse(payload.path("saveHtml").asBoolean());
		assertFalse(payload.path("saveHtmlToKeyValueStore").asBoolean());
		assertFalse(payload.path("includeIcons").asBoolean());
		assertEquals("aiModeOff", payload.path("aiMode").asText());

		// Parsed output
		assertEquals("dog boarding checklist", result.keyword());
		assertEquals(148000L, result.totalResults());
		assertEquals(4, result.topTitles().size());
		assertTrue(result.topTitles().get(0).endsWith("…"));
		assertEquals(76, result.topTitles().get(0).length());
		assertEquals(5, result.relatedQueries().size());
		assertFalse(result.relatedQueries().contains("sixth related query ignored"));
		assertNotNull(result.queriedAt());
	}

	@Test
	@SuppressWarnings("unchecked")
	void searchLeavesTotalResultsZeroWhenActorOmitsResultsTotal() throws Exception {
		HttpClient http = mock(HttpClient.class);
		String fixture = """
				[
				  {
				    "organicResults": [
				      { "title": "Dog Boarding Checklist Printable" }
				    ],
				    "relatedQueries": [
				      { "title": "dog boarding tips" }
				    ]
				  }
				]
				""";
		when(http.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class)))
				.thenReturn(mockResponse(200, fixture));

		ApifyGoogleMarketClient client = new ApifyGoogleMarketClient(
				objectMapper, BASE_URL, FAKE_TOKEN,
				"apify~google-search-scraper", "apify~google-trends-scraper", 60, http);

		GoogleSearchResult result = client.searchGoogle("dog boarding checklist");
		assertEquals(0L, result.totalResults());
		assertEquals(List.of("Dog Boarding Checklist Printable"), result.topTitles());
		assertEquals(List.of("dog boarding tips"), result.relatedQueries());
	}

	@Test
	@SuppressWarnings("unchecked")
	void searchRejectsEmptyOrUnusableDataset() throws Exception {
		HttpClient http = mock(HttpClient.class);
		when(http.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class)))
				.thenReturn(mockResponse(200, "[]"));

		ApifyGoogleMarketClient client = new ApifyGoogleMarketClient(
				objectMapper, BASE_URL, FAKE_TOKEN,
				"apify~google-search-scraper", "apify~google-trends-scraper", 60, http);

		IllegalStateException ex = assertThrows(IllegalStateException.class, () -> client.searchGoogle("dog boarding"));
		assertTrue(ex.getMessage().toLowerCase().contains("no usable results"));
	}

	@Test
	@SuppressWarnings("unchecked")
	void searchRejectsRelatedQueriesWithoutOrganicResultsOrTotal() throws Exception {
		HttpClient http = mock(HttpClient.class);
		String fixture = """
				[
				  {
				    "organicResults": [],
				    "relatedQueries": [
				      { "title": "dog boarding checklist pdf" }
				    ]
				  }
				]
				""";
		when(http.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class)))
				.thenReturn(mockResponse(200, fixture));

		ApifyGoogleMarketClient client = new ApifyGoogleMarketClient(
				objectMapper, BASE_URL, FAKE_TOKEN,
				"apify~google-search-scraper", "apify~google-trends-scraper", 60, http);

		IllegalStateException ex = assertThrows(IllegalStateException.class, () -> client.searchGoogle("dog boarding"));
		assertTrue(ex.getMessage().toLowerCase().contains("no usable results"));
	}

	@Test
	@SuppressWarnings("unchecked")
	void searchNormalizesNewlinesToPreventMultipleApifyQueries() throws Exception {
		HttpClient http = mock(HttpClient.class);
		String fixture = """
				[
				  {
				    "organicResults": [
				      { "title": "Dog Boarding Checklist PDF" }
				    ]
				  }
				]
				""";
		when(http.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class)))
				.thenReturn(mockResponse(200, fixture));

		ApifyGoogleMarketClient client = new ApifyGoogleMarketClient(
				objectMapper, BASE_URL, FAKE_TOKEN,
				"apify~google-search-scraper", "apify~google-trends-scraper", 60, http);

		GoogleSearchResult result = client.searchGoogle("dog boarding\nchecklist\r\npdf");

		ArgumentCaptor<HttpRequest> reqCap = ArgumentCaptor.forClass(HttpRequest.class);
		verify(http).send(reqCap.capture(), any(HttpResponse.BodyHandler.class));
		JsonNode payload = objectMapper.readTree(readBody(reqCap.getValue()));
		assertEquals("dog boarding checklist pdf", payload.path("queries").asText());
		assertFalse(payload.path("queries").asText().contains("\n"));
		assertFalse(payload.path("queries").asText().contains("\r"));
		assertEquals("dog boarding checklist pdf", result.keyword());
	}

	@Test
	@SuppressWarnings("unchecked")
	void trendsSendsExpectedApifyRequestAndParsesTimelineDistinguishingValidZeroFromMissing() throws Exception {
		HttpClient http = mock(HttpClient.class);
		// 6 valid points rising from 0..20 to 60..80, plus 1 missing point (hasData: [false]) that must be ignored
		String fixture = """
				[
				  {
				    "searchTerm": "dog boarding checklist",
				    "interestOverTime_timelineData": [
				      { "formattedAxisTime": "Jan 5, 2026", "value": [0], "hasData": [true] },
				      { "formattedAxisTime": "Jan 12, 2026", "value": [10], "hasData": [true] },
				      { "formattedAxisTime": "Jan 19, 2026", "value": [20], "hasData": [true] },
				      { "formattedAxisTime": "Jan 26, 2026", "value": [0], "hasData": [false] },
				      { "formattedAxisTime": "Feb 2, 2026", "value": [60], "hasData": [true] },
				      { "formattedAxisTime": "Feb 9, 2026", "value": [70], "hasData": [true] },
				      { "formattedAxisTime": "Feb 16, 2026", "value": [80], "hasData": [true] }
				    ]
				  }
				]
				""";
		when(http.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class)))
				.thenReturn(mockResponse(200, fixture));

		ApifyGoogleMarketClient client = new ApifyGoogleMarketClient(
				objectMapper, BASE_URL, FAKE_TOKEN,
				"apify~google-search-scraper", "apify~google-trends-scraper", 90, http);

		GoogleTrendsResult result = client.fetchGoogleTrends("dog boarding checklist");

		ArgumentCaptor<HttpRequest> reqCap = ArgumentCaptor.forClass(HttpRequest.class);
		verify(http).send(reqCap.capture(), any(HttpResponse.BodyHandler.class));
		HttpRequest sent = reqCap.getValue();

		assertEquals("Bearer " + FAKE_TOKEN, sent.headers().firstValue("Authorization").orElse(""));
		assertFalse(sent.uri().toString().contains(FAKE_TOKEN));
		assertEquals(BASE_URL + "apify~google-trends-scraper/run-sync-get-dataset-items?timeout=90", sent.uri().toString());

		JsonNode payload = objectMapper.readTree(readBody(sent));
		assertEquals(1, payload.path("searchTerms").size());
		assertEquals("dog boarding checklist", payload.path("searchTerms").get(0).asText());
		assertEquals("", payload.path("timeRange").asText());
		assertEquals("", payload.path("geo").asText());
		assertFalse(payload.path("isMultiple").asBoolean());
		assertTrue(payload.path("skipDebugScreen").asBoolean());

		// Valid points: [0, 10, 20, 60, 70, 80] => sum=240, avg=40, latest=80, peak=80, rising
		assertEquals("dog boarding checklist", result.keyword());
		assertEquals(40, result.avgInterest());
		assertEquals(80, result.latestInterest());
		assertEquals(80, result.peakInterest());
		assertEquals("rising", result.trendDirection());
		assertEquals("Jan 5, 2026 – Feb 16, 2026", result.dateRange());
	}

	@Test
	@SuppressWarnings("unchecked")
	void trendsRejectsTimelineWhenAllPointsHaveNoData() throws Exception {
		HttpClient http = mock(HttpClient.class);
		String fixture = """
				[
				  {
				    "searchTerm": "obscure query",
				    "interestOverTime_timelineData": [
				      { "formattedAxisTime": "Jan 5, 2026", "value": [0], "hasData": [false] },
				      { "formattedAxisTime": "Jan 12, 2026", "value": [0], "hasData": [false] }
				    ]
				  }
				]
				""";
		when(http.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class)))
				.thenReturn(mockResponse(200, fixture));

		ApifyGoogleMarketClient client = new ApifyGoogleMarketClient(
				objectMapper, BASE_URL, FAKE_TOKEN,
				"apify~google-search-scraper", "apify~google-trends-scraper", 60, http);

		IllegalStateException ex = assertThrows(IllegalStateException.class, () -> client.fetchGoogleTrends("obscure query"));
		assertTrue(ex.getMessage().toLowerCase().contains("timeline"));
	}

	@Test
	void missingTokenFailsFastWithoutHttpCall() throws Exception {
		HttpClient http = mock(HttpClient.class);
		ApifyGoogleMarketClient client = new ApifyGoogleMarketClient(
				objectMapper, BASE_URL, "",
				"apify~google-search-scraper", "apify~google-trends-scraper", 60, http);

		assertFalse(client.isConfigured());
		assertThrows(IllegalStateException.class, () -> client.searchGoogle("dog boarding"));
		assertThrows(IllegalStateException.class, () -> client.fetchGoogleTrends("dog boarding"));
		verify(http, never()).send(any(), any());
	}

	@Test
	@SuppressWarnings("unchecked")
	void authBillingTimeoutErrorsAreSanitizedAndNeverLeakToken() throws Exception {
		HttpClient http = mock(HttpClient.class);
		ApifyGoogleMarketClient client = new ApifyGoogleMarketClient(
				objectMapper, BASE_URL, FAKE_TOKEN,
				"apify~google-search-scraper", "apify~google-trends-scraper", 60, http);

		// 401 auth error that echoes token in body
		when(http.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class)))
				.thenReturn(mockResponse(401, "{\"error\":{\"message\":\"Invalid token " + FAKE_TOKEN + "\"}}"));
		IllegalStateException authEx = assertThrows(IllegalStateException.class, () -> client.searchGoogle("kw"));
		assertTrue(authEx.getMessage().contains("401"));
		assertFalse(authEx.getMessage().contains(FAKE_TOKEN));

		// 402 billing/credits error
		when(http.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class)))
				.thenReturn(mockResponse(402, "{\"error\":{\"message\":\"Monthly usage hard limit exceeded\"}}"));
		IllegalStateException billingEx = assertThrows(IllegalStateException.class, () -> client.fetchGoogleTrends("kw"));
		assertTrue(billingEx.getMessage().contains("402"));
		assertTrue(billingEx.getMessage().toLowerCase().contains("credit"));
		assertFalse(billingEx.getMessage().contains(FAKE_TOKEN));

		// Timeout
		when(http.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class)))
				.thenThrow(new HttpTimeoutException("request timed out"));
		IllegalStateException timeoutEx = assertThrows(IllegalStateException.class, () -> client.searchGoogle("kw"));
		assertTrue(timeoutEx.getMessage().toLowerCase().contains("timed out"));
		assertFalse(timeoutEx.getMessage().contains(FAKE_TOKEN));
	}

	@Test
	void orchestrationContinuesWithEtsyWhenApifyTokenMissingAndNeverMislabelsEtsy() {
		EtsyListingSearchClient etsy = mock(EtsyListingSearchClient.class);
		ApifyEtsySearchClient apifyEtsy = mock(ApifyEtsySearchClient.class);
		ApifyGoogleMarketClient apifyGoogle = mock(ApifyGoogleMarketClient.class);
		MarketplaceKeywordCache cache = mock(MarketplaceKeywordCache.class);

		EtsyKeywordResult etsyResult = new EtsyKeywordResult(
				"dog boarding checklist", 420, new BigDecimal("19.00"), new BigDecimal("9.00"),
				new BigDecimal("35.00"), "USD", List.of("Boarding Prep"), "2026-12-03", "etsy");
		when(cache.get("dog boarding checklist")).thenReturn(Optional.of(etsyResult));
		when(apifyGoogle.isConfigured()).thenReturn(false);

		MarketResearchService service = new MarketResearchService(etsy, apifyEtsy, apifyGoogle, cache);
		service.setMarketplaceProvider("auto");

		MarketResearchPack pack = service.research(List.of("dog boarding checklist"), null);

		assertTrue(pack.hasEtsy());
		assertFalse(pack.hasGoogle());
		assertFalse(pack.hasTrends());
		assertEquals(2, pack.missingProviders().size());
		assertTrue(pack.missingProviders().stream().anyMatch(m -> m.startsWith("Google Search via Apify")));
		assertTrue(pack.missingProviders().stream().anyMatch(m -> m.startsWith("Google Trends via Apify")));

		List<String> unavailable = pack.userFacingUnavailable();
		assertEquals(2, unavailable.size());
		assertTrue(unavailable.stream().noneMatch(u -> u.startsWith("Etsy")));
		assertTrue(unavailable.stream().anyMatch(u -> u.startsWith("Google Search")));
		assertTrue(unavailable.stream().anyMatch(u -> u.startsWith("Google Trends")));
	}

	@Test
	void orchestrationRecordsOnlyTheProviderWhereAllKeywordsFail() {
		EtsyListingSearchClient etsy = mock(EtsyListingSearchClient.class);
		ApifyEtsySearchClient apifyEtsy = mock(ApifyEtsySearchClient.class);
		ApifyGoogleMarketClient apifyGoogle = mock(ApifyGoogleMarketClient.class);
		MarketplaceKeywordCache cache = mock(MarketplaceKeywordCache.class);

		when(cache.get(any())).thenReturn(Optional.empty());
		when(etsy.isConfigured()).thenReturn(false);
		when(apifyEtsy.isConfigured()).thenReturn(false);
		when(apifyGoogle.isConfigured()).thenReturn(true);

		// Search fails for kw1, succeeds for kw2 => Google Search should NOT be marked unavailable
		when(apifyGoogle.searchGoogle("kw1")).thenThrow(new IllegalStateException("Apify actor returned empty dataset"));
		when(apifyGoogle.searchGoogle("kw2")).thenReturn(new GoogleSearchResult(
				"kw2", 50000L, List.of("Result 1"), List.of("related"), "2026-12-03"));
		// Trends fails for BOTH kw1 and kw2 => Google Trends MUST be marked unavailable
		when(apifyGoogle.fetchGoogleTrends(any())).thenThrow(new IllegalStateException("Apify account lacks credits (HTTP 402)"));

		MarketResearchService service = new MarketResearchService(etsy, apifyEtsy, apifyGoogle, cache);
		service.setMarketplaceProvider("auto");

		MarketResearchPack pack = service.research(List.of("kw1", "kw2"), null);

		assertFalse(pack.hasEtsy());
		assertTrue(pack.hasGoogle());
		assertFalse(pack.hasTrends());
		assertEquals(1, pack.googleResults().size());
		assertTrue(pack.missingProviders().stream().noneMatch(m -> m.startsWith("Google Search via Apify")));
		assertTrue(pack.missingProviders().stream().anyMatch(m -> m.startsWith("Google Trends via Apify") && m.contains("billing")));
		assertTrue(pack.missingProviders().stream().anyMatch(m -> m.toLowerCase().contains("etsy") || m.toLowerCase().contains("marketplace")));
	}

	@Test
	void computeDirectionRejectsRisingWhenLatestIsFarBelowAverage() {
		// Early values ~60-80, recent window high, but last value is 2 (avg ≈ 59).
		// Window logic alone would say "rising", but reconciliation must override.
		List<Integer> values = List.of(60, 70, 80, 65, 75, 85, 70, 80, 2);
		String dir = ApifyGoogleMarketClient.computeDirection(values);
		assertFalse("rising".equals(dir),
				"latest 2 with avg ~59 must never be 'rising', got: " + dir);
		assertEquals("declining", dir);
	}

	@Test
	void computeDirectionPreservesPlainRisingDecliningAndSteady() {
		List<Integer> rising = List.of(10, 15, 20, 30, 40, 50, 60, 70);
		assertEquals("rising", ApifyGoogleMarketClient.computeDirection(rising));

		List<Integer> declining = List.of(80, 70, 60, 50, 40, 30, 20, 10);
		assertEquals("declining", ApifyGoogleMarketClient.computeDirection(declining));

		List<Integer> flat = List.of(50, 50, 50, 50, 50, 50, 50, 50);
		assertEquals("steady", ApifyGoogleMarketClient.computeDirection(flat));
	}

	@Test
	@SuppressWarnings("unchecked")
	void trendsParsingExcludesPartialLastPointFromLatestAvgAndDirection() throws Exception {
		HttpClient http = mock(HttpClient.class);
		// 7 complete points averaging ~59, then a partial point with value 2 that must be excluded.
		String fixture = """
				[
				  {
				    "searchTerm": "dog boarding checklist",
				    "interestOverTime_timelineData": [
				      { "formattedAxisTime": "Jan 5, 2026", "value": [55], "hasData": [true] },
				      { "formattedAxisTime": "Jan 12, 2026", "value": [60], "hasData": [true] },
				      { "formattedAxisTime": "Jan 19, 2026", "value": [65], "hasData": [true] },
				      { "formattedAxisTime": "Jan 26, 2026", "value": [58], "hasData": [true] },
				      { "formattedAxisTime": "Feb 2, 2026", "value": [62], "hasData": [true] },
				      { "formattedAxisTime": "Feb 9, 2026", "value": [57], "hasData": [true] },
				      { "formattedAxisTime": "Feb 16, 2026", "value": [60], "hasData": [true] },
				      { "formattedAxisTime": "Feb 23, 2026", "value": [2], "hasData": [true], "isPartial": true }
				    ]
				  }
				]
				""";
		when(http.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class)))
				.thenReturn(mockResponse(200, fixture));

		ApifyGoogleMarketClient client = new ApifyGoogleMarketClient(
				objectMapper, BASE_URL, FAKE_TOKEN,
				"apify~google-search-scraper", "apify~google-trends-scraper", 90, http);

		GoogleTrendsResult result = client.fetchGoogleTrends("dog boarding checklist");

		// Partial point excluded: latest should be 60 (last complete), not 2.
		assertEquals(60, result.latestInterest());
		// Avg of complete points only (not dragged down by partial 2).
		assertTrue(result.avgInterest() > 40,
				"avg should reflect complete points only, got: " + result.avgInterest());
		// Direction must not be "rising" when latest ~ avg.
		assertFalse("rising".equals(result.trendDirection()),
				"direction should not be rising with latest≈avg, got: " + result.trendDirection());
		// Date range should end at the last complete point, not the partial one.
		assertTrue(result.dateRange().contains("Feb 16, 2026"));
		assertFalse(result.dateRange().contains("Feb 23, 2026"));
	}

	@Test
	void orchestrationThrowsBusinessRuleExceptionWhenAllProvidersFail() {
		EtsyListingSearchClient etsy = mock(EtsyListingSearchClient.class);
		ApifyEtsySearchClient apifyEtsy = mock(ApifyEtsySearchClient.class);
		ApifyGoogleMarketClient apifyGoogle = mock(ApifyGoogleMarketClient.class);
		MarketplaceKeywordCache cache = mock(MarketplaceKeywordCache.class);

		when(cache.get(any())).thenReturn(Optional.empty());
		when(etsy.isConfigured()).thenReturn(false);
		when(apifyEtsy.isConfigured()).thenReturn(false);
		when(apifyGoogle.isConfigured()).thenReturn(true);
		when(apifyGoogle.searchGoogle(any())).thenThrow(new IllegalStateException("HTTP 401 unauthorized"));
		when(apifyGoogle.fetchGoogleTrends(any())).thenThrow(new IllegalStateException("HTTP 401 unauthorized"));

		MarketResearchService service = new MarketResearchService(etsy, apifyEtsy, apifyGoogle, cache);
		service.setMarketplaceProvider("auto");

		AtomicReference<String> lastProgress = new AtomicReference<>();
		BusinessRuleException ex = assertThrows(BusinessRuleException.class,
				() -> service.research(List.of("dog boarding"), lastProgress::set));
		assertTrue(ex.getMessage().contains("APIFY_TOKEN"));
		assertNotNull(lastProgress.get());
	}
}
