package com.expnai.relay.features.whop.service;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import com.expnai.relay.common.security.CredentialEncryptionService;
import com.expnai.relay.domain.entity.RelayOrder;
import com.expnai.relay.domain.entity.RelayProduct;
import com.expnai.relay.domain.entity.RelayServiceConnection;
import com.expnai.relay.domain.entity.RelayUser;
import com.expnai.relay.domain.enums.RelayServiceStatus;
import com.expnai.relay.domain.repository.RelayOrderRepository;
import com.expnai.relay.domain.repository.RelayServiceConnectionRepository;
import com.expnai.relay.features.whop.client.WhopApiClient;
import com.fasterxml.jackson.databind.JsonNode;

import lombok.RequiredArgsConstructor;

/**
 * Fills {@link RelayOrder#getNetAmount()} from Whop {@code amount_after_fees} for sales stored
 * before that field was saved. Looks up the creator's own payment; does not estimate a fee.
 */
@Component
@RequiredArgsConstructor
public class RelayWhopNetBackfill {

	private static final Logger log = LoggerFactory.getLogger(RelayWhopNetBackfill.class);
	private static final int MAX_FETCHES = 25;
	private static final Duration MISS_BACKOFF = Duration.ofMinutes(30);

	private final Map<String, Instant> missUntil = new ConcurrentHashMap<>();

	private final RelayOrderRepository orderRepository;
	private final RelayServiceConnectionRepository connectionRepository;
	private final CredentialEncryptionService credentialEncryptionService;
	private final WhopApiClient whopApiClient;
	private final PlatformTransactionManager transactionManager;

	public void fill(List<RelayOrder> orders) {
		if (orders == null || orders.isEmpty()) {
			return;
		}
		List<RelayOrder> missing = orders.stream().filter(this::needsNet).limit(MAX_FETCHES).toList();
		fetchAndStore(missing);
	}

	public void fillRecentMissing() {
		fill(orderRepository.findBySourceIgnoreCaseAndNetAmountIsNullAndExternalIdIsNotNull(
				RelayWhopCommerceReader.PLATFORM, PageRequest.of(0, MAX_FETCHES)));
	}

	private void fetchAndStore(List<RelayOrder> missing) {
		if (missing.isEmpty()) {
			return;
		}
		Map<Long, String> apiKeys = new LinkedHashMap<>();
		Map<Long, BigDecimal> found = new LinkedHashMap<>();
		for (RelayOrder order : missing) {
			String externalId = order.getExternalId();
			try {
				String apiKey = apiKeyFor(order, apiKeys);
				if (apiKey == null) {
					rememberMiss(externalId);
					continue;
				}
				JsonNode payment = whopApiClient.retrievePayment(apiKey, externalId);
				BigDecimal net = WhopPaymentMoney.netUsd(payment);
				if (net == null) {
					rememberMiss(externalId);
					continue;
				}
				missUntil.remove(externalId);
				order.setNetAmount(net);
				if (order.getId() != null) {
					found.put(order.getId(), net);
				}
			}
			catch (RuntimeException ex) {
				rememberMiss(externalId);
				log.info("Whop net lookup failed for {}: {}", externalId, ex.getMessage());
			}
		}
		persist(found);
	}

	private void persist(Map<Long, BigDecimal> found) {
		if (found.isEmpty()) {
			return;
		}
		TransactionTemplate write = new TransactionTemplate(transactionManager);
		write.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
		write.executeWithoutResult(status -> found.forEach((id, net) -> orderRepository.findById(id).ifPresent(row -> {
			if (row.getNetAmount() == null) {
				row.setNetAmount(net);
				orderRepository.save(row);
			}
		})));
	}

	private boolean needsNet(RelayOrder order) {
		if (order == null || order.getNetAmount() != null) {
			return false;
		}
		String externalId = order.getExternalId();
		if (externalId == null || externalId.isBlank()) {
			return false;
		}
		String source = order.getSource();
		if (source != null && !source.isBlank() && !RelayWhopCommerceReader.PLATFORM.equalsIgnoreCase(source)) {
			return false;
		}
		Instant until = missUntil.get(externalId);
		return until == null || Instant.now().isAfter(until);
	}

	private void rememberMiss(String externalId) {
		if (externalId == null || externalId.isBlank()) {
			return;
		}
		Instant now = Instant.now();
		missUntil.values().removeIf(until -> now.isAfter(until));
		missUntil.put(externalId, now.plus(MISS_BACKOFF));
	}

	private String apiKeyFor(RelayOrder order, Map<Long, String> cache) {
		RelayProduct product = order.getProduct();
		RelayUser user = product == null ? null : product.getUser();
		if (user == null || user.getId() == null) {
			return null;
		}
		Long userId = user.getId();
		if (cache.containsKey(userId)) {
			String cached = cache.get(userId);
			return cached.isEmpty() ? null : cached;
		}
		RelayServiceConnection connection = connectionRepository
				.findFirstByUserIdAndServiceIdIgnoreCaseAndStatusOrderByCreatedAtDesc(
						userId, RelayWhopCommerceReader.PLATFORM, RelayServiceStatus.CONNECTED)
				.orElse(null);
		if (connection == null || connection.getEncryptedCredential() == null
				|| connection.getEncryptedCredential().isBlank()) {
			cache.put(userId, "");
			return null;
		}
		String apiKey = credentialEncryptionService.decrypt(connection.getEncryptedCredential());
		cache.put(userId, apiKey == null ? "" : apiKey);
		return apiKey == null || apiKey.isBlank() ? null : apiKey;
	}
}
