package com.expnai.relay.features.distribute.growth;

import java.io.IOException;
import java.nio.file.Files;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.expnai.relay.domain.entity.RelayBrand;
import com.expnai.relay.domain.entity.RelayChannel;
import com.expnai.relay.domain.entity.RelayDistributeJob;
import com.expnai.relay.domain.entity.RelayProduct;
import com.expnai.relay.domain.entity.RelayPromoAsset;
import com.expnai.relay.domain.entity.RelayServiceConnection;
import com.expnai.relay.domain.enums.RelayPromoAssetStatus;
import com.expnai.relay.domain.enums.RelayPromoAssetType;
import com.expnai.relay.domain.enums.RelayServiceStatus;
import com.expnai.relay.domain.repository.RelayBrandRepository;
import com.expnai.relay.domain.repository.RelayChannelRepository;
import com.expnai.relay.domain.repository.RelayDistributeJobRepository;
import com.expnai.relay.domain.repository.RelayProductRepository;
import com.expnai.relay.domain.repository.RelayPromoAssetRepository;
import com.expnai.relay.domain.repository.RelayServiceConnectionRepository;
import com.expnai.relay.features.distribute.dto.PostedPinResponse;
import com.expnai.relay.features.pinterest.PinterestApiClient;
import com.expnai.relay.features.pinterest.PinterestTokenService;
import com.expnai.relay.features.product.storage.FileStorageService;
import com.expnai.relay.features.promote.service.PromoPinMapper;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

import lombok.RequiredArgsConstructor;

/**
 * The 60-day pin plan: two pins a day, each of the 40 images going to three of the four boards on
 * different days. A weekly approval releases the next 14.
 */
@Service
@RequiredArgsConstructor
public class PinScheduleService implements DistributeJobHandler {

	public static final String JOB = "pin";
	static final int PER_WEEK = 14;
	static final int IMAGES = 40;
	static final int TOTAL = 120;

	private static final Logger log = LoggerFactory.getLogger(PinScheduleService.class);

	private final DistributeJobService jobs;
	private final RelayDistributeJobRepository jobRepository;
	private final DistributeProductReader reader;
	private final DistributeLinks links;
	private final RelayProductRepository products;
	private final RelayChannelRepository channels;
	private final RelayBrandRepository brands;
	private final RelayPromoAssetRepository assets;
	private final RelayServiceConnectionRepository connections;
	private final PinterestTokenService tokens;
	private final PinterestApiClient pinterest;
	private final FileStorageService storage;
	private final ObjectMapper objectMapper;

	record Image(String storageKey, String title, String caption) {
	}

	/** Pins already posted for a product, newest first. Read-only: no Pinterest call. */
	@Transactional(readOnly = true)
	public List<PostedPinResponse> postedPins(Long productId) {
		RelayProduct product = products.findById(productId).orElse(null);
		if (product == null) {
			return List.of();
		}
		// The enabled-only reader hides a turned-off channel, so look the row up directly.
		RelayChannel channel = channels.findByProductIdAndChannelTypeIgnoreCase(productId, "pinterest").orElse(null);
		Map<String, String> titles = pinTitles(channel);
		String fallback = reader.title(product);
		LinkedHashMap<String, PostedPinResponse> byId = new LinkedHashMap<>();
		jobRepository.findByProductIdAndJobTypeAndStatus(productId, JOB, "DONE").stream()
				.filter(job -> job.getResult() != null && job.getResult().matches("\\d+"))
				.sorted((a, b) -> {
					Instant aAt = a.getUpdatedAt();
					Instant bAt = b.getUpdatedAt();
					if (aAt == null && bAt == null) {
						return 0;
					}
					if (aAt == null) {
						return 1;
					}
					if (bAt == null) {
						return -1;
					}
					return bAt.compareTo(aAt);
				})
				.forEach(job -> byId.putIfAbsent(job.getResult(), new PostedPinResponse(
						job.getResult(),
						titles.getOrDefault(job.getResult(), fallback),
						"https://www.pinterest.com/pin/" + job.getResult() + "/",
						job.getUpdatedAt())));
		return List.copyOf(byId.values());
	}

	/** The pin titles kept in the Pinterest channel's settings; empty when unreadable. */
	private Map<String, String> pinTitles(RelayChannel channel) {
		if (channel == null) {
			return Map.of();
		}
		try {
			Object parsed = objectMapper.readValue(channel.getSettingsJson(), Object.class);
			if (parsed instanceof Map<?, ?> settings && settings.get("pinTitles") instanceof Map<?, ?> titles) {
				Map<String, String> result = new LinkedHashMap<>();
				titles.forEach((key, value) -> {
					if (key != null && value instanceof String title && !title.isBlank()) {
						result.put(String.valueOf(key), title);
					}
				});
				return result;
			}
		} catch (Exception ignored) {
			// Bad settings JSON: fall back to the product title for every pin.
		}
		return Map.of();
	}

	/** Queues this week's pins; returns how many are waiting. */
	@Transactional
	public int queueWeek(Long productId, int week) {
		int size = weekSize(week);
		for (int i = 0; i < size; i++) {
			int number = (week - 1) * PER_WEEK + i;
			jobs.schedule(productId, JOB, null,
					Instant.now().plus(Duration.ofDays(i / 2)).plus(Duration.ofHours(8L * (i % 2))),
					"pin:" + productId + ":" + number, String.valueOf(number));
		}
		return size;
	}

	/** How many pins the given week of the plan holds: 14, fewer in the last week, then none. */
	static int weekSize(int week) {
		return Math.clamp(TOTAL - (week - 1) * PER_WEEK, 0, PER_WEEK);
	}

	@Override
	public String jobType() {
		return JOB;
	}

	@Transactional
	@Override
	public String run(RelayDistributeJob job) {
		RelayProduct product = products.findById(job.getProductId()).orElse(null);
		RelayChannel channel = product != null ? reader.channel(product.getId(), "pinterest") : null;
		if (channel == null) {
			return "skipped: channel off";
		}
		if (!links.isPublic()) {
			throw new IllegalStateException("The public web address is not configured");
		}
		List<Image> images = images(product);
		boolean graphicsReady = assets.findByProductIdAndAssetTypeOrderByIdAsc(
				product.getId(), RelayPromoAssetType.IMAGE).stream()
				.anyMatch(a -> a.getStatus() == RelayPromoAssetStatus.DONE && a.getUrl() != null);
		if (!graphicsReady) {
			throw new DeferJobException("Pin graphics are not ready yet", Duration.ofHours(6));
		}
		List<String> boards = boardIds(channel);
		if (boards.isEmpty()) {
			throw new IllegalStateException("No Pinterest boards; turn the channel off and on again");
		}
		int number = Integer.parseInt(job.getData());
		if (number / images.size() >= 3) {
			return "skipped: every image has been posted three times";
		}
		int index = number % images.size();
		Image image = images.get(index);
		String board = boards.get((index + number / images.size()) % boards.size());
		byte[] bytes = read(image.storageKey());
		String title = reader.title(product);
		String description = buildDescription(image, product);
		String pinId = pinterest.createImagePin(
				token(product),
				board,
				image.title() != null ? image.title() : title,
				description,
				links.tracked(channel.getId(), product.getId(), "pinterest"),
				bytes,
				image.storageKey().toLowerCase().endsWith(".png") ? "image/png" : "image/jpeg").id();
		savePinTitle(channel, pinId, image.title() != null ? image.title() : title);
		return pinId;
	}

	/** Caption with old utm junk stripped, then keywords appended; <=500 chars, keywords intact. */
	static String buildDescription(Image image, RelayProduct product) {
		String caption = PromoPinMapper.stripOldUtm(image != null ? image.caption() : null);
		String kw = keywordsText(product);
		if (kw.isBlank()) {
			return trimToWord(caption, 500);
		}
		if (caption.isEmpty()) {
			return trimToWord(kw, 500);
		}
		String suffix = " " + kw;
		if (caption.length() + suffix.length() <= 500) {
			return caption + suffix;
		}
		int budget = 500 - suffix.length();
		String trimmed = trimToWord(caption, budget);
		return trimmed.isEmpty() ? kw : trimmed + suffix;
	}

	private static String trimToWord(String text, int maxLen) {
		if (maxLen <= 0 || text == null || text.isEmpty()) {
			return "";
		}
		if (text.length() <= maxLen) {
			return text;
		}
		if (Character.isWhitespace(text.charAt(maxLen))) {
			return text.substring(0, maxLen).trim();
		}
		int lastSpace = text.lastIndexOf(' ', maxLen);
		if (lastSpace > 0) {
			return text.substring(0, lastSpace).trim();
		}
		return text.substring(0, maxLen);
	}

	private void savePinTitle(RelayChannel channel, String pinId, String title) {
		try {
			Map<String, Object> settings = settings(channel);
			Object existing = settings.get("pinTitles");
			Map<String, Object> titles = new LinkedHashMap<>();
			if (existing instanceof Map<?, ?> map) {
				map.forEach((k, v) -> titles.put(String.valueOf(k), v));
			}
			titles.put(pinId, title);
			settings.put("pinTitles", titles);
			channel.setSettingsJson(objectMapper.writeValueAsString(settings));
			channels.save(channel);
		} catch (Exception ex) {
			log.warn("Saving pin title failed channelId={}: {}", channel.getId(), ex.getMessage());
		}
	}

	/** Keywords: marketResearchJson "keywords" + pocket niche, deduped ignoring case, max 6. */
	static List<String> buyerKeywords(RelayProduct product) {
		LinkedHashMap<String, String> seen = new LinkedHashMap<>();
		if (product != null && product.getMarketResearchJson() != null && !product.getMarketResearchJson().isBlank()) {
			try {
				Object parsed = new ObjectMapper().readValue(product.getMarketResearchJson(), Object.class);
				if (parsed instanceof Map<?, ?> map && map.get("keywords") instanceof List<?> list) {
					for (Object v : list) {
						if (v instanceof String s && !s.isBlank()) addKeyword(seen, s);
					}
				}
			} catch (Exception ignored) {
				// Bad JSON -> niche only
			}
		}
		if (product != null && product.getChosenPocket() != null && product.getChosenPocket().getNiche() != null) {
			addKeyword(seen, product.getChosenPocket().getNiche());
		}
		return new ArrayList<>(seen.values()).subList(0, Math.min(6, seen.size()));
	}

	private static void addKeyword(LinkedHashMap<String, String> seen, String raw) {
		String k = raw.replaceAll("\\s+", " ").trim();
		if (k.isBlank() || seen.size() >= 6) return;
		seen.putIfAbsent(k.toLowerCase(java.util.Locale.ROOT), k);
	}

	static String keywordsText(RelayProduct product) {
		List<String> kw = buyerKeywords(product);
		if (kw.isEmpty()) {
			return "";
		}
		List<String> kept = new ArrayList<>();
		int length = "Topics: ".length() + ".".length();
		for (String item : kw) {
			int added = (kept.isEmpty() ? 0 : 2) + item.length();
			if (length + added <= 140) {
				kept.add(item);
				length += added;
			}
		}
		return kept.isEmpty() ? "" : "Topics: " + String.join(", ", kept) + ".";
	}

	/** Cover mockups first, then the page graphics made in Promote. */
	List<Image> images(RelayProduct product) {
		List<Image> images = new ArrayList<>();
		String title = reader.title(product);
		String headline = product.getChosenPocket() != null && product.getChosenPocket().getHeadline() != null
				&& !product.getChosenPocket().getHeadline().isBlank()
				? product.getChosenPocket().getHeadline().trim() : null;
		for (String key : coverKeys(product.getId())) {
			images.add(new Image(key, title, headline != null ? headline : title));
		}
		for (RelayPromoAsset asset : assets.findByProductIdAndAssetTypeOrderByIdAsc(
				product.getId(), RelayPromoAssetType.IMAGE)) {
			if (asset.getStatus() == RelayPromoAssetStatus.DONE && asset.getUrl() != null) {
				images.add(new Image(asset.getUrl(), asset.getTitle(), asset.getCaption()));
			}
		}
		return images.size() > IMAGES ? images.subList(0, IMAGES) : images;
	}

	private List<String> coverKeys(Long productId) {
		String json = brands.findByProductId(productId).map(RelayBrand::getCoverImageKeysJson).orElse(null);
		if (json == null) {
			return List.of();
		}
		try {
			Object parsed = objectMapper.readValue(json, Object.class);
			Iterable<?> values = parsed instanceof Map<?, ?> map ? map.values()
					: parsed instanceof List<?> list ? list : List.of();
			List<String> keys = new ArrayList<>();
			for (Object value : values) {
				if (value instanceof String key && key.startsWith("products/")) {
					keys.add(key);
				}
			}
			return keys;
		}
		catch (Exception ex) {
			return List.of();
		}
	}

	List<String> boardIds(RelayChannel channel) {
		Object boards = settings(channel).get("boards");
		List<String> ids = new ArrayList<>();
		if (boards instanceof List<?> list) {
			for (Object item : list) {
				if (item instanceof Map<?, ?> board && board.get("id") != null
						&& !String.valueOf(board.get("id")).isBlank()) {
					ids.add(String.valueOf(board.get("id")));
				}
			}
		}
		return ids;
	}

	private byte[] read(String storageKey) {
		try {
			return Files.readAllBytes(storage.resolvePath(storageKey));
		}
		catch (IOException ex) {
			throw new IllegalStateException("Pin image file is missing");
		}
	}

	private String token(RelayProduct product) {
		RelayServiceConnection conn = connections
				.findFirstByUserIdAndServiceIdIgnoreCaseAndStatusOrderByCreatedAtDesc(
						product.getUser().getId(), "pinterest", RelayServiceStatus.CONNECTED)
				.orElseThrow(() -> new IllegalStateException("Pinterest is not connected"));
		return tokens.requireAccessToken(conn);
	}

	/** Reads impressions, clicks and saves for posted pins into the channel. */
	@Transactional
	public void refreshStats() {
		for (RelayChannel channel : channels.findByChannelTypeIgnoreCaseAndEnabledTrue("pinterest")) {
			try {
				refreshStats(channel);
			}
			catch (Exception ex) {
				log.warn("Pin stats failed channelId={}: {}", channel.getId(), ex.getMessage());
			}
		}
	}

	private void refreshStats(RelayChannel channel) throws Exception {
		List<RelayDistributeJob> posted = jobRepository.findByProductIdAndJobTypeAndStatus(
				channel.getProduct().getId(), JOB, "DONE").stream()
				.filter(j -> j.getResult() != null && !j.getResult().startsWith("skipped"))
				.toList();
		if (posted.isEmpty()) {
			return;
		}
		String access = token(channel.getProduct());
		LocalDate today = LocalDate.now(ZoneOffset.UTC);
		long impressions = 0;
		long clicks = 0;
		long saves = 0;
		String bestPinId = null;
		long bestImpressions = 0;
		for (RelayDistributeJob job : posted) {
			var stats = pinterest.getPinStats(access, job.getResult(), today.minusDays(89), today);
			impressions += stats.impressions();
			clicks += stats.clicks();
			saves += stats.saves();
			if (stats.impressions() > bestImpressions) {
				bestImpressions = stats.impressions();
				bestPinId = job.getResult();
			}
		}
		Map<String, Object> settings = settings(channel);
		settings.put("stats", Map.of("impressions", impressions, "clicks", clicks, "saves", saves));
		String note = "Pinned " + posted.size() + " of " + TOTAL + ".";
		if (bestPinId != null && bestImpressions > 0 && settings.get("pinTitles") instanceof Map<?, ?> titles) {
			Object rawTitle = titles.get(bestPinId);
			if (rawTitle instanceof String title && !title.isBlank()) {
				note += " Best pin: '" + title.trim() + "' ("
						+ String.format(Locale.US, "%,d", bestImpressions) + " impressions).";
			}
		}
		settings.put("note", note);
		channel.setSettingsJson(objectMapper.writeValueAsString(settings));
		channels.save(channel);
	}

	private Map<String, Object> settings(RelayChannel channel) {
		try {
			return channel.getSettingsJson() == null ? new LinkedHashMap<>()
					: objectMapper.readValue(channel.getSettingsJson(), new TypeReference<>() {
					});
		}
		catch (Exception ex) {
			return new LinkedHashMap<>();
		}
	}
}
