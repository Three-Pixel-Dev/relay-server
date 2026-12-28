package com.expnai.relay.features.reach;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import com.expnai.relay.common.exception.BusinessRuleException;
import com.expnai.relay.features.reach.ReachTokenStore.Tokens;
import com.expnai.relay.features.reach.config.ReachProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.api.client.googleapis.auth.oauth2.GoogleRefreshTokenRequest;
import com.google.api.client.googleapis.auth.oauth2.GoogleTokenResponse;
import com.google.api.client.http.javanet.NetHttpTransport;
import com.google.api.client.json.gson.GsonFactory;

/**
 * Posts one Short/Reel/TikTok from a public https video URL to a connected reach account.
 */
@Component
public class ReachPublishClient {

	private static final Logger log = LoggerFactory.getLogger(ReachPublishClient.class);

	public static final long TIKTOK_SINGLE_CHUNK_MAX_BYTES = 64L * 1024 * 1024;
	public static final long TIKTOK_MULTI_CHUNK_BYTES = 10L * 1024 * 1024;
	public static final String DEFAULT_YOUTUBE_PRIVACY = "public";
	public static final String DEFAULT_TIKTOK_PRIVACY = "PUBLIC_TO_EVERYONE";
	public static final String TIKTOK_SELF_ONLY = "SELF_ONLY";

	static final String TIKTOK_UNAUDITED_ERROR_CODE = "unaudited_client_can_only_post_to_private_accounts";
	private static final String DEFAULT_TIKTOK_API_BASE_URL = "https://open.tiktokapis.com";
	private static final Duration TIKTOK_STATUS_POLL_TIMEOUT = Duration.ofSeconds(30);
	private static final long TIKTOK_STATUS_POLL_INTERVAL_MS = 3000L;
	private static final Set<String> TIKTOK_AUTH_ERROR_CODES = Set.of(
			"access_token_invalid",
			"scope_not_authorized",
			"unauthorized",
			"invalid_grant",
			"token_expired");

	private final ReachProperties properties;
	private final ObjectMapper objectMapper;
	private final String tiktokApiBaseUrl;

	private final HttpClient http = HttpClient.newBuilder()
			.connectTimeout(Duration.ofSeconds(20))
			.followRedirects(HttpClient.Redirect.NORMAL)
			.build();

	@Autowired
	public ReachPublishClient(ReachProperties properties, ObjectMapper objectMapper) {
		this(properties, objectMapper, DEFAULT_TIKTOK_API_BASE_URL);
	}

	ReachPublishClient(ReachProperties properties, ObjectMapper objectMapper, String tiktokApiBaseUrl) {
		this.properties = properties;
		this.objectMapper = objectMapper;
		String base = tiktokApiBaseUrl != null && !tiktokApiBaseUrl.isBlank()
				? tiktokApiBaseUrl.trim()
				: DEFAULT_TIKTOK_API_BASE_URL;
		this.tiktokApiBaseUrl = base.endsWith("/") ? base.substring(0, base.length() - 1) : base;
	}

	/** Result of publishing a promo video to a reach platform. */
	public record ReachPublishResult(
			String id,
			String status,
			String privacyLevel,
			String postId,
			String username) {
		public ReachPublishResult(String id, String status, String privacyLevel) {
			this(id, status, privacyLevel, null, null);
		}
	}

	/** Result of a single TikTok publish status fetch. */
	public record TikTokPublishStatus(String status, String postId, String failReason) {
	}

	private record TikTokCreatorInfo(List<String> privacyOptions, String username) {
	}

	private record TikTokError(String code, String message) {
	}

	private record TikTokPollResult(String status, String postId) {
	}

	public String publishYouTube(Tokens tokens, String title, String description, String videoUrl) {
		return publishYouTube(tokens, title, description, videoUrl, null);
	}

	public String publishYouTube(
			Tokens tokens,
			String title,
			String description,
			String videoUrl,
			Consumer<Tokens> onTokenRefreshed) {
		try {
			String access = ensureYoutubeAccess(tokens, onTokenRefreshed);
			byte[] bytes = downloadBytes(videoUrl);

			String privacy = resolveYoutubePrivacy(properties.getYoutubePrivacy());
			Map<String, Object> snippet = new LinkedHashMap<>();
			snippet.put("title", truncate(title, 90));
			snippet.put("description", description != null ? description : "");
			snippet.put("categoryId", "22");
			Map<String, Object> status = Map.of(
					"privacyStatus", privacy,
					"selfDeclaredMadeForKids", false);
			Map<String, Object> resource = Map.of("snippet", snippet, "status", status);
			String metaJson = objectMapper.writeValueAsString(resource);

			HttpRequest init = HttpRequest.newBuilder()
					.uri(URI.create(
							"https://www.googleapis.com/upload/youtube/v3/videos?uploadType=resumable&part=snippet,status"))
					.timeout(Duration.ofSeconds(60))
					.header("Authorization", "Bearer " + access)
					.header("Content-Type", "application/json; charset=UTF-8")
					.header("X-Upload-Content-Length", String.valueOf(bytes.length))
					.header("X-Upload-Content-Type", "video/mp4")
					.POST(HttpRequest.BodyPublishers.ofString(metaJson))
					.build();
			HttpResponse<String> initResp = http.send(init, HttpResponse.BodyHandlers.ofString());
			if (initResp.statusCode() == 401 || initResp.statusCode() == 403) {
				log.warn("YouTube resumable init auth HTTP {}", initResp.statusCode());
				throw new ReachAuthException("Reconnect YouTube in Connections.");
			}
			if (initResp.statusCode() < 200 || initResp.statusCode() >= 300) {
				log.warn("YouTube resumable init HTTP {}", initResp.statusCode());
				throw new BusinessRuleException("YouTube upload init failed (HTTP " + initResp.statusCode() + ").");
			}
			String uploadUrl = initResp.headers().firstValue("location")
					.orElseThrow(() -> new BusinessRuleException("YouTube did not return an upload URL."));

			HttpRequest upload = HttpRequest.newBuilder()
					.uri(URI.create(uploadUrl))
					.timeout(Duration.ofMinutes(10))
					.header("Authorization", "Bearer " + access)
					.header("Content-Type", "video/mp4")
					.PUT(HttpRequest.BodyPublishers.ofByteArray(bytes))
					.build();
			HttpResponse<String> uploadResp = http.send(upload, HttpResponse.BodyHandlers.ofString());
			if (uploadResp.statusCode() == 401 || uploadResp.statusCode() == 403) {
				log.warn("YouTube upload auth HTTP {}", uploadResp.statusCode());
				throw new ReachAuthException("Reconnect YouTube in Connections.");
			}
			if (uploadResp.statusCode() < 200 || uploadResp.statusCode() >= 300) {
				log.warn("YouTube upload HTTP {}", uploadResp.statusCode());
				throw new BusinessRuleException("YouTube upload failed (HTTP " + uploadResp.statusCode() + ").");
			}
			JsonNode root = objectMapper.readTree(uploadResp.body());
			String id = text(root, "id");
			return id != null ? id : "ok";
		}
		catch (BusinessRuleException ex) {
			throw ex;
		}
		catch (Exception ex) {
			log.warn("YouTube upload failed: {}", ex.getClass().getSimpleName());
			throw new BusinessRuleException("YouTube upload failed: " + ex.getMessage());
		}
	}

	public String publishTikTok(Tokens tokens, String caption, String videoUrl) {
		return publishTikTokWithStatus(tokens, caption, videoUrl, null).id();
	}

	public ReachPublishResult publishTikTokWithStatus(
			Tokens tokens,
			String caption,
			String videoUrl,
			Consumer<Tokens> onTokenRefreshed) {
		try {
			String access = ensureTiktokAccess(tokens, onTokenRefreshed);
			TikTokCreatorInfo creatorInfo = queryTikTokCreatorInfo(access);
			String privacyLevel = selectTikTokPrivacy(creatorInfo.privacyOptions(), properties.getTiktokPrivacy());

			byte[] bytes = downloadBytes(videoUrl);
			if (bytes.length == 0) {
				throw new BusinessRuleException("Promo video file is empty.");
			}

			Map<String, Object> body = buildTikTokFileUploadInitBody(caption, privacyLevel, bytes.length);
			HttpResponse<String> initResp = sendTikTokInit(access, body);
			JsonNode root = tryParseJson(initResp.body());
			TikTokError initErr = extractTikTokError(root);
			if (initErr != null
					&& TIKTOK_UNAUDITED_ERROR_CODE.equalsIgnoreCase(initErr.code())
					&& !TIKTOK_SELF_ONLY.equalsIgnoreCase(privacyLevel)) {
				log.warn("TikTok publish init returned {}; retrying once with {}",
						TIKTOK_UNAUDITED_ERROR_CODE, TIKTOK_SELF_ONLY);
				privacyLevel = TIKTOK_SELF_ONLY;
				body = buildTikTokFileUploadInitBody(caption, privacyLevel, bytes.length);
				initResp = sendTikTokInit(access, body);
				root = tryParseJson(initResp.body());
			}
			handleTikTokHttpAndError(initResp, root, "TikTok publish init failed");
			if (root == null) {
				throw new BusinessRuleException("TikTok publish init failed: invalid response.");
			}

			@SuppressWarnings("unchecked")
			Map<String, Object> sourceInfo = (Map<String, Object>) body.get("source_info");
			long chunkSize = ((Number) sourceInfo.get("chunk_size")).longValue();
			int totalChunkCount = ((Number) sourceInfo.get("total_chunk_count")).intValue();

			JsonNode data = root.has("data") ? root.get("data") : root;
			String publishId = text(data, "publish_id");
			if (publishId == null) {
				publishId = text(data, "share_id");
			}
			String uploadUrl = text(data, "upload_url");
			if (uploadUrl == null) {
				throw new BusinessRuleException("TikTok did not return an upload URL.");
			}

			uploadTikTokChunks(uploadUrl, bytes, chunkSize, totalChunkCount);

			TikTokPollResult pollResult = publishId != null
					? pollTikTokPublishStatus(access, publishId)
					: new TikTokPollResult("processing", null);
			return new ReachPublishResult(
					publishId != null ? publishId : "ok",
					pollResult.status(),
					privacyLevel,
					pollResult.postId(),
					creatorInfo.username());
		}
		catch (BusinessRuleException ex) {
			throw ex;
		}
		catch (Exception ex) {
			log.warn("TikTok publish failed: {}", ex.getClass().getSimpleName());
			throw new BusinessRuleException("TikTok publish failed: " + ex.getMessage());
		}
	}

	/** Fetches TikTok publish status once for a {@code publish_id}. */
	public TikTokPublishStatus fetchTikTokPublishStatus(
			Tokens tokens,
			String publishId,
			Consumer<Tokens> onTokenRefreshed) {
		if (publishId == null || publishId.isBlank()) {
			return new TikTokPublishStatus(null, null, null);
		}
		try {
			String access = ensureTiktokAccess(tokens, onTokenRefreshed);
			return fetchTikTokPublishStatusOnce(access, publishId.trim());
		}
		catch (BusinessRuleException ex) {
			throw ex;
		}
		catch (Exception ex) {
			log.warn("TikTok status fetch failed: {}", ex.getClass().getSimpleName());
			throw new BusinessRuleException("TikTok status fetch failed: " + ex.getMessage());
		}
	}

	/** Fetches the connected TikTok creator's username from {@code creator_info/query}. */
	public String fetchTikTokCreatorUsername(Tokens tokens, Consumer<Tokens> onTokenRefreshed) {
		try {
			String access = ensureTiktokAccess(tokens, onTokenRefreshed);
			return queryTikTokCreatorInfo(access).username();
		}
		catch (BusinessRuleException ex) {
			throw ex;
		}
		catch (Exception ex) {
			log.warn("TikTok creator info failed: {}", ex.getClass().getSimpleName());
			throw new BusinessRuleException("TikTok creator info failed: " + ex.getMessage());
		}
	}

	/**
	 * Picks the TikTok privacy level from {@code creator_info/query} options:
	 * prefers {@code configuredPrivacy} if available, else {@code SELF_ONLY} if available, else first option.
	 * When the options list is empty, returns {@code SELF_ONLY}.
	 */
	public static String selectTikTokPrivacy(List<String> availableOptions, String configuredPrivacy) {
		if (availableOptions == null || availableOptions.isEmpty()) {
			return TIKTOK_SELF_ONLY;
		}
		List<String> clean = new ArrayList<>();
		for (String opt : availableOptions) {
			if (opt != null && !opt.isBlank()) {
				clean.add(opt.trim());
			}
		}
		if (clean.isEmpty()) {
			return TIKTOK_SELF_ONLY;
		}
		String preferred = configuredPrivacy != null && !configuredPrivacy.isBlank()
				? configuredPrivacy.trim()
				: DEFAULT_TIKTOK_PRIVACY;
		for (String opt : clean) {
			if (opt.equalsIgnoreCase(preferred)) {
				return opt;
			}
		}
		for (String opt : clean) {
			if (opt.equalsIgnoreCase(TIKTOK_SELF_ONLY)) {
				return opt;
			}
		}
		return clean.get(0);
	}

	/**
	 * Builds the TikTok {@code /v2/post/publish/video/init/} JSON body for {@code FILE_UPLOAD}.
	 * Videos up to 64 MB upload in a single chunk; larger videos use 10 MB chunks with the final chunk
	 * carrying the remainder per TikTok Content Posting API v2 chunking rules.
	 */
	public static Map<String, Object> buildTikTokFileUploadInitBody(
			String caption,
			String privacyLevel,
			long videoSize) {
		if (videoSize <= 0) {
			throw new IllegalArgumentException("videoSize must be positive");
		}
		long chunkSize;
		int totalChunkCount;
		if (videoSize <= TIKTOK_SINGLE_CHUNK_MAX_BYTES) {
			chunkSize = videoSize;
			totalChunkCount = 1;
		}
		else {
			chunkSize = TIKTOK_MULTI_CHUNK_BYTES;
			totalChunkCount = (int) (videoSize / chunkSize);
		}

		Map<String, Object> postInfo = new LinkedHashMap<>();
		postInfo.put("title", truncate(caption, 300));
		postInfo.put("privacy_level", privacyLevel != null && !privacyLevel.isBlank()
				? privacyLevel.trim()
				: TIKTOK_SELF_ONLY);
		postInfo.put("disable_duet", false);
		postInfo.put("disable_comment", false);
		postInfo.put("disable_stitch", false);

		Map<String, Object> sourceInfo = new LinkedHashMap<>();
		sourceInfo.put("source", "FILE_UPLOAD");
		sourceInfo.put("video_size", videoSize);
		sourceInfo.put("chunk_size", chunkSize);
		sourceInfo.put("total_chunk_count", totalChunkCount);

		Map<String, Object> body = new LinkedHashMap<>();
		body.put("post_info", postInfo);
		body.put("source_info", sourceInfo);
		return body;
	}

	public static String buildTikTokRefreshFormBody(String clientKey, String clientSecret, String refreshToken) {
		return "client_key=" + enc(clientKey)
				+ "&client_secret=" + enc(clientSecret)
				+ "&grant_type=refresh_token"
				+ "&refresh_token=" + enc(refreshToken);
	}

	public static Tokens parseTikTokTokenResponse(JsonNode root, Tokens previous) {
		if (root == null) {
			throw new ReachAuthException("Reconnect TikTok in Connections.");
		}
		JsonNode data = root.has("data") && root.get("data").isObject() ? root.get("data") : root;
		String access = text(data, "access_token");
		if (access == null) {
			throw new ReachAuthException("Reconnect TikTok in Connections.");
		}
		String refresh = text(data, "refresh_token");
		if (refresh == null && previous != null) {
			refresh = previous.refreshToken();
		}
		String openId = text(data, "open_id");
		if (openId == null && previous != null) {
			openId = previous.openId();
		}
		long expiresIn = data.path("expires_in").asLong(86400L);
		Instant expiresAt = Instant.now().plusSeconds(Math.max(60, expiresIn - 60));
		return new Tokens(access, refresh, expiresAt, openId, null, null);
	}

	private HttpResponse<String> sendTikTokInit(String access, Map<String, Object> body) throws Exception {
		String json = objectMapper.writeValueAsString(body);
		HttpRequest initReq = HttpRequest.newBuilder()
				.uri(URI.create(tiktokApiBaseUrl + "/v2/post/publish/video/init/"))
				.timeout(Duration.ofSeconds(45))
				.header("Authorization", "Bearer " + access)
				.header("Content-Type", "application/json; charset=UTF-8")
				.POST(HttpRequest.BodyPublishers.ofString(json))
				.build();
		return http.send(initReq, HttpResponse.BodyHandlers.ofString());
	}

	private TikTokCreatorInfo queryTikTokCreatorInfo(String access) throws Exception {
		HttpRequest req = HttpRequest.newBuilder()
				.uri(URI.create(tiktokApiBaseUrl + "/v2/post/publish/creator_info/query/"))
				.timeout(Duration.ofSeconds(30))
				.header("Authorization", "Bearer " + access)
				.header("Content-Type", "application/json; charset=UTF-8")
				.POST(HttpRequest.BodyPublishers.ofString("{}"))
				.build();
		HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString());
		JsonNode root = tryParseJson(resp.body());
		handleTikTokHttpAndError(resp, root, "TikTok creator info query failed");
		if (root == null) {
			throw new BusinessRuleException("TikTok creator info query failed: invalid response.");
		}

		JsonNode data = root.has("data") ? root.get("data") : root;
		JsonNode optionsNode = data != null ? data.get("privacy_level_options") : null;
		List<String> options = new ArrayList<>();
		if (optionsNode != null && optionsNode.isArray()) {
			for (JsonNode item : optionsNode) {
				if (item != null && item.isTextual() && !item.asText().isBlank()) {
					options.add(item.asText().trim());
				}
			}
		}
		String username = text(data, "creator_username");
		return new TikTokCreatorInfo(options, username);
	}

	private TikTokPublishStatus fetchTikTokPublishStatusOnce(String access, String publishId) throws Exception {
		String body = objectMapper.writeValueAsString(Map.of("publish_id", publishId));
		HttpRequest req = HttpRequest.newBuilder()
				.uri(URI.create(tiktokApiBaseUrl + "/v2/post/publish/status/fetch/"))
				.timeout(Duration.ofSeconds(15))
				.header("Authorization", "Bearer " + access)
				.header("Content-Type", "application/json; charset=UTF-8")
				.POST(HttpRequest.BodyPublishers.ofString(body))
				.build();
		HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString());
		JsonNode root = tryParseJson(resp.body());
		handleTikTokHttpAndError(resp, root, "TikTok publish status fetch failed");
		if (root == null) {
			throw new BusinessRuleException("TikTok publish status fetch failed: invalid response.");
		}
		JsonNode data = root.has("data") ? root.get("data") : root;
		String status = text(data, "status");
		String postId = extractTikTokPostId(data);
		String failReason = text(data, "fail_reason");
		return new TikTokPublishStatus(status, postId, failReason);
	}

	private void uploadTikTokChunks(String uploadUrl, byte[] bytes, long chunkSize, int totalChunkCount)
			throws Exception {
		for (int i = 0; i < totalChunkCount; i++) {
			int start = (int) (i * chunkSize);
			int endExclusive = (i == totalChunkCount - 1)
					? bytes.length
					: (int) ((i + 1) * chunkSize);
			byte[] slice = (start == 0 && endExclusive == bytes.length)
					? bytes
					: Arrays.copyOfRange(bytes, start, endExclusive);
			String contentRange = "bytes " + start + "-" + (endExclusive - 1) + "/" + bytes.length;
			HttpRequest putReq = HttpRequest.newBuilder()
					.uri(URI.create(uploadUrl))
					.timeout(Duration.ofMinutes(5))
					.header("Content-Type", "video/mp4")
					.header("Content-Range", contentRange)
					.PUT(HttpRequest.BodyPublishers.ofByteArray(slice))
					.build();
			HttpResponse<String> putResp = http.send(putReq, HttpResponse.BodyHandlers.ofString());
			if (putResp.statusCode() < 200 || putResp.statusCode() >= 300) {
				log.warn("TikTok chunk upload {}/{} HTTP {}", i + 1, totalChunkCount, putResp.statusCode());
				throw new BusinessRuleException("TikTok video upload failed (HTTP " + putResp.statusCode() + ").");
			}
		}
	}

	private TikTokPollResult pollTikTokPublishStatus(String access, String publishId) {
		long deadline = System.nanoTime() + TIKTOK_STATUS_POLL_TIMEOUT.toNanos();
		while (System.nanoTime() < deadline) {
			try {
				String body = objectMapper.writeValueAsString(Map.of("publish_id", publishId));
				HttpRequest req = HttpRequest.newBuilder()
						.uri(URI.create(tiktokApiBaseUrl + "/v2/post/publish/status/fetch/"))
						.timeout(Duration.ofSeconds(15))
						.header("Authorization", "Bearer " + access)
						.header("Content-Type", "application/json; charset=UTF-8")
						.POST(HttpRequest.BodyPublishers.ofString(body))
						.build();
				HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString());
				if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
					log.warn("TikTok publish status fetch HTTP {}", resp.statusCode());
					return new TikTokPollResult("processing", null);
				}
				JsonNode root = objectMapper.readTree(resp.body());
				JsonNode data = root.has("data") ? root.get("data") : root;
				String status = text(data, "status");
				if ("PUBLISH_COMPLETE".equalsIgnoreCase(status)) {
					return new TikTokPollResult("posted", extractTikTokPostId(data));
				}
				if ("FAILED".equalsIgnoreCase(status)) {
					String failReason = text(data, "fail_reason");
					throw new BusinessRuleException("TikTok publish failed: "
							+ (failReason != null ? failReason : "video could not be published."));
				}
				if (System.nanoTime() + Duration.ofMillis(TIKTOK_STATUS_POLL_INTERVAL_MS).toNanos() >= deadline) {
					break;
				}
				Thread.sleep(TIKTOK_STATUS_POLL_INTERVAL_MS);
			}
			catch (BusinessRuleException ex) {
				throw ex;
			}
			catch (InterruptedException ex) {
				Thread.currentThread().interrupt();
				return new TikTokPollResult("processing", null);
			}
			catch (Exception ex) {
				log.warn("TikTok publish status fetch error: {}", ex.getClass().getSimpleName());
				return new TikTokPollResult("processing", null);
			}
		}
		return new TikTokPollResult("processing", null);
	}

	private JsonNode tryParseJson(String body) {
		if (body == null || body.isBlank()) {
			return null;
		}
		try {
			return objectMapper.readTree(body);
		}
		catch (Exception ignored) {
			return null;
		}
	}

	private static TikTokError extractTikTokError(JsonNode root) {
		if (root == null || !root.isObject()) {
			return null;
		}
		JsonNode errorNode = root.get("error");
		if (errorNode == null || errorNode.isNull()) {
			return null;
		}
		String code = errorNode.isObject() ? text(errorNode, "code") : text(root, "error");
		if (code == null || "ok".equalsIgnoreCase(code)) {
			return null;
		}
		String message = errorNode.isObject() ? text(errorNode, "message") : null;
		return new TikTokError(code, message);
	}

	private void handleTikTokHttpAndError(HttpResponse<String> resp, JsonNode root, String prefix) {
		TikTokError err = extractTikTokError(root);
		if (err != null) {
			if (TIKTOK_AUTH_ERROR_CODES.contains(err.code().toLowerCase(Locale.ROOT))) {
				log.warn("{} auth error code={} HTTP {}", prefix, err.code(), resp.statusCode());
				throw new ReachAuthException("Reconnect TikTok in Connections.");
			}
			log.warn("{} error code={} HTTP {}", prefix, err.code(), resp.statusCode());
			if (err.message() != null && !err.message().equalsIgnoreCase(err.code())) {
				throw new BusinessRuleException(prefix + " (" + err.code() + "): " + err.message());
			}
			throw new BusinessRuleException(prefix + " (" + err.code() + ").");
		}
		if (resp.statusCode() == 401 || resp.statusCode() == 403) {
			log.warn("{} auth HTTP {}", prefix, resp.statusCode());
			throw new ReachAuthException("Reconnect TikTok in Connections.");
		}
		if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
			log.warn("{} HTTP {}", prefix, resp.statusCode());
			throw new BusinessRuleException(prefix + " (HTTP " + resp.statusCode() + ").");
		}
	}

	static String extractTikTokPostId(JsonNode data) {
		if (data == null || data.isNull()) {
			return null;
		}
		String id = extractIdNode(data.get("publicaly_available_post_id"));
		if (id != null) {
			return id;
		}
		return extractIdNode(data.get("publicly_available_post_id"));
	}

	private static String extractIdNode(JsonNode node) {
		if (node == null || node.isNull()) {
			return null;
		}
		if (node.isArray()) {
			for (JsonNode item : node) {
				String value = scalarIdText(item);
				if (value != null) {
					return value;
				}
			}
			return null;
		}
		return scalarIdText(node);
	}

	private static String scalarIdText(JsonNode node) {
		if (node == null || node.isNull() || node.isContainerNode()) {
			return null;
		}
		if (node.isIntegralNumber() || node.isTextual()) {
			String value = node.asText("").trim();
			return value.isEmpty() ? null : value;
		}
		return null;
	}

	public String publishInstagram(Tokens tokens, String caption, String videoUrl) {
		if (tokens.igUserId() == null || tokens.pageAccessToken() == null) {
			throw new BusinessRuleException(
					"Instagram connection is missing Page/IG ids. Reconnect Instagram.");
		}
		try {
			String v = properties.getInstagramGraphVersion();
			String createUrl = "https://graph.facebook.com/" + v + "/" + tokens.igUserId() + "/media"
					+ "?media_type=REELS"
					+ "&video_url=" + enc(videoUrl)
					+ "&caption=" + enc(caption != null ? caption : "")
					+ "&share_to_feed=true"
					+ "&access_token=" + enc(tokens.pageAccessToken());
			HttpRequest createReq = HttpRequest.newBuilder()
					.uri(URI.create(createUrl))
					.timeout(Duration.ofSeconds(60))
					.POST(HttpRequest.BodyPublishers.noBody())
					.build();
			HttpResponse<String> createResp = http.send(createReq, HttpResponse.BodyHandlers.ofString());
			if (createResp.statusCode() < 200 || createResp.statusCode() >= 300) {
				log.warn("IG container HTTP {}", createResp.statusCode());
				throw new BusinessRuleException("Instagram Reels container failed (HTTP "
						+ createResp.statusCode() + ").");
			}
			String containerId = text(objectMapper.readTree(createResp.body()), "id");
			if (containerId == null) {
				throw new BusinessRuleException("Instagram did not return a container id.");
			}
			waitIgContainerReady(containerId, tokens.pageAccessToken(), v);

			String publishUrl = "https://graph.facebook.com/" + v + "/" + tokens.igUserId() + "/media_publish"
					+ "?creation_id=" + enc(containerId)
					+ "&access_token=" + enc(tokens.pageAccessToken());
			HttpRequest pubReq = HttpRequest.newBuilder()
					.uri(URI.create(publishUrl))
					.timeout(Duration.ofSeconds(60))
					.POST(HttpRequest.BodyPublishers.noBody())
					.build();
			HttpResponse<String> pubResp = http.send(pubReq, HttpResponse.BodyHandlers.ofString());
			if (pubResp.statusCode() < 200 || pubResp.statusCode() >= 300) {
				throw new BusinessRuleException("Instagram publish failed (HTTP " + pubResp.statusCode() + ").");
			}
			String mediaId = text(objectMapper.readTree(pubResp.body()), "id");
			return mediaId != null ? mediaId : containerId;
		}
		catch (BusinessRuleException ex) {
			throw ex;
		}
		catch (Exception ex) {
			log.warn("Instagram publish failed: {}", ex.getClass().getSimpleName());
			throw new BusinessRuleException("Instagram publish failed: " + ex.getMessage());
		}
	}

	private void waitIgContainerReady(String containerId, String token, String version) throws Exception {
		long deadline = System.nanoTime() + Duration.ofMinutes(5).toNanos();
		while (System.nanoTime() < deadline) {
			String url = "https://graph.facebook.com/" + version + "/" + containerId
					+ "?fields=status_code"
					+ "&access_token=" + enc(token);
			HttpResponse<String> resp = http.send(
					HttpRequest.newBuilder().uri(URI.create(url)).timeout(Duration.ofSeconds(20)).GET().build(),
					HttpResponse.BodyHandlers.ofString());
			JsonNode root = objectMapper.readTree(resp.body());
			String status = text(root, "status_code");
			if ("FINISHED".equalsIgnoreCase(status)) {
				return;
			}
			if ("ERROR".equalsIgnoreCase(status) || "EXPIRED".equalsIgnoreCase(status)) {
				throw new BusinessRuleException("Instagram container status: " + status);
			}
			Thread.sleep(3000L);
		}
		throw new BusinessRuleException("Instagram container timed out.");
	}

	private byte[] downloadBytes(String videoUrl) throws Exception {
		HttpResponse<InputStream> media = http.send(
				HttpRequest.newBuilder().uri(URI.create(videoUrl)).timeout(Duration.ofMinutes(2)).GET().build(),
				HttpResponse.BodyHandlers.ofInputStream());
		if (media.statusCode() < 200 || media.statusCode() >= 300) {
			throw new BusinessRuleException("Could not download promo video for upload.");
		}
		try (InputStream in = media.body(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
			in.transferTo(out);
			return out.toByteArray();
		}
	}

	private String ensureYoutubeAccess(Tokens tokens, Consumer<Tokens> onTokenRefreshed) {
		if (tokens.expiresAt() == null || tokens.expiresAt().isAfter(Instant.now().plusSeconds(120))) {
			return tokens.accessToken();
		}
		if (tokens.refreshToken() == null || tokens.refreshToken().isBlank()) {
			throw new ReachAuthException("Reconnect YouTube in Connections.");
		}
		try {
			GoogleTokenResponse response = new GoogleRefreshTokenRequest(
					new NetHttpTransport(),
					GsonFactory.getDefaultInstance(),
					tokens.refreshToken(),
					properties.getYoutubeClientId(),
					properties.getYoutubeClientSecret()).execute();
			String newAccess = response.getAccessToken();
			if (newAccess == null || newAccess.isBlank()) {
				throw new ReachAuthException("Reconnect YouTube in Connections.");
			}
			String newRefresh = response.getRefreshToken() != null && !response.getRefreshToken().isBlank()
					? response.getRefreshToken()
					: tokens.refreshToken();
			long expiresIn = response.getExpiresInSeconds() != null ? response.getExpiresInSeconds() : 3500L;
			Tokens refreshed = new Tokens(
					newAccess,
					newRefresh,
					Instant.now().plusSeconds(Math.max(60, expiresIn - 60)),
					tokens.openId(),
					tokens.pageAccessToken(),
					tokens.igUserId());
			if (onTokenRefreshed != null) {
				onTokenRefreshed.accept(refreshed);
			}
			return newAccess;
		}
		catch (ReachAuthException ex) {
			throw ex;
		}
		catch (Exception ex) {
			log.warn("YouTube token refresh failed: {}", ex.getClass().getSimpleName());
			throw new ReachAuthException("Reconnect YouTube in Connections.");
		}
	}

	private String ensureTiktokAccess(Tokens tokens, Consumer<Tokens> onTokenRefreshed) {
		if (tokens.expiresAt() == null || tokens.expiresAt().isAfter(Instant.now().plusSeconds(120))) {
			return tokens.accessToken();
		}
		if (tokens.refreshToken() == null || tokens.refreshToken().isBlank()) {
			throw new ReachAuthException("Reconnect TikTok in Connections.");
		}
		try {
			String formBody = buildTikTokRefreshFormBody(
					properties.getTiktokClientKey(),
					properties.getTiktokClientSecret(),
					tokens.refreshToken());
			HttpRequest req = HttpRequest.newBuilder()
					.uri(URI.create(tiktokApiBaseUrl + "/v2/oauth/token/"))
					.timeout(Duration.ofSeconds(30))
					.header("Content-Type", "application/x-www-form-urlencoded")
					.header("Accept", "application/json")
					.POST(HttpRequest.BodyPublishers.ofString(formBody))
					.build();
			HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString());
			if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
				log.warn("TikTok token refresh HTTP {}", resp.statusCode());
				throw new ReachAuthException("Reconnect TikTok in Connections.");
			}
			JsonNode root = objectMapper.readTree(resp.body());
			Tokens refreshed = parseTikTokTokenResponse(root, tokens);
			if (onTokenRefreshed != null) {
				onTokenRefreshed.accept(refreshed);
			}
			return refreshed.accessToken();
		}
		catch (ReachAuthException ex) {
			throw ex;
		}
		catch (Exception ex) {
			log.warn("TikTok token refresh failed: {}", ex.getClass().getSimpleName());
			throw new ReachAuthException("Reconnect TikTok in Connections.");
		}
	}

	private static String resolveYoutubePrivacy(String configured) {
		if (configured == null || configured.isBlank()) {
			return DEFAULT_YOUTUBE_PRIVACY;
		}
		return configured.trim().toLowerCase(Locale.ROOT);
	}

	private static String enc(String value) {
		return URLEncoder.encode(value != null ? value : "", StandardCharsets.UTF_8);
	}

	private static String text(JsonNode node, String field) {
		if (node == null) {
			return null;
		}
		JsonNode child = node.get(field);
		if (child == null || child.isNull()) {
			return null;
		}
		String v = child.asText(null);
		return v != null && !v.isBlank() ? v : null;
	}

	private static String truncate(String value, int max) {
		if (value == null) {
			return "";
		}
		return value.length() <= max ? value : value.substring(0, max - 1) + "…";
	}
}
