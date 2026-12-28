package com.expnai.relay.features.trending;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import com.expnai.relay.features.trending.TrendingYouTubeClient.SeedSearch;
import com.expnai.relay.features.trending.TrendingYouTubeClient.VideoSignal;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

class TrendingYouTubeClientTest {

	private static final String TEST_API_KEY = "AIzaSyTestSecretKey987654321";

	private final ObjectMapper objectMapper = new ObjectMapper();
	private HttpServer server;

	@AfterEach
	void tearDown() {
		if (server != null) {
			server.stop(0);
			server = null;
		}
	}

	private String startServer() throws IOException {
		server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		server.start();
		return "http://127.0.0.1:" + server.getAddress().getPort();
	}

	private static void respond(HttpExchange ex, int status, String body) throws IOException {
		byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
		ex.getResponseHeaders().set("Content-Type", "application/json");
		ex.sendResponseHeaders(status, bytes.length);
		try (OutputStream os = ex.getResponseBody()) {
			os.write(bytes);
		}
	}

	@Test
	void sendsKeyInHeaderNotUrlContinuesPastFailingSearchAndFetchesViewCounts() throws Exception {
		String baseUrl = startServer();
		List<String> requestUris = new CopyOnWriteArrayList<>();
		List<String> headerKeys = new CopyOnWriteArrayList<>();
		AtomicInteger searchCalls = new AtomicInteger();

		server.createContext("/search", ex -> {
			requestUris.add(ex.getRequestURI().toString());
			headerKeys.add(ex.getRequestHeaders().getFirst("X-Goog-Api-Key"));
			int call = searchCalls.incrementAndGet();
			if (call == 1) {
				respond(ex, 500, "{\"error\":{\"message\":\"backend error\"}}");
				return;
			}
			respond(ex, 200, """
					{
					  "items": [
					    { "id": { "videoId": "vidA" }, "snippet": { "title": "First" } },
					    { "id": { "videoId": "vidB" }, "snippet": { "title": "Second" } }
					  ]
					}
					""");
		});

		server.createContext("/videos", ex -> {
			requestUris.add(ex.getRequestURI().toString());
			headerKeys.add(ex.getRequestHeaders().getFirst("X-Goog-Api-Key"));
			respond(ex, 200, """
					{
					  "items": [
					    {
					      "id": "vidA",
					      "snippet": { "title": "Reactive Dog Walking &amp; Calm Tips" },
					      "statistics": { "viewCount": "125000" }
					    },
					    {
					      "id": "vidB",
					      "snippet": { "title": "Puppy Crate Schedule" },
					      "statistics": { "viewCount": "450000" }
					    }
					  ]
					}
					""");
		});

		List<SeedSearch> seeds = List.of(
				new SeedSearch("budgeting", "budgeting routine"),
				new SeedSearch("pet training", "dog training tips"));

		TrendingYouTubeClient client = new TrendingYouTubeClient(
				objectMapper, baseUrl, TEST_API_KEY, seeds, Duration.ofSeconds(5), null);

		List<VideoSignal> signals = client.fetchRecentVideos();

		assertEquals(2, signals.size());
		// Sorted by views descending
		assertEquals("Puppy Crate Schedule", signals.get(0).title());
		assertEquals(450_000L, signals.get(0).views());
		assertEquals("pet training", signals.get(0).area());

		assertEquals("Reactive Dog Walking & Calm Tips", signals.get(1).title());
		assertEquals(125_000L, signals.get(1).views());
		assertEquals("pet training", signals.get(1).area());

		assertEquals(3, requestUris.size());
		for (String uri : requestUris) {
			assertFalse(uri.contains("key="), "API key must never be in URL: " + uri);
			assertFalse(uri.contains(TEST_API_KEY), "API key value must never be in URL: " + uri);
		}
		for (String key : headerKeys) {
			assertEquals(TEST_API_KEY, key);
		}
		String searchUri = requestUris.get(0);
		assertTrue(searchUri.contains("part=snippet"));
		assertTrue(searchUri.contains("type=video"));
		assertTrue(searchUri.contains("order=viewCount"));
		assertTrue(searchUri.contains("publishedAfter="));
		assertTrue(searchUri.contains("relevanceLanguage=en"));
		assertTrue(searchUri.contains("safeSearch=strict"));
		assertTrue(searchUri.contains("maxResults=25"));
	}

	@Test
	void batchesVideosListInGroupsOfFifty() throws Exception {
		String baseUrl = startServer();
		List<Integer> batchSizes = new CopyOnWriteArrayList<>();

		server.createContext("/search", ex -> {
			String query = ex.getRequestURI().getQuery();
			int offset = query.contains("seed1") ? 0 : (query.contains("seed2") ? 25 : 50);
			StringBuilder items = new StringBuilder();
			for (int i = 0; i < 25; i++) {
				if (i > 0) {
					items.append(',');
				}
				items.append("{\"id\":{\"videoId\":\"v").append(offset + i).append("\"}}");
			}
			respond(ex, 200, "{\"items\":[" + items + "]}");
		});

		server.createContext("/videos", ex -> {
			String query = ex.getRequestURI().getQuery();
			String idParam = query.substring(query.indexOf("id=") + 3);
			String decoded = java.net.URLDecoder.decode(idParam, StandardCharsets.UTF_8);
			String[] ids = decoded.split(",");
			batchSizes.add(ids.length);
			StringBuilder items = new StringBuilder();
			for (int i = 0; i < ids.length; i++) {
				if (i > 0) {
					items.append(',');
				}
				items.append("{\"id\":\"").append(ids[i])
						.append("\",\"snippet\":{\"title\":\"Video ").append(ids[i])
						.append("\"},\"statistics\":{\"viewCount\":\"").append(1000 + i).append("\"}}");
			}
			respond(ex, 200, "{\"items\":[" + items + "]}");
		});

		List<SeedSearch> seeds = List.of(
				new SeedSearch("area1", "seed1"),
				new SeedSearch("area2", "seed2"),
				new SeedSearch("area3", "seed3"));

		TrendingYouTubeClient client = new TrendingYouTubeClient(
				objectMapper, baseUrl, TEST_API_KEY, seeds, Duration.ofSeconds(5), null);

		List<VideoSignal> signals = client.fetchRecentVideos();

		assertEquals(75, signals.size());
		assertEquals(List.of(50, 25), batchSizes);
	}

	@Test
	void returnsEmptyListWithoutCallingNetworkWhenUnconfigured() {
		TrendingYouTubeClient client = new TrendingYouTubeClient(
				objectMapper, "http://127.0.0.1:1", "", null, Duration.ofSeconds(1), null);
		assertFalse(client.isConfigured());
		assertNotNull(client.fetchRecentVideos());
		assertTrue(client.fetchRecentVideos().isEmpty());
	}
}
