package com.expnai.relay.features.product.service;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import com.expnai.relay.features.distribute.growth.ChannelNumbersService;
import com.expnai.relay.domain.repository.RelayDistributeEventRepository;
import com.expnai.relay.domain.repository.RelaySubscriberRepository;
import com.expnai.relay.domain.entity.RelayChannel;
import com.expnai.relay.domain.entity.RelayMetric;
import com.expnai.relay.domain.entity.RelayProduct;
import com.expnai.relay.domain.entity.RelayPromoAsset;
import com.expnai.relay.domain.enums.RelayPromoAssetStatus;
import com.expnai.relay.domain.enums.RelayPromoAssetType;
import com.expnai.relay.domain.enums.RelayServiceStatus;
import com.expnai.relay.domain.repository.RelayChannelRepository;
import com.expnai.relay.domain.repository.RelayMetricRepository;
import com.expnai.relay.domain.repository.RelayProductRepository;
import com.expnai.relay.domain.repository.RelayPromoAssetRepository;
import com.expnai.relay.domain.repository.RelayServiceConnectionRepository;
import com.expnai.relay.features.distribute.catalog.DistributeChannelDef;
import com.expnai.relay.features.distribute.seo.SeoTitleInterest;
import com.expnai.relay.features.distribute.click.MarketplaceClickRedirectService;
import com.expnai.relay.features.product.dto.response.RelayProductResponse;
import com.expnai.relay.features.product.dto.response.RelayProductResponse.ChannelStateDto;
import com.expnai.relay.features.product.dto.response.RelayProductResponse.TitleInterestDto;
import com.expnai.relay.features.product.dto.response.RelayProductResponse.PromoPinDto;
import com.expnai.relay.features.product.dto.response.RelayProductResponse.PromoPostDto;
import com.expnai.relay.features.product.dto.response.RelayProductResponse.PromoReachDto;
import com.expnai.relay.features.product.dto.response.RelayProductResponse.PromoVideoDto;
import com.expnai.relay.features.product.dto.response.RelayProductResponse.PromotePinsDto;
import com.expnai.relay.features.product.dto.response.RelayProductResponse.PromoteStateDto;
import com.expnai.relay.features.promote.higgsfield.HiggsfieldClient;
import com.expnai.relay.features.promote.render.PromoteRenderEngineSelector;
import com.expnai.relay.features.promote.service.PromoPostResults;
import com.expnai.relay.features.promote.service.PromoPostResults.PlatformPostResult;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Fills product {@code distribute} / {@code promote} maps and metrics leads/visits
 * from persisted channel, promo-asset, and metric rows (zeros when none — never invented).
 */
@Component
public class RelayDistributePromoteReader {

	/**
	 * Real spend estimates for Wan 3.0 text-to-video at 480p (Higgsfield list floor
	 * $0.038/s x 20s). Ten Shorts ~= $7.60 — close to the prototype ~$7 hint.
	 */
	public static final BigDecimal PROMOTE_FIRST_VIDEO_USD = new BigDecimal("0.76");
	public static final BigDecimal PROMOTE_REMAINING_USD = new BigDecimal("6.84");
	public static final BigDecimal PROMOTE_TOTAL_ESTIMATE_USD = new BigDecimal("7.60");
	public static final int PROMOTE_BATCH_SIZE = 10;
	private static final int MAX_PIN_SAMPLES = 6;

	private final RelayChannelRepository channelRepository;
	private final RelayPromoAssetRepository promoAssetRepository;
	private final RelayMetricRepository metricRepository;
	private final MarketplaceClickRedirectService marketplaceClickRedirectService;
	private final ObjectMapper objectMapper;
	private final PromoteRenderEngineSelector renderEngineSelector;
	private final RelayProductRepository productRepository;
	private final RelayServiceConnectionRepository connectionRepository;

	public RelayDistributePromoteReader(
			RelayChannelRepository channelRepository,
			RelayPromoAssetRepository promoAssetRepository,
			RelayMetricRepository metricRepository,
			MarketplaceClickRedirectService marketplaceClickRedirectService,
			ObjectMapper objectMapper,
			PromoteRenderEngineSelector renderEngineSelector) {
		this(channelRepository, promoAssetRepository, metricRepository, marketplaceClickRedirectService,
				objectMapper, renderEngineSelector, null, null);
	}

	@Autowired
	public RelayDistributePromoteReader(
			RelayChannelRepository channelRepository,
			RelayPromoAssetRepository promoAssetRepository,
			RelayMetricRepository metricRepository,
			MarketplaceClickRedirectService marketplaceClickRedirectService,
			ObjectMapper objectMapper,
			PromoteRenderEngineSelector renderEngineSelector,
			RelayProductRepository productRepository,
			RelayServiceConnectionRepository connectionRepository) {
		this.channelRepository = channelRepository;
		this.promoAssetRepository = promoAssetRepository;
		this.metricRepository = metricRepository;
		this.marketplaceClickRedirectService = marketplaceClickRedirectService;
		this.objectMapper = objectMapper;
		this.renderEngineSelector = renderEngineSelector;
		this.productRepository = productRepository;
		this.connectionRepository = connectionRepository;
	}

	@Autowired(required = false)
	private RelayDistributeEventRepository events;

	@Autowired(required = false)
	private RelaySubscriberRepository subscribers;

	@Autowired(required = false)
	private ChannelNumbersService numbers;

	@Transactional(readOnly = true)
	public RelayProductResponse enrich(RelayProductResponse response, Long productId) {
		Map<String, ChannelStateDto> distribute = toDistribute(
				channelRepository.findByProductIdOrderByIdAsc(productId));
		List<RelayPromoAsset> videos = promoAssetRepository
				.findByProductIdAndAssetTypeOrderByIdAsc(productId, RelayPromoAssetType.VIDEO);
		List<RelayPromoAsset> pins = promoAssetRepository
				.findByProductIdAndAssetTypeOrderByIdAsc(productId, RelayPromoAssetType.IMAGE);
		PromoteStateDto promote = toPromote(productId, videos, pins);
		int[] leadVisit = sumLeadsVisits(metricRepository.findByProductId(productId));
		if (events != null && subscribers != null) {
			leadVisit[0] = (int) subscribers.countByProductIdAndConfirmedAtIsNotNullAndUnsubscribedAtIsNull(productId);
			leadVisit[1] = (int) events.countByProductIdAndEventTypeAndCreatedAtAfter(
					productId, "view", Instant.now().minus(Duration.ofDays(30)));
		}
		return response.withDistributePromote(distribute, promote, leadVisit[0], leadVisit[1]);
	}

	private Map<String, ChannelStateDto> toDistribute(List<RelayChannel> channels) {
		Map<String, ChannelStateDto> map = new LinkedHashMap<>();
		for (RelayChannel channel : channels) {
			if (channel.getChannelType() == null || channel.getChannelType().isBlank()) {
				continue;
			}
			String key = channel.getChannelType().trim().toLowerCase(Locale.ROOT);
			Map<String, Object> settings = parseSettings(channel.getSettingsJson());
			boolean setting = isSettingUp(settings);
			String note = settings.get("note") != null ? String.valueOf(settings.get("note")) : null;
			String clickUrl = null;
			if ("seo".equals(key) && channel.isEnabled() && channel.getId() != null) {
				clickUrl = marketplaceClickRedirectService.publicTrackUrl(channel.getId());
				if (clickUrl == null && settings.get("clickUrl") != null) {
					clickUrl = String.valueOf(settings.get("clickUrl"));
				}
			}
			TitleInterestDto titleAInterest = null;
			TitleInterestDto titleBInterest = null;
			String titleA = null;
			String titleB = null;
			String titlePhase = null;
			String titleSwitchAt = null;
			String titleEndsAt = null;
			if ("seo".equals(key)) {
				if (channel.isEnabled()) {
					titleAInterest = titleInterest(settings, "A");
					titleBInterest = titleInterest(settings, "B");
				}
				note = withoutClickCounts(note);
				titleA = variantTitle(settings.get("titleVariants"), "A");
				titleB = variantTitle(settings.get("titleVariants"), "B");
				Map<String, Object> ab = asMap(settings.get("abTest"));
				titlePhase = text(ab.get("phase"));
				titleSwitchAt = text(ab.get("switchAt"));
				titleEndsAt = text(ab.get("endsAt"));
			}
			map.put(key, new ChannelStateDto(
					channel.isEnabled(),
					setting ? Boolean.TRUE : null,
					channel.getWeekNumber(),
					channel.getClicks() != null ? channel.getClicks() : (channel.isEnabled() ? 0 : null),
					note,
					clickUrl,
					titleAInterest,
					titleBInterest,
					titleA,
					titleB,
					titlePhase,
					titleSwitchAt,
					titleEndsAt,
					upcoming(settings.get("nextApproveAt")),
					numbers != null && channel.isEnabled() ? numbers.numbers(channel, settings) : null,
					channel.isEnabled() ? ChannelNumbersService.extras(settings) : null));
		}
		return map;
	}

	private static String upcoming(Object value) {
		try {
			return value != null && Instant.parse(String.valueOf(value)).isAfter(Instant.now())
					? String.valueOf(value)
					: null;
		}
		catch (Exception ex) {
			return null;
		}
	}

	private Map<String, Object> parseSettings(String settingsJson) {
		if (settingsJson == null || settingsJson.isBlank()) {
			return Map.of();
		}
		try {
			Map<String, Object> parsed = objectMapper.readValue(
					settingsJson, new TypeReference<Map<String, Object>>() {
					});
			return parsed != null ? parsed : Map.of();
		}
		catch (Exception ignored) {
			return Map.of();
		}
	}

	/** Null until the title has been live, so nothing shows for a title still waiting its turn. */
	private static TitleInterestDto titleInterest(Map<String, Object> settings, String id) {
		String title = SeoTitleInterest.liveTitle(settings, id);
		if (title == null) {
			return null;
		}
		Map<?, ?> entry = SeoTitleInterest.stored(settings, id, title);
		Integer score = interestScore(entry.get("score"));
		if (score != null) {
			return new TitleInterestDto(score, direction(entry.get("direction")), null);
		}
		return new TitleInterestDto(null, null, entry.get("error") == null ? "PENDING" : "UNAVAILABLE");
	}

	/** Notes saved before click counts were hidden still carry "(A 2 vs B 1 clicks)". */
	private static String withoutClickCounts(String note) {
		return note == null ? null : note.replaceFirst(" \\(A \\d+ vs B \\d+ clicks\\)", "");
	}

	private static Integer interestScore(Object value) {
		if (!(value instanceof Number number)) {
			return null;
		}
		int score = number.intValue();
		if (score < 0 || score > 100) {
			return null;
		}
		return score;
	}

	private static String direction(Object value) {
		if (!(value instanceof String text)) {
			return null;
		}
		String trimmed = text.trim().toLowerCase(Locale.ROOT);
		return switch (trimmed) {
			case "rising", "steady", "declining" -> trimmed;
			default -> null;
		};
	}

	@SuppressWarnings("unchecked")
	private static String variantTitle(Object raw, String id) {
		if (!(raw instanceof List<?> list)) {
			return null;
		}
		for (Object item : list) {
			if (!(item instanceof Map<?, ?> map)) {
				continue;
			}
			if (!id.equalsIgnoreCase(String.valueOf(map.get("id")))) {
				continue;
			}
			Object title = map.get("title");
			if (title == null) {
				return null;
			}
			String trimmed = String.valueOf(title).trim();
			return trimmed.isEmpty() ? null : trimmed;
		}
		return null;
	}

	@SuppressWarnings("unchecked")
	private static Map<String, Object> asMap(Object value) {
		if (!(value instanceof Map<?, ?> map)) {
			return Map.of();
		}
		Map<String, Object> out = new LinkedHashMap<>();
		map.forEach((k, v) -> out.put(String.valueOf(k), v));
		return out;
	}

	private static String text(Object value) {
		if (!(value instanceof String raw)) {
			return null;
		}
		String trimmed = raw.trim();
		return trimmed.isEmpty() ? null : trimmed;
	}

	private boolean isSettingUp(Map<String, Object> parsed) {
		if (parsed == null || parsed.isEmpty()) {
			return false;
		}
		Object value = parsed.get("setting");
		if (value == null) {
			value = parsed.get("settingUp");
		}
		return Boolean.TRUE.equals(value) || "true".equalsIgnoreCase(String.valueOf(value));
	}

	private PromoteStateDto toPromote(Long productId, List<RelayPromoAsset> videos, List<RelayPromoAsset> pins) {
		PromotePinsDto pinsDto = toPins(productId, pins);
		String engineId = renderEngineSelector != null ? renderEngineSelector.engineIdFor(true) : "flipthrough";
		boolean requiresHiggsfield = renderEngineSelector != null && renderEngineSelector.requiresHiggsfieldFor(true);
		boolean freeEngine = !requiresHiggsfield;
		PromoReachDto reach = resolveReach(productId, videos, pins);

		if (videos == null || videos.isEmpty()) {
			BigDecimal est = freeEngine ? null : PROMOTE_TOTAL_ESTIMATE_USD;
			BigDecimal next = freeEngine ? null : PROMOTE_FIRST_VIDEO_USD;
			return new PromoteStateDto(
					List.of(),
					"todo",
					false,
					est,
					next,
					null,
					null,
					pinsDto,
					engineId,
					requiresHiggsfield,
					PROMOTE_BATCH_SIZE,
					reach);
		}
		List<PromoVideoDto> videoDtos = videos.stream()
				.map(asset -> toVideoDto(asset, reach))
				.toList();
		boolean scheduled = videos.stream().anyMatch(a -> a.getStatus() == RelayPromoAssetStatus.SCHEDULED);
		String status = promoteStatus(videos);
		BigDecimal estimate = freeEngine ? null : PROMOTE_TOTAL_ESTIMATE_USD;
		BigDecimal nextSpend = freeEngine ? null : switch (status) {
			case "todo", "running" -> PROMOTE_FIRST_VIDEO_USD;
			case "gate" -> PROMOTE_REMAINING_USD;
			default -> null;
		};
		if ("done".equals(status) || scheduled) {
			estimate = null;
		}
		String groundingSummary = extractGroundingSummary(videos);
		String lastError = videos.stream()
				.map(RelayPromoAsset::getErrorMessage)
				.filter(m -> m != null && !m.isBlank())
				.reduce((first, second) -> second)
				.orElse(null);

		return new PromoteStateDto(videoDtos, status, scheduled, estimate, nextSpend, groundingSummary, lastError, pinsDto, engineId, requiresHiggsfield, PROMOTE_BATCH_SIZE, reach);
	}

	private PromoVideoDto toVideoDto(RelayPromoAsset asset, PromoReachDto reach) {
		Map<String, PlatformPostResult> results = PromoPostResults.read(objectMapper, asset.getPostResultsJson());
		List<String> platforms = PromoPostResults.parsePlatforms(asset.getSchedulePlatforms());
		if (platforms.isEmpty() && asset.getStatus() == RelayPromoAssetStatus.SCHEDULED) {
			Set<String> inferred = new LinkedHashSet<>();
			for (String k : results.keySet()) {
				if (PromoPostResults.SUPPORTED_PLATFORMS.contains(k)) {
					inferred.add(k);
				}
			}
			if (inferred.isEmpty() && reach != null) {
				if (reach.youtube()) {
					inferred.add("youtube");
				}
				if (reach.tiktok()) {
					inferred.add("tiktok");
				}
			}
			platforms = new ArrayList<>(inferred);
		}

		Set<String> postPlatforms = new LinkedHashSet<>(platforms);
		for (String k : results.keySet()) {
			if (PromoPostResults.SUPPORTED_PLATFORMS.contains(k)) {
				postPlatforms.add(k);
			}
		}

		List<PromoPostDto> posts = new ArrayList<>();
		for (String p : postPlatforms) {
			PlatformPostResult r = results.get(p);
			if (r == null) {
				if (asset.getStatus() == RelayPromoAssetStatus.SCHEDULED) {
					posts.add(new PromoPostDto(p, PromoPostResults.STATUS_SCHEDULED, null, null));
				}
			}
			else {
				String postStatus = r.status();
				String postUrl = ("youtube".equals(p) && PromoPostResults.STATUS_POSTED.equals(postStatus))
						? PromoPostResults.youtubeShortsUrl(r.id())
						: null;
				String postError = (PromoPostResults.STATUS_FAILED.equals(postStatus)
						|| PromoPostResults.STATUS_RECONNECT.equals(postStatus))
								? r.error()
								: null;
				posts.add(new PromoPostDto(p, postStatus, postUrl, postError));
			}
		}

		String caption = asset.getCaption() != null && !asset.getCaption().isBlank() ? asset.getCaption() : null;
		String scheduledFor = asset.getScheduledFor() != null ? asset.getScheduledFor().toString() : null;
		return new PromoVideoDto(
				asset.getId() != null ? String.valueOf(asset.getId()) : null,
				asset.getTitle() != null ? asset.getTitle() : "",
				asset.getDuration() != null ? asset.getDuration() : "",
				videoStatus(asset.getStatus()),
				publicVideoUrl(asset.getUrl()),
				caption,
				scheduledFor,
				platforms,
				posts);
	}

	private PromoReachDto resolveReach(Long productId, List<RelayPromoAsset> videos, List<RelayPromoAsset> pins) {
		if (connectionRepository == null) {
			return new PromoReachDto(false, false);
		}
		Long userId = extractUserId(videos);
		if (userId == null) {
			userId = extractUserId(pins);
		}
		if (userId == null && productRepository != null && productId != null) {
			userId = productRepository.findById(productId)
					.map(RelayProduct::getUser)
					.map(u -> u.getId())
					.orElse(null);
		}
		if (userId == null) {
			return new PromoReachDto(false, false);
		}
		boolean youtube = !DistributeChannelDef.isComingSoon("youtube")
				&& connectionRepository.findFirstByUserIdAndServiceIdIgnoreCaseAndStatusOrderByCreatedAtDesc(
						userId, "youtube", RelayServiceStatus.CONNECTED).isPresent();
		boolean tiktok = !DistributeChannelDef.isComingSoon("tiktok")
				&& connectionRepository.findFirstByUserIdAndServiceIdIgnoreCaseAndStatusOrderByCreatedAtDesc(
						userId, "tiktok", RelayServiceStatus.CONNECTED).isPresent();
		return new PromoReachDto(youtube, tiktok);
	}

	private static Long extractUserId(List<RelayPromoAsset> assets) {
		if (assets == null) {
			return null;
		}
		for (RelayPromoAsset a : assets) {
			if (a != null && a.getProduct() != null && a.getProduct().getUser() != null
					&& a.getProduct().getUser().getId() != null) {
				return a.getProduct().getUser().getId();
			}
		}
		return null;
	}

	private PromotePinsDto toPins(Long productId, List<RelayPromoAsset> pins) {
		if (pins == null || pins.isEmpty()) {
			return new PromotePinsDto(0, 0, 0, "todo", List.of());
		}
		int ready = 0;
		int running = 0;
		for (RelayPromoAsset pin : pins) {
			if (pin.getStatus() == RelayPromoAssetStatus.DONE || pin.getStatus() == RelayPromoAssetStatus.SCHEDULED) {
				ready++;
			}
			else if (pin.getStatus() == RelayPromoAssetStatus.RUNNING) {
				running++;
			}
		}
		String pinStatus = running > 0 ? "running" : (ready > 0 ? "ready" : "todo");
		List<PromoPinDto> samples = pins.stream()
				.filter(p -> p.getId() != null)
				.limit(MAX_PIN_SAMPLES)
				.map(p -> new PromoPinDto(
						String.valueOf(p.getId()),
						p.getTitle() != null ? p.getTitle() : "Pin graphic",
						"/api/products/" + productId + "/promote/pins/" + p.getId(),
						p.getCaption(),
						videoStatus(p.getStatus())))
				.toList();
		return new PromotePinsDto(pins.size(), ready, running, pinStatus, samples);
	}

	private String extractGroundingSummary(List<RelayPromoAsset> videos) {
		for (RelayPromoAsset asset : videos) {
			String raw = asset.getSourceMediaJson();
			if (raw == null || raw.isBlank()) {
				continue;
			}
			try {
				JsonNode node = objectMapper.readTree(raw);
				String summary = node.path("summary").asText("").trim();
				if (!summary.isEmpty()) {
					return summary;
				}
			}
			catch (Exception ignored) {
			}
		}
		return null;
	}

	private static String videoStatus(RelayPromoAssetStatus status) {
		if (status == null) {
			return "todo";
		}
		if (status == RelayPromoAssetStatus.GATE || status == RelayPromoAssetStatus.REVIEW) {
			return "review";
		}
		return status.getCode().toLowerCase(Locale.ROOT);
	}

	/** Strictly expose only completed playable HTTPS video URLs to the frontend. */
	private static String publicVideoUrl(String url) {
		if (!HiggsfieldClient.isPlayableHttpsUrl(url)) {
			return null;
		}
		return url.trim();
	}

	private static String promoteStatus(List<RelayPromoAsset> videos) {
		if (videos.stream().anyMatch(a -> a.getStatus() == RelayPromoAssetStatus.RUNNING)) {
			return "running";
		}
		if (videos.stream().anyMatch(a -> a.getStatus() == RelayPromoAssetStatus.GATE
				|| a.getStatus() == RelayPromoAssetStatus.REVIEW)) {
			return "gate";
		}
		if (videos.stream().allMatch(a -> a.getStatus() == null || a.getStatus() == RelayPromoAssetStatus.TODO)) {
			return "todo";
		}
		return "done";
	}

	/** Returns [leads, visits] summed from metric rows; never invents non-zero values. */
	private static int[] sumLeadsVisits(List<RelayMetric> metrics) {
		int leads = 0;
		int visits = 0;
		if (metrics != null) {
			for (RelayMetric metric : metrics) {
				if (metric.getLeads() != null) {
					leads += metric.getLeads();
				}
				if (metric.getVisits() != null) {
					visits += metric.getVisits();
				}
			}
		}
		return new int[] { leads, visits };
	}
}
