package com.expnai.relay.features.product.ingest;

import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import com.expnai.relay.features.partners.scout.CreatorPageFetcher;
import com.expnai.relay.features.partners.scout.InstagramProfile;
import com.expnai.relay.features.partners.scout.InstagramProfilePageParser;
import com.expnai.relay.features.partners.scout.InstagramProfileParser;
import com.expnai.relay.features.partners.scout.WebSearchHit;
import com.expnai.relay.features.partners.scout.YahooSearchParser;
import com.expnai.relay.features.product.ingest.SourceParserService.PassageChunk;

import lombok.RequiredArgsConstructor;

/**
 * Reads a public Instagram account for a product source using Playwright only.
 * Discovers public post URLs via Yahoo search, fetches each post's Open Graph caption,
 * skips login-walled pages, and emits one passage per post plus an optional profile bio chunk.
 */
@Service
@RequiredArgsConstructor
public class InstagramSourceReader {

	private static final Logger log = LoggerFactory.getLogger(InstagramSourceReader.class);

	private static final int MIN_CAPTION_CHARS = 15;
	private static final Set<String> POST_SEGMENTS = Set.of("p", "reel", "reels", "tv");
	private static final Pattern HANDLE = Pattern.compile("[A-Za-z0-9._]{1,30}");
	private static final Pattern POST_AUTHOR = Pattern.compile(
			"comments?\\s*-\\s*@?([A-Za-z0-9._]{1,30})\\s+\\S+\\s", Pattern.CASE_INSENSITIVE);
	private static final Pattern DATE_PREFIX = Pattern.compile("^[A-Z][a-z]{2,8} \\d{1,2}, \\d{4}\\s*[·\\-]\\s*");
	private static final Pattern POST_URL_CODE = Pattern.compile(
			"instagram\\.com/(?:[^/]+/)?(p|reel|reels|tv)/([A-Za-z0-9_-]{5,})", Pattern.CASE_INSENSITIVE);
	private static final Pattern OG_CAPTION_WITH_DATE = Pattern.compile(
			"comments?\\s*-\\s*@?[A-Za-z0-9._]{1,30}\\s+\\S+\\s+(.{3,40}?\\d{4}):\\s*[\"“](.*)[\"”]?\\.?\\s*$",
			Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
	private static final Pattern OG_ON_INSTAGRAM_CAPTION = Pattern.compile(
			"on\\s+Instagram:\\s*[\"“](.*)[\"”]?\\.?\\s*$",
			Pattern.CASE_INSENSITIVE | Pattern.DOTALL);

	private final CreatorPageFetcher pageFetcher;
	private final YahooSearchParser yahooParser;
	private final InstagramProfileParser profileParser;
	private final InstagramProfilePageParser profilePageParser;

	@Value("${relay.instagram-source.time-budget-seconds:60}")
	private int timeBudgetSeconds = 60;

	@Value("${relay.instagram-source.max-posts:20}")
	private int maxPosts = 20;

	public static final String ORIGIN_INSTAGRAM_PROFILE = "INSTAGRAM_PROFILE";
	public static final String ORIGIN_INSTAGRAM_POST_CAPTION = "INSTAGRAM_POST_CAPTION";
	public static final String ORIGIN_INSTAGRAM_SNIPPET = "INSTAGRAM_SNIPPET";

	public enum PostOrigin {
		PAGE_CAPTION,
		SEARCH_SNIPPET
	}

	public record ReadResult(
			List<PassageChunk> chunks,
			int pageCaptionCount,
			int snippetCount,
			boolean hasProfilePassage
	) {
		public ReadResult(List<PassageChunk> chunks, int pageCaptionCount) {
			this(chunks, pageCaptionCount, 0, false);
		}

		public int postsRead() {
			return pageCaptionCount;
		}
	}

	record Target(String handle, String postCode) {
	}

	record Post(String url, String date, String caption, PostOrigin origin) {
		Post(String url, String date, String caption) {
			this(url, date, caption, PostOrigin.SEARCH_SNIPPET);
		}
	}

	public ReadResult read(String rawInput, Consumer<String> progress) {
		Instant deadline = Instant.now().plusSeconds(Math.max(10, timeBudgetSeconds));
		Target target = parseTarget(rawInput);
		if (target == null) {
			throw new IllegalArgumentException(
					"That does not look like an Instagram profile. Paste instagram.com/handle or @handle.");
		}
		String handle = target.handle();
		if (handle == null) {
			handle = resolveHandleFromPost(target.postCode(), deadline).orElseThrow(() -> new IllegalArgumentException(
					"Could not tell whose post that is. Paste the profile link instead (instagram.com/handle)."));
		}

		if (progress != null) {
			progress.accept("Instagram: reading @" + handle + " (public profile and recent posts)");
		}
		Map<String, Post> discovered = new LinkedHashMap<>();
		InstagramProfile profile = collect(handle, discovered, deadline);
		if (profile == null) {
			profile = readProfilePage(handle).orElse(null);
		}
		if (profile == null && discovered.isEmpty()) {
			throw new IllegalArgumentException("Could not read any public Instagram content for @" + handle
					+ ". The account may be private or not indexed. Upload a transcript or export instead.");
		}

		List<Post> enrichedPosts = fetchPostCaptions(handle, new ArrayList<>(discovered.values()), deadline, progress);
		int pageCaptionCount = (int) enrichedPosts.stream()
				.filter(p -> p.origin() == PostOrigin.PAGE_CAPTION)
				.count();
		int snippetCount = enrichedPosts.size() - pageCaptionCount;
		if (progress != null && pageCaptionCount > 0) {
			progress.accept("Instagram: read " + pageCaptionCount + " post-page caption"
					+ (pageCaptionCount == 1 ? "" : "s") + " for @" + handle);
		}

		List<PassageChunk> chunks = toChunks(handle, profile, enrichedPosts);
		if (chunks.isEmpty()) {
			throw new IllegalArgumentException("No public captions or bio text found for @" + handle
					+ ". Upload a transcript or export instead.");
		}
		return new ReadResult(chunks, pageCaptionCount, snippetCount, profile != null);
	}

	private List<Post> fetchPostCaptions(
			String handle,
			List<Post> discovered,
			Instant deadline,
			Consumer<String> progress) {
		if (discovered.isEmpty()) {
			return List.of();
		}
		int limit = Math.min(discovered.size(), Math.max(1, maxPosts));
		List<Post> kept = new ArrayList<>(limit);
		for (int i = 0; i < limit; i++) {
			if (!Instant.now().isBefore(deadline)) {
				break;
			}
			Post candidate = discovered.get(i);
			if (progress != null) {
				progress.accept("Instagram: reading post " + (i + 1) + "/" + limit + " for @" + handle);
			}
			String fetchUrl = canonicalPostUrl(candidate.url());
			try {
				String html = pageFetcher.fetch(fetchUrl);
				enrichPostFromHtml(candidate, html).ifPresent(kept::add);
			}
			catch (RuntimeException ex) {
				log.debug("Could not fetch Instagram post {} for @{}: {}", fetchUrl, handle, ex.getMessage());
				if (candidate.caption() != null && candidate.caption().length() >= MIN_CAPTION_CHARS) {
					kept.add(new Post(candidate.url(), candidate.date(), candidate.caption(), PostOrigin.SEARCH_SNIPPET));
				}
			}
		}
		return kept;
	}

	static Optional<Post> enrichPostFromHtml(Post candidate, String html) {
		if (html == null || html.isBlank()) {
			return Optional.empty();
		}
		if (isLoginWallOrGenericPostPage(html)) {
			return Optional.empty();
		}
		Document doc = Jsoup.parse(html);
		String ogDesc = metaContent(doc, "og:description");
		if (ogDesc.isBlank()) {
			ogDesc = metaContent(doc, "description");
		}
		String ogTitle = metaContent(doc, "og:title");

		String date = candidate.date() != null ? candidate.date() : "";
		String caption = "";

		if (!ogDesc.isBlank()) {
			Matcher withDate = OG_CAPTION_WITH_DATE.matcher(ogDesc);
			if (withDate.find()) {
				String parsedDate = withDate.group(1).trim();
				if (!parsedDate.isEmpty()) {
					date = parsedDate;
				}
				caption = cleanCaption(withDate.group(2));
			}
			else {
				Matcher onIg = OG_ON_INSTAGRAM_CAPTION.matcher(ogDesc);
				if (onIg.find()) {
					caption = cleanCaption(onIg.group(1));
				}
			}
		}

		if (caption.length() < MIN_CAPTION_CHARS && !ogTitle.isBlank()) {
			Matcher onIgTitle = OG_ON_INSTAGRAM_CAPTION.matcher(ogTitle);
			if (onIgTitle.find()) {
				caption = cleanCaption(onIgTitle.group(1));
			}
		}

		if (caption.length() >= MIN_CAPTION_CHARS) {
			return Optional.of(new Post(candidate.url(), date, caption, PostOrigin.PAGE_CAPTION));
		}

		if (candidate.caption() != null && candidate.caption().length() >= MIN_CAPTION_CHARS) {
			return Optional.of(new Post(candidate.url(), candidate.date(), candidate.caption(), PostOrigin.SEARCH_SNIPPET));
		}
		return Optional.empty();
	}

	static boolean isLoginWallOrGenericPostPage(String html) {
		if (html == null || html.isBlank()) {
			return true;
		}
		Document doc = Jsoup.parse(html);
		String title = doc.title() != null ? doc.title().trim().toLowerCase(Locale.ROOT) : "";
		String ogTitle = metaContent(doc, "og:title").toLowerCase(Locale.ROOT);
		String ogDesc = metaContent(doc, "og:description").toLowerCase(Locale.ROOT);
		String desc = metaContent(doc, "description").toLowerCase(Locale.ROOT);

		if (title.equals("login • instagram")
				|| title.equals("log in • instagram")
				|| title.equals("sign up • instagram")
				|| title.contains("page not found")
				|| ogTitle.equals("login • instagram")
				|| ogTitle.equals("instagram")) {
			return true;
		}
		String combinedDesc = (ogDesc + " " + desc).trim();
		if (combinedDesc.contains("create an account or log in to instagram")
				|| combinedDesc.contains("see instagram photos and videos from")
				|| combinedDesc.contains("welcome back to instagram")
				|| combinedDesc.contains("sorry, this page isn't available")) {
			return true;
		}
		String bodyText = doc.body() != null ? doc.body().text().toLowerCase(Locale.ROOT) : "";
		if (ogDesc.isBlank() && ogTitle.isBlank()
				&& (bodyText.contains("log in to instagram")
						|| bodyText.contains("create an account or log in")
						|| bodyText.contains("sorry, this page isn't available"))) {
			return true;
		}
		return false;
	}

	private static String metaContent(Document doc, String property) {
		Element byProp = doc.selectFirst("meta[property=" + property + "]");
		if (byProp != null && !byProp.attr("content").isBlank()) {
			return byProp.attr("content").trim();
		}
		Element byName = doc.selectFirst("meta[name=" + property + "]");
		return byName != null ? byName.attr("content").trim() : "";
	}

	private static String cleanCaption(String raw) {
		if (raw == null) {
			return "";
		}
		return raw.replaceAll("^[\"“]+", "")
				.replaceAll("[\"”]\\s*\\.?\\s*$", "")
				.replaceAll("\\s+", " ")
				.trim();
	}

	static String canonicalPostUrl(String url) {
		if (url == null || url.isBlank()) {
			return "";
		}
		Matcher m = POST_URL_CODE.matcher(url);
		if (m.find()) {
			String seg = m.group(1).toLowerCase(Locale.ROOT);
			if ("reels".equals(seg)) {
				seg = "reel";
			}
			return "https://www.instagram.com/" + seg + "/" + m.group(2) + "/";
		}
		return url.trim();
	}

	static String extractPostCode(String url) {
		if (url == null || url.isBlank()) {
			return "";
		}
		Matcher m = POST_URL_CODE.matcher(url);
		return m.find() ? m.group(2) : "";
	}

	private InstagramProfile collect(String handle, Map<String, Post> posts, Instant deadline) {
		InstagramProfile profile = null;
		boolean anyResultsPage = false;
		for (String query : List.of("site:instagram.com \"" + handle + "\"", "site:instagram.com/" + handle)) {
			for (int page = 0; page < 3; page++) {
				if (!Instant.now().isBefore(deadline) || posts.size() >= maxPosts) {
					return profile;
				}
				List<WebSearchHit> hits;
				try {
					String html = pageFetcher.fetch("https://search.yahoo.com/search?ei=UTF-8&p="
							+ URLEncoder.encode(query, StandardCharsets.UTF_8)
							+ (page == 0 ? "" : "&b=" + (page * 10 + 1)));
					if (!yahooParser.looksLikeResultsPage(html)) {
						break;
					}
					anyResultsPage = true;
					hits = yahooParser.parse(html);
				}
				catch (RuntimeException ex) {
					log.warn("Instagram source search failed for @{}: {}", handle, ex.getMessage());
					break;
				}
				if (hits.isEmpty()) {
					break;
				}
				for (WebSearchHit hit : hits) {
					if (profile == null) {
						profile = profileOf(hit, handle);
					}
					parsePost(hit, handle).ifPresent(post -> posts.putIfAbsent(canonicalPostUrl(post.url()), post));
				}
			}
		}
		if (!anyResultsPage) {
			throw new IllegalArgumentException(
					"Instagram search is temporarily unavailable for @" + handle + ". Try again in a moment.");
		}
		return profile;
	}

	private InstagramProfile profileOf(WebSearchHit hit, String handle) {
		return profileParser.parse(hit)
				.filter(p -> p.handle().equalsIgnoreCase("@" + handle))
				.orElse(null);
	}

	private Optional<InstagramProfile> readProfilePage(String handle) {
		try {
			String html = pageFetcher.fetch("https://www.instagram.com/" + handle + "/");
			return profilePageParser.parse(html, handle)
					.filter(p -> !p.bio().isBlank() || !p.followers().isBlank());
		}
		catch (RuntimeException ex) {
			log.debug("Instagram profile page not readable for @{}: {}", handle, ex.getMessage());
			return Optional.empty();
		}
	}

	private Optional<String> resolveHandleFromPost(String postCode, Instant deadline) {
		if (!Instant.now().isBefore(deadline)) {
			return Optional.empty();
		}
		try {
			String html = pageFetcher.fetch("https://search.yahoo.com/search?ei=UTF-8&p="
					+ URLEncoder.encode("instagram.com/p/" + postCode, StandardCharsets.UTF_8));
			for (WebSearchHit hit : yahooParser.parse(html)) {
				if (hit.url() == null || !hit.url().contains(postCode)) {
					continue;
				}
				Matcher author = POST_AUTHOR.matcher(hit.snippet() == null ? "" : hit.snippet());
				if (author.find()) {
					return Optional.of(author.group(1));
				}
			}
		}
		catch (RuntimeException ex) {
			log.debug("Could not resolve Instagram post {}: {}", postCode, ex.getMessage());
		}
		return Optional.empty();
	}

	static Target parseTarget(String raw) {
		if (raw == null || raw.isBlank()) {
			return null;
		}
		String trimmed = raw.trim();
		if (trimmed.startsWith("@")) {
			String handle = trimmed.substring(1).split("[/?\\s]")[0];
			return HANDLE.matcher(handle).matches() ? new Target(handle, null) : null;
		}
		try {
			URI uri = URI.create(trimmed.matches("(?i)^https?://.*") ? trimmed : "https://" + trimmed);
			String host = uri.getHost();
			if (host == null || !(host.equalsIgnoreCase("instagram.com") || host.toLowerCase(Locale.ROOT).endsWith(".instagram.com"))) {
				return null;
			}
			String[] segments = (uri.getPath() == null ? "" : uri.getPath()).replaceAll("^/+", "").split("/");
			if (segments.length == 0 || segments[0].isBlank()) {
				return null;
			}
			String first = segments[0];
			if (POST_SEGMENTS.contains(first.toLowerCase(Locale.ROOT))) {
				return segments.length > 1 && segments[1].matches("[A-Za-z0-9_-]{5,}")
						? new Target(null, segments[1]) : null;
			}
			return HANDLE.matcher(first).matches() ? new Target(first, null) : null;
		}
		catch (IllegalArgumentException ex) {
			return null;
		}
	}

	static Optional<Post> parsePost(WebSearchHit hit, String handle) {
		String url = hit.url() == null ? "" : hit.url().trim();
		if (!url.contains("instagram.com/")) {
			return Optional.empty();
		}
		String path = url.replaceFirst("^https?://[^/]+", "").toLowerCase(Locale.ROOT);
		if (!(path.contains("/p/") || path.contains("/reel/") || path.contains("/tv/"))) {
			return Optional.empty();
		}
		String snippet = hit.snippet() == null ? "" : hit.snippet().trim();
		String quotedHandle = Pattern.quote(handle);
		boolean ownedByUrl = path.startsWith("/" + handle.toLowerCase(Locale.ROOT) + "/");
		Pattern captionPattern = Pattern.compile(
				"comments?\\s*-\\s*@?" + quotedHandle + "\\s+\\S+\\s+(.{3,40}?\\d{4}):\\s*[\"“](.*)$",
				Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
		Matcher matcher = captionPattern.matcher(snippet);
		String date = "";
		String caption;
		if (matcher.find()) {
			date = matcher.group(1).trim();
			caption = matcher.group(2);
		}
		else if (ownedByUrl) {
			caption = DATE_PREFIX.matcher(snippet).replaceFirst("");
		}
		else {
			return Optional.empty();
		}
		caption = caption.replaceAll("[\"”]\\s*\\.?\\s*$", "").replaceAll("\\s+", " ").trim();
		if (caption.length() < MIN_CAPTION_CHARS) {
			return Optional.empty();
		}
		return Optional.of(new Post(url, date, caption));
	}

	static List<PassageChunk> toChunks(String handle, InstagramProfile profile, List<Post> posts) {
		List<PassageChunk> chunks = new ArrayList<>();
		if (profile != null) {
			StringBuilder intro = new StringBuilder("Instagram profile @").append(handle);
			if (profile.name() != null && !profile.name().isBlank() && !profile.name().equalsIgnoreCase(handle)) {
				intro.append(" (").append(profile.name()).append(')');
			}
			if (!profile.followers().isBlank()) {
				intro.append(", ").append(profile.followers()).append(" followers");
			}
			intro.append('.');
			if (!profile.bio().isBlank()) {
				intro.append(" Bio: ").append(profile.bio());
			}
			chunks.add(new PassageChunk(intro.toString(), "@" + handle + " on Instagram", ORIGIN_INSTAGRAM_PROFILE));
		}

		for (Post post : posts) {
			String date = post.date() != null ? post.date().trim() : "";
			String code = extractPostCode(post.url());
			String postLocator;
			if (!date.isBlank()) {
				postLocator = "@" + handle + ", post from " + date;
			}
			else if (!code.isBlank()) {
				postLocator = "@" + handle + ", post " + code;
			}
			else {
				postLocator = "@" + handle + " on Instagram";
			}
			String text = (date.isBlank() ? "Post" : "Post from " + date) + ": " + post.caption();
			String origin = post.origin() == PostOrigin.PAGE_CAPTION
					? ORIGIN_INSTAGRAM_POST_CAPTION
					: ORIGIN_INSTAGRAM_SNIPPET;
			chunks.add(new PassageChunk(text, postLocator, origin));
		}

		return chunks;
	}
}
