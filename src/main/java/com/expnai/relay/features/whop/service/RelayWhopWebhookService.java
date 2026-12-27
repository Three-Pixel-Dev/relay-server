package com.expnai.relay.features.whop.service;

import java.io.IOException;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.expnai.relay.common.exception.BusinessRuleException;
import com.expnai.relay.common.exception.InvalidSessionException;
import com.expnai.relay.common.exception.ResourceNotFoundException;
import com.expnai.relay.common.security.CredentialEncryptionService;
import com.expnai.relay.domain.entity.RelayOrder;
import com.expnai.relay.domain.entity.RelayServiceConnection;
import com.expnai.relay.domain.entity.RelayWhopProduct;
import com.expnai.relay.domain.repository.RelayOrderRepository;
import com.expnai.relay.domain.repository.RelayServiceConnectionRepository;
import com.expnai.relay.domain.repository.RelayWhopProductRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import lombok.RequiredArgsConstructor;

/** Verifies Whop webhooks for a connection and records successful payments as orders. */
@Service
@RequiredArgsConstructor
public class RelayWhopWebhookService {

	private static final Logger log = LoggerFactory.getLogger(RelayWhopWebhookService.class);
	static final String ORDER_SOURCE = RelayWhopCommerceReader.PLATFORM;

	private final RelayServiceConnectionRepository connectionRepository;
	private final RelayWhopProductRepository whopProductRepository;
	private final RelayOrderRepository orderRepository;
	private final CredentialEncryptionService credentialEncryptionService;
	private final WhopWebhookVerifier verifier;
	private final ObjectMapper objectMapper;

	@Autowired(required = false)
	private WhopSaleChannelService saleChannels;

	@Transactional
	public void handle(String token, String webhookId, String timestamp, String signature, String body) {
		RelayServiceConnection connection = connectionRepository.findByWebhookToken(token)
				.orElseThrow(() -> new ResourceNotFoundException("Not found"));
		String secret = connection.getEncryptedWebhookSecret() == null
				? null
				: credentialEncryptionService.decrypt(connection.getEncryptedWebhookSecret());
		if (!verifier.verify(secret, webhookId, timestamp, signature, body, Instant.now())) {
			throw new InvalidSessionException("Invalid webhook signature");
		}

		JsonNode event;
		try {
			event = objectMapper.readTree(body);
		}
		catch (IOException ex) {
			throw new BusinessRuleException("Webhook body is not valid JSON.");
		}
		if (!"payment.succeeded".equals(text(event, "type"))) {
			return;
		}
		recordPayment(connection, event.path("data"));
	}

	private void recordPayment(RelayServiceConnection connection, JsonNode payment) {
		String paymentId = text(payment, "id");
		String externalProductId = text(payment, "product_id");
		if (externalProductId == null) {
			externalProductId = text(payment.path("product"), "id");
		}
		if (paymentId == null || externalProductId == null) {
			return;
		}
		RelayWhopProduct whop = whopProductRepository.findFirstByExternalProductId(externalProductId).orElse(null);
		if (whop == null || !whop.getProduct().getUser().getId().equals(connection.getUser().getId())) {
			log.info("Ignoring Whop payment for a product Relay did not publish for this account");
			return;
		}
		BigDecimal amount = WhopPaymentMoney.grossUsd(payment);
		BigDecimal net = WhopPaymentMoney.netUsd(payment);
		RelayOrder existing = orderRepository.findFirstBySourceAndExternalId(ORDER_SOURCE, paymentId).orElse(null);
		if (existing != null) {
			if (existing.getNetAmount() == null && net != null) {
				existing.setNetAmount(net);
				orderRepository.save(existing);
			}
			return;
		}
		if (amount == null) {
			log.warn("Whop payment {} has no readable amount; skipping", paymentId);
			return;
		}
		RelayOrder order = new RelayOrder();
		order.setProduct(whop.getProduct());
		order.setAmount(amount);
		order.setNetAmount(net);
		order.setSource(ORDER_SOURCE);
		order.setExternalId(paymentId);
		if (saleChannels != null) {
			order.setSaleChannel(saleChannels.linkChannel(whop.getProduct().getId(), payment));
			order.setAffiliateCreatorId(saleChannels.linkCreator(whop.getProduct().getId(), payment));
		}
		order.setOrderedAt(instant(text(payment, "paid_at"), text(payment, "created_at")));
		orderRepository.save(order);
	}

	private static Instant instant(String... candidates) {
		for (String candidate : candidates) {
			if (candidate == null) {
				continue;
			}
			try {
				return OffsetDateTime.parse(candidate).toInstant();
			}
			catch (DateTimeParseException ignored) {
				// try the next candidate
			}
		}
		return Instant.now();
	}

	private static String text(JsonNode node, String field) {
		JsonNode value = node == null ? null : node.get(field);
		if (value == null || value.isNull() || !value.isValueNode()) {
			return null;
		}
		String text = value.asText();
		return text == null || text.isBlank() ? null : text;
	}
}
