package com.expnai.relay.features.subscription.serviceImpl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import com.expnai.relay.domain.entity.RelaySubscription;
import com.expnai.relay.domain.repository.RelaySubscriptionRepository;
import com.expnai.relay.features.subscription.payment.RelayPaddleCheckoutService;
import com.fasterxml.jackson.databind.ObjectMapper;

@ExtendWith(MockitoExtension.class)
class RelayPaddleWebhookDedupeTest {

	@Mock
	private RelaySubscriptionRepository subscriptions;

	@Mock
	private RelayPaddleCheckoutService paddle;

	@InjectMocks
	private RelaySubscriptionServiceImpl service;

	@Test
	void subscriptionActivatedDoesNotStoreThePurchaseAgain() throws Exception {
		var mapper = new ObjectMapper();
		var event = mapper.readTree("{\"event_type\":\"subscription.activated\",\"data\":{\"id\":\"sub_01abc\"}}");
		when(paddle.parseAndVerifyWebhook("body", "signature")).thenReturn(event);

		service.handlePaddleWebhook("body", "signature");

		verifyNoInteractions(subscriptions);
	}

	@Test
	void pendingAdjustmentStaysRefundRequested() throws Exception {
		RelaySubscription sub = subscription("txn_01h");
		var event = new ObjectMapper().readTree("""
				{"event_type":"adjustment.created","data":{"id":"adj_1","action":"refund","type":"full","status":"pending_approval","transaction_id":"txn_01h"}}
				""");
		when(paddle.parseAndVerifyWebhook("body", "signature")).thenReturn(event);
		when(subscriptions.findByPaymentOrAdjustmentRef(anyString())).thenReturn(List.of());
		when(subscriptions.findByPaymentOrAdjustmentRef("txn_01h")).thenReturn(List.of(sub));

		service.handlePaddleWebhook("body", "signature");

		assertNull(sub.getRefundedAt());
		assertNotNull(sub.getRefundRequestedAt());
		assertEquals("adj_1", sub.getRefundAdjustmentId());
	}

	@Test
	void approvedAdjustmentMarksTheRefundCompleted() throws Exception {
		RelaySubscription sub = subscription("txn_01h");
		sub.setRefundRequestedAt(java.time.Instant.parse("2026-12-17T00:00:00Z"));
		var event = new ObjectMapper().readTree("""
				{"event_type":"adjustment.updated","data":{"id":"adj_1","action":"refund","type":"full","status":"approved","transaction_id":"txn_01h"}}
				""");
		when(paddle.parseAndVerifyWebhook("body", "signature")).thenReturn(event);
		when(subscriptions.findByPaymentOrAdjustmentRef(anyString())).thenReturn(List.of());
		when(subscriptions.findByPaymentOrAdjustmentRef("txn_01h")).thenReturn(List.of(sub));

		service.handlePaddleWebhook("body", "signature");

		assertNotNull(sub.getRefundedAt());
		assertEquals("adj_1", sub.getRefundAdjustmentId());
	}

	private static RelaySubscription subscription(String reference) {
		RelaySubscription sub = new RelaySubscription();
		sub.setId(10L);
		sub.setStripeSubscriptionId(reference);
		sub.setPaymentReference(reference);
		return sub;
	}
}
