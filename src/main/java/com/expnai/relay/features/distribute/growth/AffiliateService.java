package com.expnai.relay.features.distribute.growth;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import com.expnai.relay.common.security.CredentialEncryptionService;
import com.expnai.relay.domain.entity.RelayChannel;
import com.expnai.relay.domain.entity.RelayProduct;
import com.expnai.relay.domain.entity.RelayServiceConnection;
import com.expnai.relay.domain.entity.RelayWhopProduct;
import com.expnai.relay.domain.enums.RelayServiceStatus;
import com.expnai.relay.domain.repository.RelayChannelRepository;
import com.expnai.relay.domain.repository.RelayServiceConnectionRepository;
import com.expnai.relay.domain.repository.RelayWhopProductRepository;
import com.expnai.relay.features.partners.dto.response.RelayScoutResultResponse;
import com.expnai.relay.features.partners.scout.RelayCreatorScoutService;
import com.expnai.relay.features.whop.client.WhopApiClient;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

import lombok.RequiredArgsConstructor;

/** Switches the affiliate programme on in Whop and looks for creators in the product's niche. */
@Service
@RequiredArgsConstructor
public class AffiliateService {

	static final int CREATORS = 20;
	private static final Logger log = LoggerFactory.getLogger(AffiliateService.class);

	private final RelayWhopProductRepository whopProducts;
	private final RelayServiceConnectionRepository connections;
	private final CredentialEncryptionService encryption;
	private final WhopApiClient whop;
	private final RelayCreatorScoutService scout;
	private final RelayChannelRepository channels;
	private final TransactionTemplate transactions;
	private final ObjectMapper objectMapper;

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

	/** Searching takes minutes, so it runs outside the request and saves when it ends. */
	@Async("relayBackgroundLookupExecutor")
	public void findCreatorsAsync(Long channelId, String niche) {
		if (niche == null || niche.isBlank()) {
			return;
		}
		Map<String, Map<String, String>> found = new LinkedHashMap<>();
		for (String query : List.of(niche, niche + " tips", niche + " for beginners", niche + " guide",
				niche + " how to")) {
			try {
				for (RelayScoutResultResponse r : scout.scout(query, List.of("youtube"),
						new ArrayList<>(found.keySet()))) {
					if (r.handle() != null && found.size() < CREATORS) {
						found.putIfAbsent(r.handle(), Map.of(
								"name", r.name() != null ? r.name() : r.handle(),
								"url", r.url() != null ? r.url() : "",
								"followers", r.followers() != null ? r.followers() : ""));
					}
				}
			}
			catch (Exception ex) {
				log.warn("Affiliate creator search failed channelId={}: {}", channelId, ex.getMessage());
			}
			if (found.size() >= CREATORS) {
				break;
			}
		}
		if (!found.isEmpty()) {
			save(channelId, new ArrayList<>(found.values()));
		}
	}

	private void save(Long channelId, List<Map<String, String>> creators) {
		transactions.executeWithoutResult(status -> channels.findById(channelId).ifPresent(channel -> {
			try {
				Map<String, Object> settings = read(channel);
				settings.put("creators", creators);
				settings.put("note", "Found " + creators.size() + " creators. Send them your pitch.");
				channel.setSettingsJson(objectMapper.writeValueAsString(settings));
				channels.save(channel);
			}
			catch (Exception ex) {
				log.warn("Could not save creators channelId={}: {}", channelId, ex.getMessage());
			}
		}));
	}

	private Map<String, Object> read(RelayChannel channel) throws Exception {
		return channel.getSettingsJson() == null ? new LinkedHashMap<>()
				: objectMapper.readValue(channel.getSettingsJson(), new TypeReference<>() {
				});
	}
}
