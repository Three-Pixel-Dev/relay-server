package com.expnai.relay.features.reach;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import com.expnai.relay.common.exception.BusinessRuleException;
import com.expnai.relay.features.reach.ReachPublishClient.ReachPublishResult;
import com.expnai.relay.features.reach.ReachPublishClient.TikTokPublishStatus;
import com.expnai.relay.features.reach.ReachTokenStore.Tokens;
import com.expnai.relay.features.reach.config.ReachProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

class ReachPublishClientTest {

	private final ObjectMapper objectMapper = new ObjectMapper();
	private HttpServer server;

	@AfterEach
	void tearDown() {
		if (server != null) {
			server.stop(0);
			server = null;
		}
	}

	private ReachPublishClient startLocalClient() throws IOException {
		server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		server.start();
		ReachProperties props = new ReachProperties();
		return new ReachPublishClient(props, objectMapper, "http://127.0.0.1:" + server.getAddress().getPort());
	}

	private static void respond(HttpExchange ex, int status, String body) throws IOException {
		byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
		ex.getResponseHeaders().set("Content-Type", "application/json");
		ex.sendResponseHeaders(status, bytes.length);
		try (OutputStream os = ex.getResponseBody()) {
			os.write(bytes);
		}
	}

	private static Tokens validTokens() {
		return new Tokens("tt_access", "tt_refresh", Instant.now().plusSeconds(3600), "open_1", null, null);
	}

	@Test
	void defaultTikTokPrivacyIsPublicToEveryone() {
		assertEquals("PUBLIC_TO_EVERYONE", new ReachProperties().getTiktokPrivacy());
		assertEquals("PUBLIC_TO_EVERYONE", ReachPublishClient.DEFAULT_TIKTOK_PRIVACY);
	}

	@Test
	void selectTikTokPrivacyUsesConfiguredWhenAvailableElseSelfOnlyElseFirst() {
		List<String> allOptions = List.of("PUBLIC_TO_EVERYONE", "MUTUAL_FOLLOW_FRIENDS", "SELF_ONLY");

		// Configured option present -> selected
		assertEquals("PUBLIC_TO_EVERYONE",
				ReachPublishClient.selectTikTokPrivacy(allOptions, "PUBLIC_TO_EVERYONE"));
		assertEquals("SELF_ONLY",
				ReachPublishClient.selectTikTokPrivacy(allOptions, "SELF_ONLY"));

		// Configured option absent, SELF_ONLY present -> falls back to SELF_ONLY
		assertEquals("SELF_ONLY",
				ReachPublishClient.selectTikTokPrivacy(List.of("MUTUAL_FOLLOW_FRIENDS", "SELF_ONLY"), "PUBLIC_TO_EVERYONE"));

		// Neither configured nor SELF_ONLY present -> falls back to first option
		assertEquals("FOLLOWER_OF_CREATOR",
				ReachPublishClient.selectTikTokPrivacy(
						List.of("FOLLOWER_OF_CREATOR", "MUTUAL_FOLLOW_FRIENDS"), "PUBLIC_TO_EVERYONE"));

		// Empty options -> always falls back to SELF_ONLY, not public
		assertEquals("SELF_ONLY", ReachPublishClient.selectTikTokPrivacy(List.of(), "PUBLIC_TO_EVERYONE"));
		assertEquals("SELF_ONLY", ReachPublishClient.selectTikTokPrivacy(null, ""));
	}

	@Test
	@SuppressWarnings("unchecked")
	void buildTikTokFileUploadInitBodyShapesSingleAndMultiChunkUploads() {
		// Typical 10 MB Short -> single chunk
		long tenMb = 10L * 1024 * 1024;
		Map<String, Object> body = ReachPublishClient.buildTikTokFileUploadInitBody(
				"Flip through Calm Walk Guide\n#ebook #digitalproduct", "SELF_ONLY", tenMb);

		Map<String, Object> postInfo = (Map<String, Object>) body.get("post_info");
		Map<String, Object> sourceInfo = (Map<String, Object>) body.get("source_info");
		assertNotNull(postInfo);
		assertNotNull(sourceInfo);

		assertEquals("Flip through Calm Walk Guide\n#ebook #digitalproduct", postInfo.get("title"));
		assertEquals("SELF_ONLY", postInfo.get("privacy_level"));
		assertEquals(false, postInfo.get("disable_duet"));
		assertEquals(false, postInfo.get("disable_comment"));
		assertEquals(false, postInfo.get("disable_stitch"));

		assertEquals("FILE_UPLOAD", sourceInfo.get("source"));
		assertEquals(tenMb, sourceInfo.get("video_size"));
		assertEquals(tenMb, sourceInfo.get("chunk_size"));
		assertEquals(1, sourceInfo.get("total_chunk_count"));

		// Video > 64 MB (75 MB) -> 10 MB chunks, floor(75/10) = 7 chunks (last carries remainder)
		long seventyFiveMb = 75L * 1024 * 1024;
		Map<String, Object> largeBody = ReachPublishClient.buildTikTokFileUploadInitBody(
				"Long clip", "PUBLIC_TO_EVERYONE", seventyFiveMb);
		Map<String, Object> largeSource = (Map<String, Object>) largeBody.get("source_info");
		assertEquals("FILE_UPLOAD", largeSource.get("source"));
		assertEquals(seventyFiveMb, largeSource.get("video_size"));
		assertEquals(ReachPublishClient.TIKTOK_MULTI_CHUNK_BYTES, largeSource.get("chunk_size"));
		assertEquals(7, largeSource.get("total_chunk_count"));
	}

	@Test
	void tikTokRefreshFormBodyAndTokenParsingPreserveRotatedAndFallbackFields() throws Exception {
		String form = ReachPublishClient.buildTikTokRefreshFormBody("ck_1", "cs_2", "rt_3");
		assertTrue(form.contains("client_key=ck_1"));
		assertTrue(form.contains("client_secret=cs_2"));
		assertTrue(form.contains("grant_type=refresh_token"));
		assertTrue(form.contains("refresh_token=rt_3"));

		Tokens prev = new Tokens("old_access", "old_refresh", Instant.now().minusSeconds(60), "open_99", null, null);
		Tokens rotated = ReachPublishClient.parseTikTokTokenResponse(
				objectMapper.readTree("{\"access_token\":\"new_access\",\"refresh_token\":\"new_refresh\",\"expires_in\":86400}"),
				prev);
		assertEquals("new_access", rotated.accessToken());
		assertEquals("new_refresh", rotated.refreshToken());
		assertEquals("open_99", rotated.openId());
		assertTrue(rotated.expiresAt().isAfter(Instant.now().plusSeconds(80000)));

		// Missing access_token throws ReachAuthException
		assertThrows(ReachAuthException.class, () -> ReachPublishClient.parseTikTokTokenResponse(
				objectMapper.readTree("{\"error\":\"invalid_grant\"}"), prev));
	}

	@Test
	void publishTikTokUnauditedFallbackRetriesOnceWithSelfOnly() throws Exception {
		ReachPublishClient client = startLocalClient();
		String base = "http://127.0.0.1:" + server.getAddress().getPort();
		List<String> requestedPrivacies = new ArrayList<>();
		AtomicInteger uploadCount = new AtomicInteger();

		server.createContext("/video.mp4", ex -> {
			byte[] data = "fake-mp4-bytes".getBytes(StandardCharsets.UTF_8);
			ex.sendResponseHeaders(200, data.length);
			try (OutputStream os = ex.getResponseBody()) {
				os.write(data);
			}
		});
		server.createContext("/v2/post/publish/creator_info/query/", ex -> respond(ex, 200, """
				{"data":{"creator_username":"creator.one","privacy_level_options":["PUBLIC_TO_EVERYONE","SELF_ONLY"]},"error":{"code":"ok"}}
				"""));
		server.createContext("/v2/post/publish/video/init/", ex -> {
			JsonNode reqBody = objectMapper.readTree(ex.getRequestBody().readAllBytes());
			requestedPrivacies.add(reqBody.path("post_info").path("privacy_level").asText());
			if (requestedPrivacies.size() == 1) {
				respond(ex, 403, """
						{"error":{"code":"unaudited_client_can_only_post_to_private_accounts","message":"Unaudited client"}}
						""");
			}
			else {
				respond(ex, 200, """
						{"data":{"publish_id":"pub_123","upload_url":"%s/upload"},"error":{"code":"ok"}}
						""".formatted(base));
			}
		});
		server.createContext("/upload", ex -> {
			uploadCount.incrementAndGet();
			ex.getRequestBody().readAllBytes();
			respond(ex, 200, "{}");
		});
		server.createContext("/v2/post/publish/status/fetch/", ex -> respond(ex, 200, """
				{"data":{"status":"PUBLISH_COMPLETE"},"error":{"code":"ok"}}
				"""));

		ReachPublishResult result = client.publishTikTokWithStatus(
				validTokens(), "Caption", base + "/video.mp4", null);

		assertEquals(List.of("PUBLIC_TO_EVERYONE", "SELF_ONLY"), requestedPrivacies);
		assertEquals(1, uploadCount.get());
		assertEquals("pub_123", result.id());
		assertEquals("posted", result.status());
		assertEquals("SELF_ONLY", result.privacyLevel());
		assertEquals("creator.one", result.username());
	}

	@Test
	void publishTikTokUnauditedFallbackDoesNotLoopOnSecondFailure() throws Exception {
		ReachPublishClient client = startLocalClient();
		String base = "http://127.0.0.1:" + server.getAddress().getPort();
		AtomicInteger initCalls = new AtomicInteger();

		server.createContext("/video.mp4", ex -> {
			byte[] data = "fake-mp4-bytes".getBytes(StandardCharsets.UTF_8);
			ex.sendResponseHeaders(200, data.length);
			try (OutputStream os = ex.getResponseBody()) {
				os.write(data);
			}
		});
		server.createContext("/v2/post/publish/creator_info/query/", ex -> respond(ex, 200, """
				{"data":{"creator_username":"creator.one","privacy_level_options":["PUBLIC_TO_EVERYONE","SELF_ONLY"]},"error":{"code":"ok"}}
				"""));
		server.createContext("/v2/post/publish/video/init/", ex -> {
			initCalls.incrementAndGet();
			respond(ex, 200, """
					{"error":{"code":"unaudited_client_can_only_post_to_private_accounts","message":"Private only"}}
					""");
		});

		BusinessRuleException ex = assertThrows(BusinessRuleException.class, () ->
				client.publishTikTokWithStatus(validTokens(), "Caption", base + "/video.mp4", null));

		assertEquals(2, initCalls.get());
		assertFalse(ex instanceof ReachAuthException);
		assertTrue(ex.getMessage().contains("unaudited_client_can_only_post_to_private_accounts"));
	}

	@Test
	void publishTikTokNonAuth403IsNotReconnectWhileAuth403IsReachAuthException() throws Exception {
		ReachPublishClient client = startLocalClient();
		String base = "http://127.0.0.1:" + server.getAddress().getPort();

		server.createContext("/video.mp4", ex -> {
			byte[] data = "fake-mp4-bytes".getBytes(StandardCharsets.UTF_8);
			ex.sendResponseHeaders(200, data.length);
			try (OutputStream os = ex.getResponseBody()) {
				os.write(data);
			}
		});
		server.createContext("/v2/post/publish/creator_info/query/", ex -> respond(ex, 200, """
				{"data":{"creator_username":"creator.one","privacy_level_options":["PUBLIC_TO_EVERYONE","SELF_ONLY"]},"error":{"code":"ok"}}
				"""));
		server.createContext("/v2/post/publish/video/init/", ex -> respond(ex, 403, """
				{"error":{"code":"spam_risk_too_many_posts","message":"Daily limit reached"}}
				"""));

		BusinessRuleException ex = assertThrows(BusinessRuleException.class, () ->
				client.publishTikTokWithStatus(validTokens(), "Caption", base + "/video.mp4", null));

		assertFalse(ex instanceof ReachAuthException);
		assertTrue(ex.getMessage().contains("spam_risk_too_many_posts"));
		assertFalse(ex.getMessage().toLowerCase().contains("reconnect"));
		assertFalse(ex.getMessage().toLowerCase().contains("http 403"));

		// Auth code in 403 -> ReachAuthException
		server.createContext("/v2/post/publish/status/fetch/", ex2 -> respond(ex2, 403, """
				{"error":{"code":"scope_not_authorized","message":"Missing scope"}}
				"""));
		assertThrows(ReachAuthException.class, () ->
				client.fetchTikTokPublishStatus(validTokens(), "pub_1", null));
	}

	@Test
	void fetchTikTokPublishStatusParses19DigitPostIdWithoutPrecisionLoss() throws Exception {
		ReachPublishClient client = startLocalClient();
		server.createContext("/v2/post/publish/status/fetch/", ex -> respond(ex, 200, """
				{"data":{"status":"PUBLISH_COMPLETE","publicaly_available_post_id":[7456789012345678901]},"error":{"code":"ok"}}
				"""));

		TikTokPublishStatus status = client.fetchTikTokPublishStatus(validTokens(), "pub_19", null);

		assertEquals("PUBLISH_COMPLETE", status.status());
		assertEquals("7456789012345678901", status.postId());

		// Also accepts string value and alternate spelling publicly_available_post_id
		JsonNode alt = objectMapper.readTree("{\"publicly_available_post_id\":[\"7456789012345678909\"]}");
		assertEquals("7456789012345678909", ReachPublishClient.extractTikTokPostId(alt));
	}
}
