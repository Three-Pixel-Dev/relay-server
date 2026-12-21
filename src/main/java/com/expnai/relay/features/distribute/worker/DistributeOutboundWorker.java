package com.expnai.relay.features.distribute.worker;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import com.expnai.relay.common.persistence.AuditUserContext;
import com.expnai.relay.domain.entity.RelayBatch;
import com.expnai.relay.domain.entity.RelayBrand;
import com.expnai.relay.domain.entity.RelayChannel;
import com.expnai.relay.domain.entity.RelayMetric;
import com.expnai.relay.domain.entity.RelayProduct;
import com.expnai.relay.domain.entity.RelayServiceConnection;
import com.expnai.relay.domain.entity.RelayWhopProduct;
import com.expnai.relay.domain.enums.RelayServiceStatus;
import com.expnai.relay.domain.repository.RelayBatchRepository;
import com.expnai.relay.domain.repository.RelayBrandRepository;
import com.expnai.relay.domain.repository.RelayChannelRepository;
import com.expnai.relay.domain.repository.RelayMetricRepository;
import com.expnai.relay.domain.repository.RelayServiceConnectionRepository;
import com.expnai.relay.domain.repository.RelayWhopProductRepository;
import com.expnai.relay.features.distribute.click.MarketplaceClickRedirectService;
import com.expnai.relay.features.distribute.discovery.RelayDiscoveryService;
import com.expnai.relay.features.distribute.growth.DistributeLinks;
import com.expnai.relay.features.distribute.growth.LeadSequenceService;
import com.expnai.relay.features.distribute.remote.DistributeRemoteStopService;
import com.expnai.relay.features.distribute.seo.SeoTitleAbTestService;
import com.expnai.relay.features.pinterest.PinterestApiClient;
import com.expnai.relay.features.pinterest.PinterestTokenService;
import com.expnai.relay.features.pinterest.config.PinterestProperties;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

import lombok.RequiredArgsConstructor;

/**
 * After week approve: run channel outbound work (pins, beehiiv sequence, discovery blast,
 * affiliate readiness, paid activate + $50 hard stop).
 */
@Service
@RequiredArgsConstructor
public class DistributeOutboundWorker {

	private static final Logger log = LoggerFactory.getLogger(DistributeOutboundWorker.class);

	private final RelayBatchRepository batchRepository;
	private final RelayChannelRepository channelRepository;
	private final RelayBrandRepository brandRepository;
	private final RelayWhopProductRepository whopProductRepository;
	private final RelayMetricRepository metricRepository;
	private final RelayServiceConnectionRepository connectionRepository;
	private final PinterestTokenService pinterestTokenService;
	private final PinterestApiClient pinterestApiClient;
	private final PinterestProperties pinterestProperties;
	private final RelayDiscoveryService discoveryService;
	private final SeoTitleAbTestService seoTitleAbTestService;
	private final MarketplaceClickRedirectService marketplaceClickRedirectService;
	private final ObjectMapper objectMapper;
	private final TransactionTemplate transactionTemplate;
	private final DistributeRemoteStopService remoteStopService;
	private final LeadSequenceService leadSequence;
	private final DistributeLinks links;

	@Async("relayIngestionTaskExecutor")
	public void processBatchAsync(Long batchId, Long userId) {
		AuditUserContext.setCurrentUserId(userId);
		try {
			transactionTemplate.executeWithoutResult(status -> processBatch(batchId));
		}
		catch (Exception ex) {
			log.error("Distribute outbound batch {} failed: {}", batchId, ex.getMessage(), ex);
		}
		finally {
			AuditUserContext.clear();
		}
	}

	@SuppressWarnings("unchecked")
	private void processBatch(Long batchId) {
		RelayBatch batch = batchRepository.findById(batchId).orElse(null);
		if (batch == null || batch.getChannel() == null) {
			return;
		}
		RelayChannel channel = channelRepository.findById(batch.getChannel().getId()).orElse(null);
		if (channel == null || !channel.isEnabled()) {
			return;
		}
		String type = channel.getChannelType() != null
				? channel.getChannelType().toLowerCase(Locale.ROOT)
				: "";
		Map<String, Object> payload = readMap(batch.getItemsJson());
		switch (type) {
			case "seo" -> runSeoWeek(channel, batch, payload);
			case "relay" -> runRelayDiscoveryWeek(channel, batch, payload);
			case "affiliates" -> runAffiliatesWeek(channel, batch, payload);
			case "leads" -> runLeadsWeek(channel, batch, payload);
			case "pinterest" -> runPinterestPins(channel, batch, payload);
			case "paid" -> runPaidWeek(channel, batch, payload);
			default -> {
				markActionsPosted(payload, "No outbound worker implemented for this channel yet.");
				batch.setPostedAt(Instant.now());
				batch.setItemsJson(writeJson(payload));
				batchRepository.save(batch);
			}
		}
	}

	@SuppressWarnings("unchecked")
	private void runSeoWeek(RelayChannel channel, RelayBatch batch, Map<String, Object> payload) {
		seoTitleAbTestService.startIfNeeded(channel);
		Map<String, Object> settings = readMap(channelRepository.findById(channel.getId())
				.map(RelayChannel::getSettingsJson)
				.orElse(channel.getSettingsJson()));
		Object ab = settings.get("abTest");
		String abNote = settings.get("note") != null
				? String.valueOf(settings.get("note"))
				: "Title A/B running.";

		String clickUrl = marketplaceClickRedirectService.publicTrackUrl(channel.getId());
		if (clickUrl == null && settings.get("clickUrl") != null) {
			clickUrl = String.valueOf(settings.get("clickUrl"));
		}
		List<Map<String, Object>> actions = (List<Map<String, Object>>) payload.getOrDefault("actions", List.of());
		List<Map<String, Object>> updated = new ArrayList<>();
		for (Map<String, Object> action : actions) {
			Map<String, Object> next = new LinkedHashMap<>(action);
			if ("title_ab_test".equals(String.valueOf(action.get("type")))) {
				next.put("status", "running");
				next.put("scheduledAt", Instant.now().toString());
				next.put("abTest", ab);
				next.put("note", abNote);
				if (clickUrl != null) {
					next.put("clickUrl", clickUrl);
				}
			}
			updated.add(next);
		}
		payload.put("actions", updated);
		payload.put("posted", true);
		payload.put("note", abNote);
		if (clickUrl != null) {
			payload.put("clickUrl", clickUrl);
		}
		batch.setPostedAt(Instant.now());
		batch.setItemsJson(writeJson(payload));
		batchRepository.save(batch);
	}

	@SuppressWarnings("unchecked")
	private void runRelayDiscoveryWeek(RelayChannel channel, RelayBatch batch, Map<String, Object> payload) {
		RelayProduct product = channel.getProduct();
		Map<String, Object> featured = product != null
				? discoveryService.featureForWeek(product)
				: Map.of();
		Map<String, Object> settings = readMap(channel.getSettingsJson());
		settings.putAll(featured);
		settings.put("discovery", true);
		settings.put("note", "Listed on the RelayGuy storefront this week and in Thursday's email.");
		channel.setSettingsJson(writeJson(settings));
		channelRepository.save(channel);

		List<Map<String, Object>> actions = (List<Map<String, Object>>) payload.getOrDefault("actions", List.of());
		List<Map<String, Object>> updated = new ArrayList<>();
		for (Map<String, Object> action : actions) {
			Map<String, Object> next = new LinkedHashMap<>(action);
			if ("discovery_feature".equals(String.valueOf(action.get("type")))) {
				next.put("status", "posted");
				next.put("postedAt", Instant.now().toString());
				next.put("position", featured.get("position"));
				next.put("weekKey", featured.get("weekKey"));
				next.put("note", "Listed in the discovery digest at position "
						+ featured.getOrDefault("position", "?"));
			}
			updated.add(next);
		}
		payload.put("actions", updated);
		payload.put("posted", true);
		payload.put("discovery", featured);
		payload.put("note", "Listed in this week's discovery digest.");
		batch.setPostedAt(Instant.now());
		batch.setItemsJson(writeJson(payload));
		batchRepository.save(batch);
	}

	@SuppressWarnings("unchecked")
	private void runAffiliatesWeek(RelayChannel channel, RelayBatch batch, Map<String, Object> payload) {
		RelayProduct product = channel.getProduct();
		String checkout = null;
		if (product != null) {
			checkout = whopProductRepository.findByProductId(product.getId())
					.map(RelayWhopProduct::getCheckoutUrl)
					.filter(url -> url != null && !url.isBlank())
					.orElse(null);
		}
		List<Map<String, Object>> actions = (List<Map<String, Object>>) payload.getOrDefault("actions", List.of());
		List<Map<String, Object>> updated = new ArrayList<>();
		for (Map<String, Object> action : actions) {
			Map<String, Object> next = new LinkedHashMap<>(action);
			if ("affiliate_pitch".equals(String.valueOf(action.get("type")))) {
				next.put("status", checkout != null ? "ready" : "queued");
				next.put("updatedAt", Instant.now().toString());
				next.put("note", checkout != null
						? "Affiliate pitch ready with live checkout link."
						: "Affiliate pitch prepared; publish to Whop to attach live checkout.");
				if (checkout != null) {
					next.put("checkoutUrl", checkout);
				}
			}
			updated.add(next);
		}
		payload.put("actions", updated);
		payload.put("posted", true);
		payload.put("note", checkout != null
				? "Affiliate outreach batch ready."
				: "Affiliate batch ready; waiting for live checkout URL.");
		batch.setPostedAt(Instant.now());
		batch.setItemsJson(writeJson(payload));
		batchRepository.save(batch);
	}

	/**
	 * Emails go only to people who signed up on the sample page, never to the seller's whole beehiiv
	 * list.
	 */
	private void runLeadsWeek(RelayChannel channel, RelayBatch batch, Map<String, Object> payload) {
		// Cancels broadcasts an earlier version scheduled to the whole list.
		remoteStopService.stop(channel);
		Map<String, Object> settings = readMap(channel.getSettingsJson());
		leadSequence.startForAll(channel.getProduct().getId());
		settings.put("note", "Sample page is live: " + links.tracked(
				channel.getId(), channel.getProduct().getId(), "leads")
				+ " . Each new reader gets 5 emails, one a day.");
		channel.setSettingsJson(writeJson(settings));
		channelRepository.save(channel);
		payload.put("posted", true);
		payload.put("note", settings.get("note"));
		batch.setPostedAt(Instant.now());
		batch.setItemsJson(writeJson(payload));
		batchRepository.save(batch);
	}

	@SuppressWarnings("unchecked")
	private void runPinterestPins(RelayChannel channel, RelayBatch batch, Map<String, Object> payload) {
		RelayProduct product = channel.getProduct();
		if (product == null) {
			return;
		}
		Long userId = product.getUser() != null ? product.getUser().getId() : null;
		if (userId == null) {
			return;
		}
		Optional<RelayServiceConnection> connOpt = connectionRepository
				.findFirstByUserIdAndServiceIdIgnoreCaseAndStatusOrderByCreatedAtDesc(
						userId, "pinterest", RelayServiceStatus.CONNECTED);
		if (connOpt.isEmpty()) {
			payload.put("note", "Pinterest disconnected; pins left queued.");
			batch.setItemsJson(writeJson(payload));
			batchRepository.save(batch);
			return;
		}
		String access = pinterestTokenService.requireAccessToken(connOpt.get());
		Map<String, Object> settings = readMap(channel.getSettingsJson());
		List<Map<String, Object>> boards = (List<Map<String, Object>>) settings.getOrDefault("boards", List.of());
		String boardId = boards.isEmpty() ? null : String.valueOf(boards.get(0).get("id"));
		String imageUrl = resolvePublicCoverUrl(product.getId());
		String link = buildUtmLink(product.getId(), String.valueOf(payload.getOrDefault("utm", "utm_source=relay")));
		List<Map<String, Object>> actions = (List<Map<String, Object>>) payload.getOrDefault("actions", List.of());
		List<Map<String, Object>> updated = new ArrayList<>();
		int posted = 0;
		for (Map<String, Object> action : actions) {
			Map<String, Object> next = new LinkedHashMap<>(action);
			if (!"pin".equals(String.valueOf(action.get("type")))) {
				updated.add(next);
				continue;
			}
			if (imageUrl == null || boardId == null || boardId.isBlank()) {
				next.put("status", "queued");
				next.put("note", imageUrl == null
						? "Needs a publicly reachable cover image URL for Pinterest media_source"
						: "Missing board id");
				updated.add(next);
				continue;
			}
			// Rate-limit: post at most 2 pins immediately per approve; rest stay queued for scheduler.
			if (posted >= 2) {
				next.put("status", "queued");
				next.put("note", "Queued for daily schedule (2/day)");
				updated.add(next);
				continue;
			}
			try {
				String title = productLabel(product) + " — pin " + (posted + 1);
				var pin = pinterestApiClient.createPin(
						access, boardId, title, "From RelayGuy · " + title, link, imageUrl);
				next.put("status", "posted");
				next.put("pinId", pin.id());
				next.put("postedAt", Instant.now().toString());
				posted++;
			}
			catch (Exception ex) {
				next.put("status", "failed");
				next.put("note", ex.getMessage());
				log.warn("Pin create failed: {}", ex.getMessage());
			}
			updated.add(next);
		}
		payload.put("actions", updated);
		payload.put("posted", posted > 0);
		if (posted > 0) {
			batch.setPostedAt(Instant.now());
			Integer clicks = channel.getClicks();
			// clicks stay real-only — do not invent
			channel.setClicks(clicks != null ? clicks : 0);
			channelRepository.save(channel);
		}
		batch.setItemsJson(writeJson(payload));
		batchRepository.save(batch);

		settings.put("note", posted > 0
				? posted + " pins posted this week."
				: "No pins posted yet. Automatic pin posting is not live.");
		channel.setSettingsJson(writeJson(settings));
		channelRepository.save(channel);

		if (product != null) {
			writeMetric(product, "pinterest", 0, posted, 0, null);
		}
	}

	@SuppressWarnings("unchecked")
	private void enforcePaidHardStop(RelayChannel channel, Map<String, Object> payload) {
		Map<String, Object> settings = readMap(channel.getSettingsJson());
		String campaignId = stringVal(settings.get("campaignId"));
		String adAccountId = stringVal(settings.get("adAccountId"));
		boolean hardStopped = Boolean.TRUE.equals(settings.get("hardStopped"));
		long lifetimeCap = longVal(settings.get("lifetimeBudgetMicros"),
				pinterestProperties.getPaidLifetimeBudgetMicros());
		long spent = longVal(settings.get("spentMicros"), 0L);

		RelayProduct product = channel.getProduct();
		Long userId = product != null && product.getUser() != null ? product.getUser().getId() : null;
		if (userId != null && campaignId != null && adAccountId != null) {
			connectionRepository
					.findFirstByUserIdAndServiceIdIgnoreCaseAndStatusOrderByCreatedAtDesc(
							userId, "pinterest", RelayServiceStatus.CONNECTED)
					.ifPresent(conn -> {
						try {
							String access = pinterestTokenService.requireAccessToken(conn);
							Long remote = pinterestApiClient.getCampaignLifetimeSpendMicros(
									access, adAccountId, campaignId);
							if (remote != null) {
								settings.put("spentMicros", remote);
							}
							long effective = remote != null ? remote : spent;
							if (effective >= lifetimeCap || hardStopped) {
								pinterestApiClient.pauseCampaign(access, adAccountId, campaignId);
								settings.put("hardStopped", true);
								settings.put("hardStoppedAt", Instant.now().toString());
								settings.put("note", "Hard stop: lifetime spend ≥ $50. Campaign paused.");
							}
						}
						catch (Exception ex) {
							log.warn("Paid hard-stop check failed: {}", ex.getMessage());
						}
					});
		}
		else if (spent >= lifetimeCap) {
			settings.put("hardStopped", true);
			settings.put("note", "Hard stop recorded locally ($50).");
		}
		channel.setSettingsJson(writeJson(settings));
		channelRepository.save(channel);
		payload.put("hardStopped", settings.get("hardStopped"));
		payload.put("spentMicros", settings.get("spentMicros"));
	}

	@SuppressWarnings("unchecked")
	private void runPaidWeek(RelayChannel channel, RelayBatch batch, Map<String, Object> payload) {
		activatePaidCampaign(channel, payload);
		enforcePaidHardStop(channel, payload);

		List<Map<String, Object>> actions = (List<Map<String, Object>>) payload.getOrDefault("actions", List.of());
		List<Map<String, Object>> updated = new ArrayList<>();
		for (Map<String, Object> action : actions) {
			Map<String, Object> next = new LinkedHashMap<>(action);
			if ("paid_budget_check".equals(String.valueOf(action.get("type")))) {
				next.put("status", "posted");
				next.put("postedAt", Instant.now().toString());
				next.put("campaignStatus", payload.get("campaignStatus"));
				next.put("hardStopped", payload.get("hardStopped"));
				next.put("note", payload.getOrDefault("note", "Paid campaign activate + hard-stop check done."));
			}
			updated.add(next);
		}
		payload.put("actions", updated);
		payload.put("posted", true);
		batch.setPostedAt(Instant.now());
		batch.setItemsJson(writeJson(payload));
		batchRepository.save(batch);
	}

	/** A campaign with no ad group or ad shows nothing, so it stays paused until ads can be built. */
	private void activatePaidCampaign(RelayChannel channel, Map<String, Object> payload) {
		Map<String, Object> settings = readMap(channel.getSettingsJson());
		settings.put("note", "Ads are not running yet. Nothing has been spent.");
		channel.setSettingsJson(writeJson(settings));
		channelRepository.save(channel);
		payload.put("campaignStatus", "PAUSED");
		payload.put("note", settings.get("note"));
	}

	/**
	 * Cover images are served under authenticated API paths — not public for Pinterest.
	 * Only use an absolute http(s) URL if brand somehow has one; otherwise leave pins queued.
	 */
	private String resolvePublicCoverUrl(Long productId) {
		RelayBrand brand = brandRepository.findByProductId(productId).orElse(null);
		if (brand == null || brand.getCoverImageKeysJson() == null) {
			return null;
		}
		// Future: upload bytes via Pinterest media API. For now require public URL env override.
		String override = System.getenv("RELAY_PUBLIC_PIN_IMAGE_URL");
		if (override != null && (override.startsWith("http://") || override.startsWith("https://"))) {
			return override.trim();
		}
		return null;
	}

	private String buildUtmLink(Long productId, String utm) {
		String checkout = whopProductRepository.findByProductId(productId)
				.map(RelayWhopProduct::getCheckoutUrl)
				.filter(u -> u != null && !u.isBlank())
				.orElse(null);
		if (checkout == null) {
			return null;
		}
		String sep = checkout.contains("?") ? "&" : "?";
		return checkout + sep + utm;
	}

	private static String productLabel(RelayProduct product) {
		return product.getName() != null && !product.getName().isBlank() ? product.getName() : "Product";
	}

	private void markActionsPosted(Map<String, Object> payload, String note) {
		@SuppressWarnings("unchecked")
		List<Map<String, Object>> actions = (List<Map<String, Object>>) payload.getOrDefault("actions", List.of());
		List<Map<String, Object>> updated = new ArrayList<>();
		for (Map<String, Object> action : actions) {
			Map<String, Object> next = new LinkedHashMap<>(action);
			next.put("status", "posted");
			next.put("postedAt", Instant.now().toString());
			next.put("note", note);
			updated.add(next);
		}
		payload.put("actions", updated);
		payload.put("posted", true);
		payload.put("note", note);
	}

	private void writeMetric(
			RelayProduct product,
			String source,
			int visits,
			int clicks,
			int leads,
			Integer sales) {
		if (product == null) {
			return;
		}
		RelayMetric metric = new RelayMetric();
		metric.setProduct(product);
		metric.setSource(source);
		metric.setMetricDate(LocalDate.now());
		metric.setVisits(visits);
		metric.setClicks(clicks);
		metric.setLeads(leads);
		metric.setSales(sales);
		metricRepository.save(metric);
	}

	private Map<String, Object> readMap(String json) {
		if (json == null || json.isBlank()) {
			return new LinkedHashMap<>();
		}
		try {
			return objectMapper.readValue(json, new TypeReference<>() {
			});
		}
		catch (Exception ex) {
			return new LinkedHashMap<>();
		}
	}

	private String writeJson(Map<String, Object> map) {
		try {
			return objectMapper.writeValueAsString(map);
		}
		catch (Exception ex) {
			return "{}";
		}
	}

	private static String stringVal(Object value) {
		if (value == null) {
			return null;
		}
		String s = String.valueOf(value).trim();
		return s.isEmpty() || "null".equals(s) ? null : s;
	}

	private static long longVal(Object value, long fallback) {
		if (value instanceof Number n) {
			return n.longValue();
		}
		if (value != null) {
			try {
				return Long.parseLong(String.valueOf(value));
			}
			catch (NumberFormatException ignored) {
			}
		}
		return fallback;
	}
}
