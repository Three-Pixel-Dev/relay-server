package com.expnai.relay.features.whop.service;

import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import com.expnai.relay.common.security.CredentialEncryptionService;
import com.expnai.relay.domain.entity.RelayAffiliateCreator;
import com.expnai.relay.domain.entity.RelayChannel;
import com.expnai.relay.domain.entity.RelayOrder;
import com.expnai.relay.domain.entity.RelayServiceConnection;
import com.expnai.relay.domain.entity.RelayWhopProduct;
import com.expnai.relay.domain.enums.RelayServiceStatus;
import com.expnai.relay.domain.repository.RelayAffiliateCreatorRepository;
import com.expnai.relay.domain.repository.RelayChannelRepository;
import com.expnai.relay.domain.repository.RelayOrderRepository;
import com.expnai.relay.domain.repository.RelayServiceConnectionRepository;
import com.expnai.relay.domain.repository.RelayWhopProductRepository;
import com.expnai.relay.features.whop.client.WhopApiClient;
import com.fasterxml.jackson.databind.JsonNode;

/**
 * Finds the Distribute channel behind each Whop sale: the channel's own checkout link, then an affiliate,
 * and Marketplace search for everything else. A sale it cannot settle stays null and is asked again later.
 */
@Service
public class WhopSaleChannelService {

	public static final String MARKETPLACE = "seo";
	public static final String AFFILIATES = "affiliates";

	/** Whop hands this back on every payment made through a creator's link. */
	public static final String CREATOR_KEY = "relay_creator";

	private static final Logger log = LoggerFactory.getLogger(WhopSaleChannelService.class);
	private static final int MAX_LOOKUPS = 25;
	private static final Duration RETRY_AFTER = Duration.ofMinutes(30);

	private final RelayOrderRepository orders;
	private final RelayChannelRepository channels;
	private final RelayWhopProductRepository whopProducts;
	private final RelayServiceConnectionRepository connections;
	private final CredentialEncryptionService encryption;
	private final WhopApiClient whop;
	private final TransactionTemplate transactions;
	private final Executor executor;
	private final RelayAffiliateCreatorRepository creators;

	private final Map<Long, Instant> retryAt = new ConcurrentHashMap<>();

	public WhopSaleChannelService(
			RelayOrderRepository orders,
			RelayChannelRepository channels,
			RelayWhopProductRepository whopProducts,
			RelayServiceConnectionRepository connections,
			CredentialEncryptionService encryption,
			WhopApiClient whop,
			TransactionTemplate transactions,
			@Qualifier("relayBackgroundLookupExecutor") Executor executor,
			RelayAffiliateCreatorRepository creators) {
		this.orders = orders;
		this.channels = channels;
		this.whopProducts = whopProducts;
		this.connections = connections;
		this.encryption = encryption;
		this.whop = whop;
		this.transactions = transactions;
		this.executor = executor;
		this.creators = creators;
	}

	private record Lookup(String apiKey, String accountId, Map<Long, String> paymentIds) {
	}

	/** The channel whose link the buyer paid through, or null when it was none of them. */
	public String linkChannel(Long productId, JsonNode payment) {
		String named = text(payment.path("metadata"), WhopChannelCheckoutService.METADATA_KEY);
		if (named != null && WhopChannelCheckoutService.CHANNELS.contains(named)) {
			return named;
		}
		if (linkCreator(productId, payment) != null) {
			return AFFILIATES;
		}
		String checkoutId = text(payment, "checkout_configuration_id");
		if (checkoutId == null) {
			return null;
		}
		return channels.findByProductIdOrderByIdAsc(productId).stream()
				.filter(channel -> checkoutId.equals(channel.getWhopCheckoutId()))
				.map(RelayChannel::getChannelType)
				.findFirst()
				.orElse(null);
	}

	/** The product's affiliate creator whose link the buyer paid through, or null. */
	public Long linkCreator(Long productId, JsonNode payment) {
		String named = text(payment.path("metadata"), CREATOR_KEY);
		if (named != null && named.matches("\\d{1,18}")) {
			Long id = creators.findByIdAndProductId(Long.valueOf(named), productId)
					.map(RelayAffiliateCreator::getId)
					.orElse(null);
			if (id != null) {
				return id;
			}
		}
		String checkoutId = text(payment, "checkout_configuration_id");
		return checkoutId == null ? null : creators.findFirstByProductIdAndWhopCheckoutId(productId, checkoutId)
				.map(RelayAffiliateCreator::getId)
				.orElse(null);
	}

	/** Asks Whop about sales that have no channel yet, away from the request that noticed them. */
	public void resolveLater(Long productId, List<RelayOrder> sales) {
		Instant now = Instant.now();
		retryAt.values().removeIf(now::isAfter);
		List<Long> due = sales.stream()
				.filter(sale -> sale.getId() != null && sale.getSaleChannel() == null && isWhop(sale))
				.map(RelayOrder::getId)
				.filter(id -> !retryAt.containsKey(id))
				.limit(MAX_LOOKUPS)
				.toList();
		if (due.isEmpty()) {
			return;
		}
		due.forEach(id -> retryAt.put(id, now.plus(RETRY_AFTER)));
		try {
			executor.execute(() -> resolve(productId, due));
		}
		catch (RuntimeException ex) {
			due.forEach(retryAt::remove);
		}
	}

	private static boolean isWhop(RelayOrder sale) {
		return "whop".equalsIgnoreCase(sale.getSource()) && sale.getExternalId() != null
				&& !sale.getExternalId().isBlank();
	}

	void resolve(Long productId, List<Long> saleIds) {
		try {
			Lookup lookup = transactions.execute(status -> lookup(productId, saleIds));
			if (lookup == null) {
				return;
			}
			boolean affiliatesReadable = whop.canReadAffiliates(lookup.apiKey(), lookup.accountId());
			lookup.paymentIds().forEach((saleId, paymentId) ->
					settle(productId, lookup.apiKey(), affiliatesReadable, saleId, paymentId));
		}
		catch (RuntimeException ex) {
			log.warn("Could not find the channel of Whop sales productId={}: {}", productId, ex.getMessage());
		}
	}

	private void settle(Long productId, String apiKey, boolean affiliatesReadable, Long saleId, String paymentId) {
		try {
			JsonNode payment = whop.retrievePayment(apiKey, paymentId);
			String channel = linkChannel(productId, payment);
			if (channel == null && affiliatesReadable) {
				channel = affiliateOrMarketplace(apiKey, payment);
			}
			if (channel != null) {
				String found = channel;
				Long creatorId = linkCreator(productId, payment);
				transactions.executeWithoutResult(status -> {
					orders.saveSaleChannel(saleId, found);
					if (creatorId != null) {
						orders.saveAffiliateCreator(saleId, creatorId);
					}
				});
			}
		}
		catch (RuntimeException ex) {
			log.warn("Could not find the channel of Whop sale {}: {}", saleId, ex.getMessage());
		}
	}

	private Lookup lookup(Long productId, List<Long> saleIds) {
		RelayWhopProduct listing = whopProducts.findByProductId(productId).orElse(null);
		if (listing == null || listing.getExternalCompanyId() == null) {
			return null;
		}
		RelayServiceConnection connection = connections
				.findFirstByUserIdAndServiceIdIgnoreCaseAndStatusOrderByCreatedAtDesc(
						listing.getProduct().getUser().getId(), "whop", RelayServiceStatus.CONNECTED)
				.orElse(null);
		if (connection == null) {
			return null;
		}
		Map<Long, String> paymentIds = new LinkedHashMap<>();
		orders.findAllById(saleIds).forEach(sale -> paymentIds.put(sale.getId(), sale.getExternalId()));
		return new Lookup(encryption.decrypt(connection.getEncryptedCredential()),
				listing.getExternalCompanyId(), paymentIds);
	}

	/** Whop's own marketplace is credited like an affiliate, but that is a Marketplace search sale. */
	private String affiliateOrMarketplace(String apiKey, JsonNode payment) {
		String membershipId = text(payment, "membership_id");
		if (membershipId == null) {
			return null;
		}
		JsonNode affiliate = whop.retrieveMembership(apiKey, membershipId).path("affiliate");
		return affiliate.isObject() && !"marketplace".equals(text(affiliate, "commission_source"))
				? AFFILIATES
				: MARKETPLACE;
	}

	private static String text(JsonNode node, String field) {
		JsonNode value = node.path(field);
		return value.isValueNode() && !value.isNull() && !value.asText().isBlank() ? value.asText() : null;
	}
}
