package com.expnai.relay.features.distribute.seo;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import com.expnai.relay.common.security.CredentialEncryptionService;
import com.expnai.relay.domain.entity.RelayChannel;
import com.expnai.relay.domain.entity.RelayProduct;
import com.expnai.relay.domain.entity.RelayServiceConnection;
import com.expnai.relay.domain.entity.RelayWhopProduct;
import com.expnai.relay.domain.enums.RelayServiceStatus;
import com.expnai.relay.domain.repository.RelayChannelRepository;
import com.expnai.relay.domain.repository.RelayListingRepository;
import com.expnai.relay.domain.repository.RelayServiceConnectionRepository;
import com.expnai.relay.domain.repository.RelayWhopProductRepository;
import com.expnai.relay.features.distribute.click.MarketplaceClickRedirectService;
import com.expnai.relay.features.distribute.config.DistributeSeoProperties;
import com.expnai.relay.features.whop.client.WhopApiClient;
import com.expnai.relay.features.whop.service.WhopListingContentBuilder;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

import lombok.RequiredArgsConstructor;

/**
 * Runs the Marketplace search title A/B: A for the first half of the window, B for the
 * second half, then keeps the higher-click title (tie → A).
 */
@Service
@RequiredArgsConstructor
public class SeoTitleAbTestService {

	private static final Logger log = LoggerFactory.getLogger(SeoTitleAbTestService.class);

	private final DistributeSeoProperties properties;
	private final RelayChannelRepository channelRepository;
	private final RelayListingRepository listingRepository;
	private final RelayWhopProductRepository whopProductRepository;
	private final RelayServiceConnectionRepository connectionRepository;
	private final CredentialEncryptionService credentialEncryptionService;
	private final WhopApiClient whopApiClient;
	private final MarketplaceClickRedirectService marketplaceClickRedirectService;
	private final ObjectMapper objectMapper;

	@Value("${relay.public-api-url:}")
	private String publicApiUrl;

	@Transactional
	public void startIfNeeded(RelayChannel channel) {
		if (channel == null || !channel.isEnabled()) {
			return;
		}
		String type = channel.getChannelType() != null
				? channel.getChannelType().toLowerCase(Locale.ROOT)
				: "";
		if (!"seo".equals(type)) {
			return;
		}
		Map<String, Object> settings = readMap(channel.getSettingsJson());
		Map<String, Object> ab = asMap(settings.get("abTest"));
		String status = stringVal(ab.get("status"));
		if ("running".equals(status) || "complete".equals(status)) {
			return;
		}
		if (settings.get("titleVariants") == null) {
			return;
		}

		Duration window = properties.getTitleTestWindow();
		Instant now = Instant.now();
		Instant endsAt = now.plus(window);
		Instant switchAt = now.plus(window.dividedBy(2));
		int clicks = channel.getClicks() != null ? channel.getClicks() : 0;

		if (channel.getProduct() != null) {
			listingRepository.findFirstByProductIdAndPlatformIgnoreCase(channel.getProduct().getId(), "whop")
					.map(listing -> listing.getTitle())
					.ifPresent(original -> settings.put("originalTitle", original));
		}
		ab.put("status", "running");
		ab.put("startedAt", now.toString());
		ab.put("endsAt", endsAt.toString());
		ab.put("switchAt", switchAt.toString());
		ab.put("phase", "A");
		ab.put("clicksAtStart", clicks);
		ab.put("clicksAtSwitch", null);
		ab.put("clicksA", null);
		ab.put("clicksB", null);
		ab.put("winner", null);
		ab.put("window", window.toString());
		settings.put("abTest", ab);
		settings.put("window", window.toString());
		settings.put("windowDays", Math.max(1, (int) Math.ceil(window.toHours() / 24.0)));
		settings.put("status", "testing");
		attachClickUrl(channel, settings);

		String titleA = variantTitle(settings, "A");
		activateVariant(settings, "A");
		applyListingTitle(channel.getProduct(), titleA);
		settings.put("note", "Title A live. Testing for " + humanWindow(window)
				+ " — switches to B at mid-window, then keeps the winner. Track clicks via clickUrl.");
		channel.setSettingsJson(writeJson(settings));
		channelRepository.save(channel);
		log.info("SEO title A/B started channelId={} window={} endsAt={}",
				channel.getId(), window, endsAt);
	}

	/** Turning the channel off mid-test puts the title from before the test back. */
	@Transactional
	public void restoreIfRunning(RelayChannel channel) {
		Map<String, Object> settings = readMap(channel.getSettingsJson());
		Map<String, Object> ab = asMap(settings.get("abTest"));
		String original = stringVal(settings.get("originalTitle"));
		if (!"running".equals(stringVal(ab.get("status"))) || original == null) {
			return;
		}
		applyListingTitle(channel.getProduct(), original);
		ab.put("status", "stopped");
		settings.put("abTest", ab);
		channel.setSettingsJson(writeJson(settings));
	}

	@Transactional
	public int processDue(Set<Long> changedProductIds) {
		List<RelayChannel> channels = channelRepository.findByChannelTypeIgnoreCaseAndEnabledTrue("seo");
		int progressed = 0;
		Instant now = Instant.now();
		for (RelayChannel channel : channels) {
			try {
				if (tickOne(channel, now)) {
					progressed++;
					if (channel.getProduct() != null) {
						changedProductIds.add(channel.getProduct().getId());
					}
				}
			}
			catch (Exception ex) {
				log.warn("SEO title A/B tick failed channelId={}: {}",
						channel.getId(), ex.getMessage());
			}
		}
		return progressed;
	}

	@SuppressWarnings("unchecked")
	private boolean tickOne(RelayChannel channel, Instant now) {
		Map<String, Object> settings = readMap(channel.getSettingsJson());
		Map<String, Object> ab = asMap(settings.get("abTest"));
		if (!"running".equals(stringVal(ab.get("status")))) {
			return false;
		}

		Instant switchAt = parseInstant(ab.get("switchAt"));
		Instant endsAt = parseInstant(ab.get("endsAt"));
		String phase = stringVal(ab.get("phase"));
		boolean changed = false;

		if ("A".equals(phase) && switchAt != null && !now.isBefore(switchAt)) {
			int clicks = channel.getClicks() != null ? channel.getClicks() : 0;
			ab.put("clicksAtSwitch", clicks);
			ab.put("phase", "B");
			activateVariant(settings, "B");
			String titleB = variantTitle(settings, "B");
			applyListingTitle(channel.getProduct(), titleB);
			settings.put("note", "Title B live (second half). Test ends "
					+ (endsAt != null ? endsAt.toString() : "soon") + ".");
			changed = true;
		}

		if (!"done".equals(phase) && endsAt != null && !now.isBefore(endsAt)) {
			finish(channel, settings, ab);
			changed = true;
		}

		if (changed) {
			settings.put("abTest", ab);
			channel.setSettingsJson(writeJson(settings));
			channelRepository.save(channel);
		}
		return changed;
	}

	private void finish(RelayChannel channel, Map<String, Object> settings, Map<String, Object> ab) {
		int clicksNow = channel.getClicks() != null ? channel.getClicks() : 0;
		int clicksStart = intVal(ab.get("clicksAtStart"), 0);
		Integer clicksSwitchObj = ab.get("clicksAtSwitch") instanceof Number n
				? n.intValue()
				: null;
		int clicksSwitch = clicksSwitchObj != null ? clicksSwitchObj : clicksNow;
		int clicksA = Math.max(0, clicksSwitch - clicksStart);
		int clicksB = Math.max(0, clicksNow - clicksSwitch);
		String winner = clicksB > clicksA ? "B" : "A";
		String winnerTitle = variantTitle(settings, winner);

		ab.put("clicksA", clicksA);
		ab.put("clicksB", clicksB);
		ab.put("winner", winner);
		ab.put("phase", "done");
		ab.put("status", "complete");
		ab.put("completedAt", Instant.now().toString());
		ab.put("appliedTitle", winnerTitle);

		activateVariant(settings, winner);
		applyListingTitle(channel.getProduct(), winnerTitle);
		settings.put("status", "complete");
		if (clicksA == 0 && clicksB == 0) {
			settings.put("note", "Title " + winner
					+ " kept (no click signal yet during the window). Applied to your listing.");
		}
		else {
			settings.put("note", "Title " + winner + " won. Applied to your listing.");
		}
		log.info("SEO title A/B complete channelId={} winner={} A={} B={}",
				channel.getId(), winner, clicksA, clicksB);
	}

	private void applyListingTitle(RelayProduct product, String title) {
		if (product == null || !StringUtils.hasText(title)) {
			return;
		}
		String trimmed = title.trim();
		if (trimmed.length() > 80) {
			trimmed = trimmed.substring(0, 80);
		}
		final String nextTitle = trimmed;

		listingRepository.findFirstByProductIdAndPlatformIgnoreCase(product.getId(), "whop")
				.ifPresent(listing -> {
					listing.setTitle(nextTitle);
					listingRepository.save(listing);
				});

		pushWhopTitle(product, nextTitle);
	}

	private void pushWhopTitle(RelayProduct product, String title) {
		RelayWhopProduct whop = whopProductRepository.findByProductId(product.getId()).orElse(null);
		if (whop == null || !StringUtils.hasText(whop.getExternalProductId())) {
			return;
		}
		Long userId = product.getUser() != null ? product.getUser().getId() : null;
		if (userId == null) {
			return;
		}
		RelayServiceConnection conn = connectionRepository
				.findFirstByUserIdAndServiceIdIgnoreCaseAndStatusOrderByCreatedAtDesc(
						userId, "whop", RelayServiceStatus.CONNECTED)
				.orElse(null);
		if (conn == null || !StringUtils.hasText(conn.getEncryptedCredential())) {
			return;
		}
		try {
			String apiKey = credentialEncryptionService.decrypt(conn.getEncryptedCredential());
			Map<String, Object> fields = new LinkedHashMap<>();
			fields.put("title", title);
			String description = trackingDescription(product, whop, apiKey, whop.getExternalProductId(), true);
			if (description != null) {
				fields.put("description", description);
			}
			whopApiClient.updateProduct(apiKey, whop.getExternalProductId(), fields);
		}
		catch (Exception ex) {
			log.warn("Whop title update failed productId={}: {}", product.getId(), ex.getMessage());
		}
	}

	/**
	 * Puts the visit image on the Whop listing while Marketplace search is on, and takes it off when the channel is turned off.
	 */
	public void syncStorefrontPixel(RelayProduct product, boolean includePixel) {
		if (product == null || product.getId() == null) {
			return;
		}
		RelayWhopProduct whop = whopProductRepository.findByProductId(product.getId()).orElse(null);
		if (whop == null || !StringUtils.hasText(whop.getExternalProductId())) {
			return;
		}
		Long userId = product.getUser() != null ? product.getUser().getId() : null;
		if (userId == null) {
			return;
		}
		RelayServiceConnection conn = connectionRepository
				.findFirstByUserIdAndServiceIdIgnoreCaseAndStatusOrderByCreatedAtDesc(
						userId, "whop", RelayServiceStatus.CONNECTED)
				.orElse(null);
		if (conn == null || !StringUtils.hasText(conn.getEncryptedCredential())) {
			return;
		}
		try {
			String apiKey = credentialEncryptionService.decrypt(conn.getEncryptedCredential());
			String description = trackingDescription(product, whop, apiKey, whop.getExternalProductId(), includePixel);
			if (description == null) {
				return;
			}
			whopApiClient.updateProduct(apiKey, whop.getExternalProductId(), Map.of("description", description));
		}
		catch (Exception ex) {
			log.warn("Whop visit image update failed productId={}: {}", product.getId(), ex.getMessage());
		}
	}

	private String trackingDescription(
			RelayProduct product,
			RelayWhopProduct whop,
			String apiKey,
			String externalProductId,
			boolean includePixel) {
		String current;
		try {
			current = whopApiClient.getProductDescription(apiKey, externalProductId);
		}
		catch (Exception ex) {
			log.warn("Whop description read failed productId={}: {}", product.getId(), ex.getMessage());
			return null;
		}
		String pixel = null;
		if (includePixel) {
			RelayChannel channel = channelRepository
					.findByProductIdAndChannelTypeIgnoreCase(product.getId(), "seo")
					.orElse(null);
			if (channel != null && channel.isEnabled()) {
				pixel = marketplaceClickRedirectService.pixelUrl(channel.getId());
			}
		}
		String withoutPixel = MarketplaceClickRedirectService.stripTrackingPixel(current);
		String deliveryUrl = resolveDeliveryUrl(whop);
		String withFooter = deliveryUrl != null
				? WhopListingContentBuilder.withAccessFooter(withoutPixel, deliveryUrl)
				: withoutPixel;
		String next = includePixel
				? MarketplaceClickRedirectService.withTrackingPixel(withFooter, pixel)
				: withFooter;
		if (next.equals(current == null ? "" : current.trim())) {
			return null;
		}
		return next;
	}

	private String resolveDeliveryUrl(RelayWhopProduct whop) {
		if (whop == null || !StringUtils.hasText(whop.getDeliveryToken()) || !StringUtils.hasText(publicApiUrl)) {
			return null;
		}
		String base = publicApiUrl.trim();
		if (!base.startsWith("http")) {
			return null;
		}
		while (base.endsWith("/")) {
			base = base.substring(0, base.length() - 1);
		}
		return base.isEmpty() ? null : base + "/api/public/deliveries/" + whop.getDeliveryToken().trim();
	}

	@SuppressWarnings("unchecked")
	private void activateVariant(Map<String, Object> settings, String id) {
		Object raw = settings.get("titleVariants");
		if (!(raw instanceof List<?> list)) {
			return;
		}
		List<Map<String, Object>> next = new ArrayList<>();
		for (Object item : list) {
			if (!(item instanceof Map<?, ?> map)) {
				continue;
			}
			Map<String, Object> row = new LinkedHashMap<>();
			map.forEach((k, v) -> row.put(String.valueOf(k), v));
			row.put("active", id.equalsIgnoreCase(String.valueOf(row.get("id"))));
			next.add(row);
		}
		settings.put("titleVariants", next);
	}

	@SuppressWarnings("unchecked")
	private String variantTitle(Map<String, Object> settings, String id) {
		Object raw = settings.get("titleVariants");
		if (!(raw instanceof List<?> list)) {
			return "";
		}
		for (Object item : list) {
			if (!(item instanceof Map<?, ?> map)) {
				continue;
			}
			if (id.equalsIgnoreCase(String.valueOf(map.get("id")))) {
				Object title = map.get("title");
				return title != null ? String.valueOf(title) : "";
			}
		}
		return "";
	}

	public static String statusNote(Map<String, Object> settings) {
		if (settings == null) {
			return null;
		}
		Object note = settings.get("note");
		return note != null ? String.valueOf(note) : null;
	}

	private void attachClickUrl(RelayChannel channel, Map<String, Object> settings) {
		if (channel.getId() == null) {
			return;
		}
		String clickUrl = marketplaceClickRedirectService.publicTrackUrl(channel.getId());
		if (clickUrl != null) {
			settings.put("clickUrl", clickUrl);
		}
		settings.put("clickPath", MarketplaceClickRedirectService.relativeTrackPath(channel.getId()));
	}

	private static String humanWindow(Duration window) {
		if (window.toDays() >= 1 && window.toHours() % 24 == 0) {
			long days = window.toDays();
			return days + (days == 1 ? " day" : " days");
		}
		if (window.toHours() >= 1 && window.toMinutes() % 60 == 0) {
			long hours = window.toHours();
			return hours + (hours == 1 ? " hour" : " hours");
		}
		long minutes = Math.max(1, window.toMinutes());
		return minutes + (minutes == 1 ? " minute" : " minutes");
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

	@SuppressWarnings("unchecked")
	private static Map<String, Object> asMap(Object value) {
		if (value instanceof Map<?, ?> map) {
			Map<String, Object> out = new LinkedHashMap<>();
			map.forEach((k, v) -> out.put(String.valueOf(k), v));
			return out;
		}
		return new LinkedHashMap<>();
	}

	private String writeJson(Map<String, Object> map) {
		try {
			return objectMapper.writeValueAsString(map);
		}
		catch (Exception ex) {
			return "{}";
		}
	}

	private static Instant parseInstant(Object value) {
		if (value == null) {
			return null;
		}
		try {
			return Instant.parse(String.valueOf(value));
		}
		catch (Exception ex) {
			return null;
		}
	}

	private static String stringVal(Object value) {
		return value != null ? String.valueOf(value) : null;
	}

	private static int intVal(Object value, int fallback) {
		if (value instanceof Number n) {
			return n.intValue();
		}
		if (value != null) {
			try {
				return Integer.parseInt(String.valueOf(value));
			}
			catch (NumberFormatException ignored) {
			}
		}
		return fallback;
	}
}
