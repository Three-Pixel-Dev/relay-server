package com.expnai.relay.features.whop.service;

import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import com.expnai.relay.common.security.CredentialEncryptionService;
import com.expnai.relay.domain.entity.RelayChannel;
import com.expnai.relay.domain.entity.RelayServiceConnection;
import com.expnai.relay.domain.entity.RelayWhopProduct;
import com.expnai.relay.domain.enums.RelayServiceStatus;
import com.expnai.relay.domain.repository.RelayChannelRepository;
import com.expnai.relay.domain.repository.RelayServiceConnectionRepository;
import com.expnai.relay.domain.repository.RelayWhopProductRepository;
import com.expnai.relay.features.whop.client.WhopApiClient;
import com.expnai.relay.features.whop.client.WhopApiClient.WhopCheckout;

import lombok.RequiredArgsConstructor;

/**
 * Gives a channel its own Whop checkout link for the same product and price. It is made the first time
 * a buyer needs it. When Whop refuses, the buyer still gets the ordinary checkout.
 */
@Service
@RequiredArgsConstructor
public class WhopChannelCheckoutService {

	/** Marketplace search keeps the ordinary checkout; affiliates share Whop's own links. */
	public static final Set<String> CHANNELS = Set.of("relay", "pinterest", "leads", "paid");

	/** Whop hands this back on every payment made through the link. */
	public static final String METADATA_KEY = "relay_channel";

	private static final Logger log = LoggerFactory.getLogger(WhopChannelCheckoutService.class);
	private static final Duration RETRY_AFTER = Duration.ofMinutes(30);

	private final RelayChannelRepository channels;
	private final RelayWhopProductRepository whopProducts;
	private final RelayServiceConnectionRepository connections;
	private final CredentialEncryptionService encryption;
	private final WhopApiClient whop;

	@Value("${relay.public-api-url:}")
	private String publicApiUrl = "";

	/** Channels being set up now or refused a short while ago, so clicks do not each call Whop. */
	private final Map<Long, Instant> waitUntil = new ConcurrentHashMap<>();

	/** Null when the product is not on sale. */
	public String checkoutUrl(RelayChannel channel) {
		RelayWhopProduct listing = whopProducts.findByProductId(channel.getProduct().getId()).orElse(null);
		if (listing == null || !StringUtils.hasText(listing.getCheckoutUrl())) {
			return null;
		}
		String ordinary = listing.getCheckoutUrl().trim();
		String type = channel.getChannelType().toLowerCase(Locale.ROOT);
		String planId = listing.getExternalPlanId();
		if (!channel.isEnabled() || !CHANNELS.contains(type) || !StringUtils.hasText(planId)) {
			return ordinary;
		}
		if (planId.equals(channel.getWhopCheckoutPlanId()) && StringUtils.hasText(channel.getWhopCheckoutUrl())) {
			return channel.getWhopCheckoutUrl();
		}
		return claim(channel.getId()) ? create(channel, type, listing, ordinary) : ordinary;
	}

	private boolean claim(Long channelId) {
		Instant now = Instant.now();
		Instant mine = now.plus(RETRY_AFTER);
		return waitUntil.merge(channelId, mine, (old, next) -> old.isAfter(now) ? old : next) == mine;
	}

	private String create(RelayChannel channel, String type, RelayWhopProduct listing, String ordinary) {
		Long channelId = channel.getId();
		try {
			RelayServiceConnection connection = connections
					.findFirstByUserIdAndServiceIdIgnoreCaseAndStatusOrderByCreatedAtDesc(
							channel.getProduct().getUser().getId(), "whop", RelayServiceStatus.CONNECTED)
					.orElse(null);
			if (connection == null) {
				return ordinary;
			}
			WhopCheckout checkout = whop.createCheckout(
					encryption.decrypt(connection.getEncryptedCredential()),
					listing.getExternalCompanyId(),
					listing.getExternalPlanId(),
					deliveryUrl(listing),
					Map.of(METADATA_KEY, type));
			channels.saveWhopCheckout(channelId, checkout.purchaseUrl(), checkout.id(), listing.getExternalPlanId());
			waitUntil.remove(channelId);
			log.info("Whop checkout link made channelId={} channel={}", channelId, type);
			return checkout.purchaseUrl();
		}
		catch (Exception ex) {
			log.warn("Could not make a Whop checkout link channelId={}: {}", channelId, ex.getMessage());
			return ordinary;
		}
	}

	/** Where a buyer collects the files, the same as after the ordinary checkout. */
	public String deliveryUrl(RelayWhopProduct listing) {
		if (!StringUtils.hasText(listing.getDeliveryToken()) || !publicApiUrl.trim().startsWith("http")) {
			return null;
		}
		return publicApiUrl.trim().replaceAll("/+$", "") + "/api/public/deliveries/" + listing.getDeliveryToken().trim();
	}
}
