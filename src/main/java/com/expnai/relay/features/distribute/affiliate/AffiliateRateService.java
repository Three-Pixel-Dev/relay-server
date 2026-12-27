package com.expnai.relay.features.distribute.affiliate;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.StringUtils;

import com.expnai.relay.common.exception.BusinessRuleException;
import com.expnai.relay.common.exception.ResourceNotFoundException;
import com.expnai.relay.common.security.CredentialEncryptionService;
import com.expnai.relay.domain.entity.RelayChannel;
import com.expnai.relay.domain.entity.RelayListing;
import com.expnai.relay.domain.entity.RelayProduct;
import com.expnai.relay.domain.entity.RelayWhopProduct;
import com.expnai.relay.domain.enums.RelayListingStatus;
import com.expnai.relay.domain.enums.RelayServiceStatus;
import com.expnai.relay.domain.repository.RelayChannelRepository;
import com.expnai.relay.domain.repository.RelayListingRepository;
import com.expnai.relay.domain.repository.RelayProductRepository;
import com.expnai.relay.domain.repository.RelayServiceConnectionRepository;
import com.expnai.relay.domain.repository.RelayWhopProductRepository;
import com.expnai.relay.features.whop.client.WhopApiClient;
import com.expnai.relay.features.whop.service.WhopAffiliateRate;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

import lombok.RequiredArgsConstructor;

/** Changes a product's affiliate commission everywhere it is kept: Whop, the listing and the Affiliates card. */
@Service
@RequiredArgsConstructor
public class AffiliateRateService {

	private static final Logger log = LoggerFactory.getLogger(AffiliateRateService.class);
	private static final String WHOP = "whop";

	private final RelayProductRepository products;
	private final RelayWhopProductRepository whopProducts;
	private final RelayListingRepository listings;
	private final RelayChannelRepository channels;
	private final RelayServiceConnectionRepository connections;
	private final CredentialEncryptionService encryption;
	private final WhopApiClient whop;
	private final TransactionTemplate transactions;
	private final ObjectMapper objectMapper;

	/** @param productId null while the product is not on Whop */
	private record Target(String apiKey, String productId) {
	}

	/** Whop first: when it refuses, nothing is saved, so RelayGuy never shows a commission Whop does not pay. */
	public BigDecimal change(Long userId, Long productId, BigDecimal percent) {
		BigDecimal rate = percent.setScale(2, RoundingMode.HALF_UP);
		Target target = transactions.execute(status -> target(userId, productId));
		Boolean confirmed = target.productId() == null ? null
				: whop.updateAffiliateRate(target.apiKey(), target.productId(), rate);
		if (Boolean.FALSE.equals(confirmed)) {
			throw new BusinessRuleException("Whop did not change the commission, so it stays as it was.");
		}
		transactions.executeWithoutResult(status -> save(userId, productId, rate, confirmed));
		log.info("Affiliate commission changed productId={} rate={} confirmedByWhop={}", productId, rate, confirmed);
		return rate;
	}

	private Target target(Long userId, Long productId) {
		if (products.findByIdAndUserId(productId, userId).isEmpty()) {
			throw new ResourceNotFoundException("Product not found");
		}
		String externalId = whopProducts.findByProductId(productId)
				.map(RelayWhopProduct::getExternalProductId)
				.filter(StringUtils::hasText)
				.orElse(null);
		if (externalId == null) {
			return new Target(null, null);
		}
		return connections.findFirstByUserIdAndServiceIdIgnoreCaseAndStatusOrderByCreatedAtDesc(
						userId, WHOP, RelayServiceStatus.CONNECTED)
				.map(connection -> new Target(encryption.decrypt(connection.getEncryptedCredential()), externalId))
				.orElseThrow(() -> new BusinessRuleException("Connect Whop in Connections, then try again."));
	}

	private void save(Long userId, Long productId, BigDecimal rate, Boolean confirmed) {
		RelayProduct product = products.findByIdAndUserIdForUpdate(productId, userId)
				.orElseThrow(() -> new ResourceNotFoundException("Product not found"));
		whopProducts.findByProductId(productId).ifPresent(row -> {
			row.setAffiliateRate(rate);
			row.setAffiliateVerified(confirmed);
			whopProducts.save(row);
		});
		RelayListing listing = listings.findFirstByProductIdAndPlatformIgnoreCase(productId, WHOP)
				.orElseGet(() -> {
					RelayListing draft = new RelayListing();
					draft.setProduct(product);
					draft.setPlatform(WHOP);
					draft.setStatus(RelayListingStatus.DRAFT);
					return draft;
				});
		listing.setAffiliateRate(rate);
		listing.setAffiliateVerified(confirmed);
		listings.save(listing);
		channels.findByProductIdAndChannelTypeIgnoreCase(productId, "affiliates").ifPresent(channel -> {
			updateCard(channel, rate);
			channels.save(channel);
		});
	}

	/** The pitch and the note name the commission. */
	private void updateCard(RelayChannel channel, BigDecimal rate) {
		if (!StringUtils.hasText(channel.getSettingsJson())) {
			return;
		}
		try {
			Map<String, Object> settings = objectMapper.readValue(channel.getSettingsJson(), new TypeReference<>() {
			});
			settings.put("affiliateRate", rate);
			for (String key : new String[] { "pitch", "note" }) {
				if (settings.get(key) instanceof String text) {
					settings.put(key, text.replaceAll("(Affiliates earn |is on in Whop at )[\\d.]+%",
							"$1" + WhopAffiliateRate.text(rate)));
				}
			}
			channel.setSettingsJson(objectMapper.writeValueAsString(settings));
		}
		catch (Exception ex) {
			throw new IllegalStateException("Could not save the affiliates settings", ex);
		}
	}
}
