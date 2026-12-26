package com.expnai.relay.features.whop.service;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.expnai.relay.common.security.CredentialEncryptionService;
import com.expnai.relay.domain.entity.RelayListing;
import com.expnai.relay.domain.entity.RelayOrder;
import com.expnai.relay.domain.entity.RelayServiceConnection;
import com.expnai.relay.domain.entity.RelayWhopProduct;
import com.expnai.relay.domain.enums.RelayListingStatus;
import com.expnai.relay.domain.enums.RelayServiceStatus;
import com.expnai.relay.domain.repository.RelayListingRepository;
import com.expnai.relay.domain.repository.RelayOrderRepository;
import com.expnai.relay.domain.repository.RelayServiceConnectionRepository;
import com.expnai.relay.domain.repository.RelayWhopProductRepository;
import com.expnai.relay.features.product.dto.response.RelayProductResponse;
import com.expnai.relay.features.product.dto.response.RelayProductResponse.MetricsDto;
import com.expnai.relay.features.product.dto.response.RelayProductResponse.OrderDto;
import com.expnai.relay.features.product.dto.response.RelayProductResponse.PublishStateDto;
import com.expnai.relay.features.whop.client.WhopApiClient;
import com.expnai.relay.features.whop.client.WhopApiClient.WhopProduct;

import lombok.RequiredArgsConstructor;

/** Adds Whop listing state, orders and sales metrics to a product response. */
@Component
@RequiredArgsConstructor
public class RelayWhopCommerceReader {

	public static final String PLATFORM = "whop";
	private static final Logger log = LoggerFactory.getLogger(RelayWhopCommerceReader.class);
	private static final Duration ROUTE_LOOKUP_BACKOFF = Duration.ofMinutes(30);

	private final Map<Long, Instant> failedRouteLookupUntil = new ConcurrentHashMap<>();
	private final Set<Long> routeLookupsInFlight = ConcurrentHashMap.newKeySet();

	private final RelayWhopProductRepository whopProductRepository;
	private final RelayListingRepository listingRepository;
	private final RelayOrderRepository orderRepository;

	@Autowired(required = false)
	private RelayServiceConnectionRepository connectionRepository;

	@Autowired(required = false)
	private CredentialEncryptionService credentialEncryptionService;

	@Autowired(required = false)
	private WhopApiClient whopApiClient;

	@Autowired(required = false)
	private TransactionTemplate transactionTemplate;

	@Autowired(required = false)
	@Qualifier("relayBackgroundLookupExecutor")
	private Executor backgroundExecutor;

	@Autowired(required = false)
	private RelayWhopNetBackfill netBackfill;

	@Autowired(required = false)
	private WhopSaleChannelService saleChannels;

	@Value("${relay.public-api-url:}")
	private String publicApiUrl = "";

	public RelayProductResponse enrich(RelayProductResponse response, Long productId) {
		RelayWhopProduct whop = whopProductRepository.findByProductId(productId).orElse(null);
		List<RelayOrder> orders = orderRepository.findByProductIdOrderByOrderedAtDesc(productId);
		if (netBackfill != null) {
			netBackfill.fill(orders);
		}
		if (saleChannels != null) {
			saleChannels.resolveLater(productId, orders);
		}
		boolean live = whop != null && whop.getCheckoutUrl() != null;
		if (!live && orders.isEmpty()) {
			return response;
		}

		String route = live ? resolveProductRoute(whop) : null;
		String storeUrl = buildStoreUrl(route);

		Map<String, String> liveUrls = new LinkedHashMap<>();
		Map<String, Object> listings = new LinkedHashMap<>();
		if (live) {
			liveUrls.put(PLATFORM, whop.getCheckoutUrl());
			RelayListing listing = listingRepository.findFirstByProductIdAndPlatformIgnoreCase(productId, PLATFORM)
					.orElse(null);
			Map<String, Object> entry = new LinkedHashMap<>();
			entry.put("url", whop.getCheckoutUrl());
			String deliveryUrl = buildDeliveryUrl(whop.getDeliveryToken());
			if (deliveryUrl != null) {
				entry.put("deliveryUrl", deliveryUrl);
			}
			if (storeUrl != null) {
				entry.put("storeUrl", storeUrl);
			}
			if (listing != null) {
				entry.put("title", listing.getTitle());
				entry.put("headline", listing.getHeadline());
				entry.put("description", listing.getDescription());
				entry.put("price", listing.getPrice());
				entry.put("affiliateRate", listing.getAffiliateRate());
				entry.put("affiliateVerified", listing.getAffiliateVerified());
				entry.put("status", listing.getStatus() != null
						? listing.getStatus().getCode().toLowerCase()
						: RelayListingStatus.LIVE.getCode().toLowerCase());
			}
			listings.put(PLATFORM, entry);
		}
		PublishStateDto publish = new PublishStateDto(
				live ? List.of(PLATFORM) : List.of(),
				listings,
				liveUrls,
				null,
				live ? "live" : response.publish().status(),
				null);

		List<Object> orderDtos = orders.stream()
				.<Object>map(o -> new OrderDto(
						o.getOrderedAt().toString(),
						o.getAmount().doubleValue(),
						sourceLabel(o.getSource()),
						o.getNetAmount() == null ? null : o.getNetAmount().doubleValue()))
				.toList();
		BigDecimal revenue = orders.stream().map(RelayOrder::getAmount).reduce(BigDecimal.ZERO, BigDecimal::add);
		MetricsDto metrics = new MetricsDto(orders.size(), revenue.doubleValue(), 0, 0, netRevenue(orders));
		return response.withCommerce(orderDtos, publish, metrics);
	}

	/** Null when any order has no recorded Whop payout, so a partial sum is not shown as the total. */
	static Double netRevenue(List<RelayOrder> orders) {
		if (orders == null || orders.isEmpty()) {
			return 0.0;
		}
		if (orders.stream().anyMatch(order -> order.getNetAmount() == null)) {
			return null;
		}
		return orders.stream()
				.map(RelayOrder::getNetAmount)
				.reduce(BigDecimal.ZERO, BigDecimal::add)
				.doubleValue();
	}

	private String buildDeliveryUrl(String deliveryToken) {
		if (deliveryToken == null || deliveryToken.isBlank() || publicApiUrl == null || publicApiUrl.isBlank()) {
			return null;
		}
		String base = publicApiUrl.trim();
		if (!base.startsWith("http")) {
			return null;
		}
		while (base.endsWith("/")) {
			base = base.substring(0, base.length() - 1);
		}
		return base.isEmpty() ? null : base + "/api/public/deliveries/" + deliveryToken.trim();
	}

	public static String buildStoreUrl(String route) {
		if (route == null || route.isBlank()) {
			return null;
		}
		String cleaned = route.trim();
		if (cleaned.startsWith("https://") || cleaned.startsWith("http://")) {
			return cleaned;
		}
		while (cleaned.startsWith("/")) {
			cleaned = cleaned.substring(1);
		}
		return cleaned.isEmpty() ? null : "https://whop.com/" + cleaned;
	}

	/**
	 * Returns the stored Whop route. A stored route without "/" (a legacy bare product slug) is
	 * incomplete: it is still returned so the old link stays until fixed, and a background lookup is
	 * scheduled to upgrade it. A stored route with "/" (or an absolute http(s) URL) needs no lookup.
	 * If the route is missing, schedules a background lookup to run after the caller's transaction
	 * completes, so no Whop HTTP call ever holds a DB connection; the link shows on the next load.
	 */
	private String resolveProductRoute(RelayWhopProduct whop) {
		String stored = whop.getProductRoute();
		if (stored != null && !stored.isBlank()) {
			if (isCompleteRoute(stored)) {
				return stored;
			}
			scheduleRouteBackfill(whop.getId());
			return stored;
		}
		scheduleRouteBackfill(whop.getId());
		return null;
	}

	/** A route is complete when it already carries the shop segment (or is an absolute URL). */
	static boolean isCompleteRoute(String route) {
		if (route == null || route.isBlank()) {
			return false;
		}
		String trimmed = route.trim();
		return trimmed.contains("/") || trimmed.startsWith("http://") || trimmed.startsWith("https://");
	}

	private void scheduleRouteBackfill(Long whopId) {
		if (whopId == null || whopApiClient == null || connectionRepository == null || credentialEncryptionService == null
				|| transactionTemplate == null || backgroundExecutor == null) {
			return;
		}
		Instant backoffUntil = failedRouteLookupUntil.get(whopId);
		if (backoffUntil != null && Instant.now().isBefore(backoffUntil)) {
			return;
		}
		if (!routeLookupsInFlight.add(whopId)) {
			return;
		}
		Runnable submit = () -> {
			try {
				backgroundExecutor.execute(() -> {
					try {
						backfillProductRoute(whopId);
					}
					finally {
						routeLookupsInFlight.remove(whopId);
					}
				});
			}
			catch (RejectedExecutionException ex) {
				routeLookupsInFlight.remove(whopId);
			}
		};
		if (TransactionSynchronizationManager.isSynchronizationActive()) {
			TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
				@Override
				public void afterCompletion(int status) {
					submit.run();
				}
			});
		}
		else {
			submit.run();
		}
	}

	private record RouteLookupInput(String externalProductId, String deliveryToken, String encryptedCredential) {
	}

	/** Runs outside any request transaction: short read tx, Whop HTTP with no tx, short write tx. */
	void backfillProductRoute(Long whopId) {
		RouteLookupInput input = transactionTemplate.execute(status -> whopProductRepository.findById(whopId)
				.map(row -> {
					if (isCompleteRoute(row.getProductRoute())) {
						return null;
					}
					if (row.getProduct() == null || row.getProduct().getUser() == null) {
						return null;
					}
					RelayServiceConnection conn = connectionRepository
							.findFirstByUserIdAndServiceIdIgnoreCaseAndStatusOrderByCreatedAtDesc(
									row.getProduct().getUser().getId(), PLATFORM, RelayServiceStatus.CONNECTED)
							.orElse(null);
					if (conn == null || conn.getEncryptedCredential() == null
							|| conn.getEncryptedCredential().isBlank()) {
						return null;
					}
					return new RouteLookupInput(
							row.getExternalProductId(), row.getDeliveryToken(), conn.getEncryptedCredential());
				})
				.orElse(null));
		if (input == null) {
			return;
		}
		try {
			String apiKey = credentialEncryptionService.decrypt(input.encryptedCredential());
			Optional<WhopProduct> found = Optional.empty();
			if (input.externalProductId() != null && !input.externalProductId().isBlank()) {
				try {
					found = whopApiClient.findProductById(apiKey, input.externalProductId());
				}
				catch (Exception ex) {
					// Stale or deleted product id: fall through to the redirect-URL lookup.
					log.info("Whop product {} lookup failed, trying redirect URL: {}",
							input.externalProductId(), ex.getMessage());
				}
			}
			boolean hasRoute = found.isPresent() && found.get().route() != null && !found.get().route().isBlank();
			if (!hasRoute && input.deliveryToken() != null && !input.deliveryToken().isBlank()
					&& publicApiUrl != null && !publicApiUrl.isBlank()) {
				String base = publicApiUrl.trim();
				while (base.endsWith("/")) {
					base = base.substring(0, base.length() - 1);
				}
				found = whopApiClient.findExistingProductByRedirectUrl(
						apiKey, base + "/api/public/deliveries/" + input.deliveryToken());
			}
			String route = found.map(WhopProduct::route).orElse(null);
			if (route != null) {
				route = route.trim();
				while (route.startsWith("/")) {
					route = route.substring(1);
				}
				while (route.endsWith("/")) {
					route = route.substring(0, route.length() - 1);
				}
			}
			if (route == null || route.isEmpty()) {
				markRouteLookupFailed(whopId);
				return;
			}
			String finalRoute = route;
			transactionTemplate.executeWithoutResult(status -> whopProductRepository.findById(whopId).ifPresent(row -> {
				String stored = row.getProductRoute();
				if (isCompleteRoute(stored)) {
					// Already upgraded (e.g. by a concurrent publish); never downgrade it.
					return;
				}
				if (isCompleteRoute(finalRoute)) {
					row.setProductRoute(finalRoute);
					whopProductRepository.save(row);
				}
				else if (stored == null || stored.isBlank()) {
					// Lookup still gave only a bare product slug: keep the stored value (save only
					// when nothing was stored) and back off so page loads do not call Whop repeatedly.
					row.setProductRoute(finalRoute);
					whopProductRepository.save(row);
				}
			}));
			if (isCompleteRoute(finalRoute)) {
				failedRouteLookupUntil.remove(whopId);
			}
			else {
				markRouteLookupFailed(whopId);
			}
		}
		catch (Exception ex) {
			markRouteLookupFailed(whopId);
			log.warn("Could not backfill Whop product_route for Whop row {}: {}", whopId, ex.getMessage());
		}
	}

	private void markRouteLookupFailed(Long whopId) {
		Instant now = Instant.now();
		failedRouteLookupUntil.values().removeIf(until -> now.isAfter(until));
		failedRouteLookupUntil.put(whopId, now.plus(ROUTE_LOOKUP_BACKOFF));
	}

	private static String sourceLabel(String source) {
		return source == null || source.isBlank() || PLATFORM.equalsIgnoreCase(source) ? "Whop checkout" : source;
	}
}
