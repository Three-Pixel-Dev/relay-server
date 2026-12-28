package com.expnai.relay.features.promote.service;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Parses and serializes per-platform posting state stored in {@code RelayPromoAsset.postResultsJson}
 * and {@code RelayPromoAsset.schedulePlatforms}, supporting both the structured object format and
 * legacy string entries ({@code "id"} or {@code "err:..."}).
 */
public final class PromoPostResults {

	public static final List<String> SUPPORTED_PLATFORMS = List.of("youtube", "tiktok");
	public static final int MAX_ATTEMPTS = 3;

	public static final String STATUS_SCHEDULED = "scheduled";
	public static final String STATUS_POSTED = "posted";
	public static final String STATUS_PROCESSING = "processing";
	public static final String STATUS_FAILED = "failed";
	public static final String STATUS_RECONNECT = "reconnect";
	public static final String STATUS_CANCELLED = "cancelled";

	private static final Pattern TIKTOK_USERNAME_PATTERN = Pattern.compile("^[A-Za-z0-9._]+$");
	private static final Pattern TIKTOK_POST_ID_PATTERN = Pattern.compile("^\\d+$");

	private PromoPostResults() {
	}

	public record PlatformPostResult(
			String status,
			String id,
			String error,
			int attempts,
			String privacy,
			String postId,
			String username
	) {
		public PlatformPostResult(String status, String id, String error, int attempts, String privacy) {
			this(status, id, error, attempts, privacy, null, null);
		}

		public static PlatformPostResult scheduled() {
			return new PlatformPostResult(STATUS_SCHEDULED, null, null, 0, null, null, null);
		}

		public static PlatformPostResult posted(String id) {
			return new PlatformPostResult(STATUS_POSTED, id, null, 0, null, null, null);
		}

		public static PlatformPostResult posted(String id, String privacy) {
			return new PlatformPostResult(STATUS_POSTED, id, null, 0, privacy, null, null);
		}

		public static PlatformPostResult posted(String id, String privacy, String postId, String username) {
			return new PlatformPostResult(STATUS_POSTED, id, null, 0, privacy, postId, username);
		}

		public static PlatformPostResult processing(String id, String privacy) {
			return new PlatformPostResult(STATUS_PROCESSING, id, null, 0, privacy, null, null);
		}

		public static PlatformPostResult processing(String id, String privacy, String username) {
			return new PlatformPostResult(STATUS_PROCESSING, id, null, 0, privacy, null, username);
		}

		public static PlatformPostResult failed(String error, int attempts) {
			return new PlatformPostResult(STATUS_FAILED, null, error, attempts, null, null, null);
		}

		public static PlatformPostResult reconnect(String error, int attempts) {
			return new PlatformPostResult(STATUS_RECONNECT, null, error, attempts, null, null, null);
		}

		public static PlatformPostResult cancelled() {
			return new PlatformPostResult(STATUS_CANCELLED, null, null, 0, null, null, null);
		}

		public boolean isSuccess() {
			return STATUS_POSTED.equals(status) || STATUS_PROCESSING.equals(status);
		}

		public boolean isTerminal(int maxAttempts) {
			if (isSuccess()) {
				return true;
			}
			if (STATUS_RECONNECT.equals(status) || STATUS_CANCELLED.equals(status)) {
				return true;
			}
			return STATUS_FAILED.equals(status) && attempts >= maxAttempts;
		}

		public boolean isRetryableFailure() {
			return STATUS_FAILED.equals(status) || STATUS_RECONNECT.equals(status);
		}
	}

	/** Parses comma-separated schedulePlatforms into an ordered, deduplicated list of supported platforms. */
	public static List<String> parsePlatforms(String csv) {
		if (csv == null || csv.isBlank()) {
			return List.of();
		}
		Set<String> out = new LinkedHashSet<>();
		for (String part : csv.split(",")) {
			String key = part.trim().toLowerCase(Locale.ROOT);
			if (SUPPORTED_PLATFORMS.contains(key)) {
				out.add(key);
			}
		}
		return new ArrayList<>(out);
	}

	/** Serializes a platform list as a compact CSV (e.g. {@code "youtube,tiktok"}). */
	public static String joinPlatforms(List<String> platforms) {
		if (platforms == null || platforms.isEmpty()) {
			return null;
		}
		Set<String> out = new LinkedHashSet<>();
		for (String p : platforms) {
			if (p != null) {
				String key = p.trim().toLowerCase(Locale.ROOT);
				if (SUPPORTED_PLATFORMS.contains(key)) {
					out.add(key);
				}
			}
		}
		return out.isEmpty() ? null : String.join(",", out);
	}

	/**
	 * Reads {@code postResultsJson}, supporting both new structured objects and legacy string values
	 * ({@code "abc"} -> posted, {@code "err:msg"} -> failed with attempts=1).
	 */
	public static Map<String, PlatformPostResult> read(ObjectMapper mapper, String json) {
		Map<String, PlatformPostResult> out = new LinkedHashMap<>();
		if (json == null || json.isBlank()) {
			return out;
		}
		try {
			JsonNode root = mapper.readTree(json);
			if (root == null || !root.isObject()) {
				return out;
			}
			Iterator<Map.Entry<String, JsonNode>> fields = root.fields();
			while (fields.hasNext()) {
				Map.Entry<String, JsonNode> entry = fields.next();
				String platform = entry.getKey() != null
						? entry.getKey().trim().toLowerCase(Locale.ROOT)
						: "";
				JsonNode value = entry.getValue();
				if (platform.isEmpty() || value == null || value.isNull()) {
					continue;
				}
				PlatformPostResult parsed = parseEntry(value);
				if (parsed != null) {
					out.put(platform, parsed);
				}
			}
		}
		catch (Exception ignored) {
			return new LinkedHashMap<>();
		}
		return out;
	}

	private static PlatformPostResult parseEntry(JsonNode value) {
		if (value.isTextual()) {
			String text = value.asText("").trim();
			if (text.isEmpty()) {
				return null;
			}
			if (text.startsWith("err:")) {
				String err = text.substring(4).trim();
				return PlatformPostResult.failed(err.isEmpty() ? "Posting failed." : err, 1);
			}
			return PlatformPostResult.posted(text);
		}
		if (value.isObject()) {
			String status = text(value, "status");
			if (status == null) {
				return null;
			}
			String normalizedStatus = status.trim().toLowerCase(Locale.ROOT);
			String id = text(value, "id");
			String error = text(value, "error");
			int attempts = value.path("attempts").asInt(0);
			String privacy = text(value, "privacy");
			String postId = text(value, "postId");
			String username = text(value, "username");
			return new PlatformPostResult(normalizedStatus, id, error, attempts, privacy, postId, username);
		}
		return null;
	}

	public static String write(ObjectMapper mapper, Map<String, PlatformPostResult> results) {
		if (results == null || results.isEmpty()) {
			return "{}";
		}
		Map<String, Object> serialized = new LinkedHashMap<>();
		for (Map.Entry<String, PlatformPostResult> entry : results.entrySet()) {
			PlatformPostResult r = entry.getValue();
			if (r == null) {
				continue;
			}
			Map<String, Object> obj = new LinkedHashMap<>();
			obj.put("status", r.status());
			if (r.id() != null && !r.id().isBlank()) {
				obj.put("id", r.id());
			}
			if (r.error() != null && !r.error().isBlank()) {
				obj.put("error", r.error());
			}
			if (r.attempts() > 0 || STATUS_SCHEDULED.equals(r.status())
					|| STATUS_FAILED.equals(r.status()) || STATUS_RECONNECT.equals(r.status())) {
				obj.put("attempts", r.attempts());
			}
			if (r.privacy() != null && !r.privacy().isBlank()) {
				obj.put("privacy", r.privacy());
			}
			if (r.postId() != null && !r.postId().isBlank()) {
				obj.put("postId", r.postId());
			}
			if (r.username() != null && !r.username().isBlank()) {
				obj.put("username", r.username());
			}
			serialized.put(entry.getKey(), obj);
		}
		try {
			return mapper.writeValueAsString(serialized);
		}
		catch (Exception ex) {
			return "{}";
		}
	}

	public static String youtubeShortsUrl(String id) {
		if (id == null || id.isBlank() || "ok".equalsIgnoreCase(id.trim())) {
			return null;
		}
		return "https://youtube.com/shorts/" + id.trim();
	}

	public static String tiktokVideoUrl(String username, String postId) {
		if (username == null || postId == null) {
			return null;
		}
		String u = username.trim();
		String p = postId.trim();
		if (u.isEmpty() || p.isEmpty()) {
			return null;
		}
		if (!TIKTOK_USERNAME_PATTERN.matcher(u).matches() || !TIKTOK_POST_ID_PATTERN.matcher(p).matches()) {
			return null;
		}
		return "https://www.tiktok.com/@" + u + "/video/" + p;
	}

	public static String platformDisplayName(String platform) {
		if (platform == null) {
			return "Platform";
		}
		return switch (platform.trim().toLowerCase(Locale.ROOT)) {
			case "youtube" -> "YouTube";
			case "tiktok" -> "TikTok";
			case "instagram" -> "Instagram";
			default -> platform;
		};
	}

	private static String text(JsonNode node, String field) {
		JsonNode child = node.get(field);
		if (child == null || child.isNull()) {
			return null;
		}
		String s = child.asText(null);
		return s != null && !s.isBlank() ? s.trim() : null;
	}
}
