package com.expnai.relay.features.distribute.growth;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import com.expnai.relay.common.security.CredentialEncryptionService;
import com.expnai.relay.domain.entity.RelayProduct;
import com.expnai.relay.domain.entity.RelayServiceConnection;
import com.expnai.relay.domain.entity.RelayWhopProduct;
import com.expnai.relay.domain.enums.RelayServiceStatus;
import com.expnai.relay.domain.repository.RelayServiceConnectionRepository;
import com.expnai.relay.domain.repository.RelayWhopProductRepository;
import com.expnai.relay.features.whop.client.WhopApiClient;

import lombok.RequiredArgsConstructor;

/** Switches the affiliate programme on and off in Whop. */
@Service
@RequiredArgsConstructor
public class AffiliateService {

	private static final Logger log = LoggerFactory.getLogger(AffiliateService.class);

	private final RelayWhopProductRepository whopProducts;
	private final RelayServiceConnectionRepository connections;
	private final CredentialEncryptionService encryption;
	private final WhopApiClient whop;

	/** True when Whop accepted the rate. */
	public boolean enableOnWhop(RelayProduct product, BigDecimal rate) {
		RelayWhopProduct listing = whopProducts.findByProductId(product.getId()).orElse(null);
		if (listing == null || listing.getExternalProductId() == null || listing.getExternalProductId().isBlank()) {
			return false;
		}
		RelayServiceConnection conn = connections
				.findFirstByUserIdAndServiceIdIgnoreCaseAndStatusOrderByCreatedAtDesc(
						product.getUser().getId(), "whop", RelayServiceStatus.CONNECTED)
				.orElse(null);
		if (conn == null) {
			return false;
		}
		try {
			Map<String, Object> fields = new LinkedHashMap<>();
			fields.put("global_affiliate_status", "enabled");
			fields.put("global_affiliate_percentage", rate);
			whop.updateProduct(encryption.decrypt(conn.getEncryptedCredential()),
					listing.getExternalProductId(), fields);
			return true;
		}
		catch (Exception ex) {
			log.warn("Could not turn on Whop affiliates productId={}: {}", product.getId(), ex.getMessage());
			return false;
		}
	}

	/**
	 * False only when Whop refused, so the programme is still paying out. True when it is off or
	 * there is no listing or connection to act on.
	 */
	public boolean disableOnWhop(RelayProduct product) {
		RelayWhopProduct listing = whopProducts.findByProductId(product.getId()).orElse(null);
		if (listing == null || listing.getExternalProductId() == null || listing.getExternalProductId().isBlank()) {
			return true;
		}
		RelayServiceConnection conn = connections
				.findFirstByUserIdAndServiceIdIgnoreCaseAndStatusOrderByCreatedAtDesc(
						product.getUser().getId(), "whop", RelayServiceStatus.CONNECTED)
				.orElse(null);
		if (conn == null) {
			return true;
		}
		try {
			whop.updateProduct(encryption.decrypt(conn.getEncryptedCredential()),
					listing.getExternalProductId(), Map.of("global_affiliate_status", "disabled"));
			log.info("Whop affiliates turned off productId={}", product.getId());
			return true;
		}
		catch (Exception ex) {
			log.warn("Could not turn off Whop affiliates productId={}: {}", product.getId(), ex.getMessage());
			return false;
		}
	}
}
