package com.expnai.relay.features.distribute.affiliate;

import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.StringUtils;

import com.expnai.relay.common.exception.BusinessRuleException;
import com.expnai.relay.common.exception.ResourceNotFoundException;
import com.expnai.relay.common.security.CredentialEncryptionService;
import com.expnai.relay.domain.entity.RelayAffiliateCreator;
import com.expnai.relay.domain.entity.RelayChannel;
import com.expnai.relay.domain.entity.RelayServiceConnection;
import com.expnai.relay.domain.entity.RelayWhopProduct;
import com.expnai.relay.domain.enums.AffiliateLinkStatus;
import com.expnai.relay.domain.enums.RelayServiceStatus;
import com.expnai.relay.domain.enums.RelaySubscriptionStatus;
import com.expnai.relay.domain.repository.RelayAffiliateCreatorRepository;
import com.expnai.relay.domain.repository.RelayChannelRepository;
import com.expnai.relay.domain.repository.RelayOrderRepository;
import com.expnai.relay.domain.repository.RelayProductRepository;
import com.expnai.relay.domain.repository.RelayServiceConnectionRepository;
import com.expnai.relay.domain.repository.RelaySubscriptionRepository;
import com.expnai.relay.domain.repository.RelayWhopProductRepository;
import com.expnai.relay.features.distribute.growth.DistributeEventService;
import com.expnai.relay.features.distribute.growth.DistributeLinks;
import com.expnai.relay.features.whop.client.WhopApiClient;
import com.expnai.relay.features.whop.client.WhopApiClient.WhopAffiliate;
import com.expnai.relay.features.whop.client.WhopApiClient.WhopCheckout;
import com.expnai.relay.features.whop.service.WhopChannelCheckoutService;
import com.expnai.relay.features.whop.service.WhopSaleChannelService;

import lombok.RequiredArgsConstructor;

/** The affiliate creators of a product: the list, each creator's own link, and what happens when it is opened. */
@Service
@RequiredArgsConstructor
public class AffiliateCreatorService {

	private static final Logger log = LoggerFactory.getLogger(AffiliateCreatorService.class);
	private static final String CHANNEL = "affiliates";
	private static final int MAX_PAGE = 50;
	private static final Duration RETRY_AFTER = Duration.ofMinutes(30);

	private final RelayProductRepository products;
	private final RelayChannelRepository channels;
	private final RelayAffiliateCreatorRepository creators;
	private final RelayOrderRepository orders;
	private final RelayWhopProductRepository whopProducts;
	private final RelayServiceConnectionRepository connections;
	private final CredentialEncryptionService encryption;
	private final WhopApiClient whop;
	private final WhopChannelCheckoutService checkouts;
	private final AffiliateCreatorSearch search;
	private final DistributeEventService events;
	private final DistributeLinks links;
	private final TransactionTemplate transactions;
	private final RelaySubscriptionRepository subscriptions;

	/** Creators whose checkout could not be renewed a short while ago, so clicks do not each call Whop. */
	private final Map<Long, Instant> retryAt = new ConcurrentHashMap<>();

	private record Seller(String apiKey, String accountId, String planId, String ordinaryUrl, String deliveryUrl) {
	}

	@Transactional(readOnly = true)
	public AffiliateCreatorPage list(Long userId, Long productId, String query, Long before, int size) {
		requireOwned(userId, productId);
		int limit = Math.clamp(size, 1, MAX_PAGE);
		String like = like(query);
		List<RelayAffiliateCreator> rows = creators.search(productId, like,
				before != null ? before : Long.MAX_VALUE, PageRequest.of(0, limit + 1));
		boolean more = rows.size() > limit;
		List<RelayAffiliateCreator> page = more ? rows.subList(0, limit) : rows;
		Map<Long, Long> sales = page.isEmpty() ? Map.of()
				: orders.salesPerCreator(page.stream().map(RelayAffiliateCreator::getId).toList()).stream()
						.collect(Collectors.toMap(RelayOrderRepository.CreatorSales::getCreatorId,
								RelayOrderRepository.CreatorSales::getSales));
		boolean searching = channels.findByProductIdAndChannelTypeIgnoreCase(productId, CHANNEL)
				.map(search::isRunning)
				.orElse(false);
		return new AffiliateCreatorPage(
				page.stream().map(creator -> dto(creator, sales.getOrDefault(creator.getId(), 0L))).toList(),
				creators.countSearch(productId, like),
				more ? page.get(page.size() - 1).getId() : null,
				searching,
				search.isFull(productId));
	}

	/** Looks for more creators until the list is full. Creators already in the list stay and are not added again. */
	public void findMore(Long userId, Long productId) {
		Long channelId = transactions.execute(status -> {
			// Locked, so two quick clicks start one search.
			if (products.findByIdAndUserIdForUpdate(productId, userId).isEmpty()) {
				throw new ResourceNotFoundException("Product not found");
			}
			if (subscriptions.findFirstByUserIdAndStatusInOrderByCreatedAtDesc(userId,
					List.of(RelaySubscriptionStatus.ACTIVE, RelaySubscriptionStatus.TRIALING)).isEmpty()) {
				throw new BusinessRuleException("Choose a plan to run distribute channels.");
			}
			RelayChannel channel = channels.findByProductIdAndChannelTypeIgnoreCase(productId, CHANNEL)
					.filter(RelayChannel::isEnabled)
					.orElseThrow(() -> new BusinessRuleException("Turn Affiliates on first."));
			if (search.isRunning(channel)) {
				throw new BusinessRuleException("RelayGuy is already looking for creators.");
			}
			if (search.isFull(productId)) {
				throw new BusinessRuleException("The list already has " + AffiliateCreatorSearch.CREATORS + " creators.");
			}
			if (!search.start(channel)) {
				throw new BusinessRuleException(
						"Whop did not turn affiliates on. Publish to Whop, then turn Affiliates off and on.");
			}
			channels.save(channel);
			return channel.getId();
		});
		search.fillAsync(channelId);
	}

	/**
	 * Asks Whop for the creator's account and makes their link. Whop has no lookup that only reads: asking
	 * makes the person an affiliate, so this runs only when the seller wants that creator's link.
	 */
	public AffiliateCreatorDto createLink(Long userId, Long productId, Long creatorId) {
		RelayAffiliateCreator creator = transactions.execute(status -> {
			requireOwned(userId, productId);
			if (channels.findByProductIdAndChannelTypeIgnoreCase(productId, CHANNEL)
					.filter(RelayChannel::isEnabled).isEmpty()) {
				throw new BusinessRuleException("Turn Affiliates on first.");
			}
			return creators.findByIdAndProductId(creatorId, productId)
					.orElseThrow(() -> new ResourceNotFoundException("Creator not found"));
		});
		if (links.affiliate(creator.getLinkToken()) == null) {
			throw new BusinessRuleException("RelayGuy has no public address yet, so links cannot be made.");
		}
		Seller seller = transactions.execute(status -> seller(productId));
		if (seller == null) {
			throw new BusinessRuleException("Publish this product to Whop and keep Whop connected, then try again.");
		}
		if (creator.getLinkStatus() == AffiliateLinkStatus.READY
				&& seller.planId().equals(creator.getWhopCheckoutPlanId())) {
			return withSales(creatorId, productId);
		}
		WhopAffiliate affiliate = affiliate(seller, creator.getEmail());
		if (affiliate == null) {
			transactions.executeWithoutResult(status ->
					creators.saveLinkStatus(creatorId, AffiliateLinkStatus.NO_ACCOUNT));
			return withSales(creatorId, productId);
		}
		if (affiliate.username() == null) {
			throw new BusinessRuleException("This creator's Whop account has no username yet, so Whop cannot pay them.");
		}
		saveCheckout(seller, creatorId, affiliate.username());
		log.info("Affiliate link made creatorId={}", creatorId);
		return withSales(creatorId, productId);
	}

	/** Counts the click and opens the creator's checkout. When Affiliates is off it is an ordinary checkout. */
	public ResponseEntity<Void> open(String token) {
		RelayAffiliateCreator creator = creators.findByLinkToken(token).orElse(null);
		if (creator == null || creator.getLinkStatus() != AffiliateLinkStatus.READY) {
			return ResponseEntity.notFound().build();
		}
		RelayWhopProduct listing = whopProducts.findByProductId(creator.getProductId()).orElse(null);
		String ordinary = listing != null ? listing.getCheckoutUrl() : null;
		RelayChannel channel = channels.findByProductIdAndChannelTypeIgnoreCase(creator.getProductId(), CHANNEL)
				.filter(RelayChannel::isEnabled)
				.orElse(null);
		if (channel == null) {
			return redirect(ordinary);
		}
		String target = StringUtils.hasText(ordinary) ? checkout(creator, listing, ordinary) : null;
		if (target != null) {
			transactions.executeWithoutResult(status -> {
				creators.incrementClicks(creator.getId());
				channels.incrementClicks(channel.getId());
				events.record(creator.getProductId(), CHANNEL, "click");
			});
		}
		return redirect(target);
	}

	/** The creator's own checkout, made again when the product has a new price plan. */
	private String checkout(RelayAffiliateCreator creator, RelayWhopProduct listing, String ordinary) {
		if (listing.getExternalPlanId() != null && listing.getExternalPlanId().equals(creator.getWhopCheckoutPlanId())) {
			return creator.getWhopCheckoutUrl();
		}
		Instant now = Instant.now();
		Instant wait = retryAt.get(creator.getId());
		if (wait == null || now.isAfter(wait)) {
			retryAt.put(creator.getId(), now.plus(RETRY_AFTER));
			try {
				Seller seller = transactions.execute(status -> seller(creator.getProductId()));
				if (seller != null) {
					String url = saveCheckout(seller, creator.getId(), creator.getWhopUsername());
					retryAt.remove(creator.getId());
					return url;
				}
			}
			catch (RuntimeException ex) {
				log.warn("Could not renew an affiliate checkout creatorId={}: {}", creator.getId(), ex.getMessage());
			}
		}
		// Whop's own link format, so the creator still earns the commission.
		return ordinary.trim() + (ordinary.contains("?") ? "&" : "?") + "a=" + creator.getWhopUsername();
	}

	private String saveCheckout(Seller seller, Long creatorId, String username) {
		WhopCheckout checkout = whop.createCheckout(seller.apiKey(), seller.accountId(), seller.planId(),
				seller.deliveryUrl(),
				Map.of(WhopChannelCheckoutService.METADATA_KEY, CHANNEL,
						WhopSaleChannelService.CREATOR_KEY, String.valueOf(creatorId)),
				username);
		transactions.executeWithoutResult(status -> creators.saveLink(creatorId, username,
				checkout.purchaseUrl(), checkout.id(), seller.planId()));
		return checkout.purchaseUrl();
	}

	/** Null when Whop has no account for this email. */
	private WhopAffiliate affiliate(Seller seller, String email) {
		try {
			return whop.createAffiliate(seller.apiKey(), seller.accountId(), email).orElse(null);
		}
		catch (BusinessRuleException ex) {
			throw new BusinessRuleException(
					"Your Whop API key may not add affiliates. Give it the affiliate:create permission in Whop, then try again.");
		}
	}

	/** Null when the product is not on Whop or Whop is not connected. */
	private Seller seller(Long productId) {
		RelayWhopProduct listing = whopProducts.findByProductId(productId).orElse(null);
		if (listing == null || !StringUtils.hasText(listing.getExternalPlanId())
				|| !StringUtils.hasText(listing.getExternalCompanyId())
				|| !StringUtils.hasText(listing.getCheckoutUrl())) {
			return null;
		}
		RelayServiceConnection connection = connections
				.findFirstByUserIdAndServiceIdIgnoreCaseAndStatusOrderByCreatedAtDesc(
						listing.getProduct().getUser().getId(), "whop", RelayServiceStatus.CONNECTED)
				.orElse(null);
		return connection == null ? null : new Seller(
				encryption.decrypt(connection.getEncryptedCredential()), listing.getExternalCompanyId(),
				listing.getExternalPlanId(), listing.getCheckoutUrl(), checkouts.deliveryUrl(listing));
	}

	private AffiliateCreatorDto withSales(Long creatorId, Long productId) {
		RelayAffiliateCreator creator = creators.findByIdAndProductId(creatorId, productId)
				.orElseThrow(() -> new ResourceNotFoundException("Creator not found"));
		long sales = orders.salesPerCreator(List.of(creatorId)).stream()
				.mapToLong(RelayOrderRepository.CreatorSales::getSales)
				.sum();
		return dto(creator, sales);
	}

	private AffiliateCreatorDto dto(RelayAffiliateCreator creator, long sales) {
		boolean ready = creator.getLinkStatus() == AffiliateLinkStatus.READY;
		return new AffiliateCreatorDto(creator.getId(), creator.getName(), creator.getHandle(), creator.getUrl(),
				creator.getEmail(), creator.getLinkStatus().name().toLowerCase(Locale.ROOT),
				ready ? links.affiliate(creator.getLinkToken()) : null, creator.getClicks(), sales);
	}

	private void requireOwned(Long userId, Long productId) {
		if (products.findByIdAndUserId(productId, userId).isEmpty()) {
			throw new ResourceNotFoundException("Product not found");
		}
	}

	private static String like(String query) {
		String text = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
		return "%" + text.replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%";
	}

	private static ResponseEntity<Void> redirect(String url) {
		if (!StringUtils.hasText(url) || !url.trim().startsWith("http")) {
			return ResponseEntity.notFound().build();
		}
		return ResponseEntity.status(HttpStatus.FOUND)
				.location(URI.create(url.trim()))
				.header(HttpHeaders.CACHE_CONTROL, "no-store")
				.build();
	}
}
