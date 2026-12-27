package com.expnai.relay.features.subscription.serviceImpl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionTemplate;

import com.expnai.relay.domain.entity.RelaySubscription;
import com.expnai.relay.domain.entity.RelayUser;
import com.expnai.relay.domain.enums.RelaySubscriptionPlan;
import com.expnai.relay.domain.enums.RelaySubscriptionStatus;
import com.expnai.relay.domain.repository.RelaySubscriptionRepository;
import com.expnai.relay.domain.repository.RelayUserRepository;
import com.expnai.relay.features.subscription.mapper.RelaySubscriptionMapper;
import com.expnai.relay.features.subscription.payment.RelayPaddleCheckoutService;
import com.expnai.relay.features.subscription.payment.RelayPaymentProviderFactory;
import com.expnai.relay.features.subscription.service.RelayStripeCardCheckoutService;
import com.fasterxml.jackson.databind.ObjectMapper;

class RelayPaddleRefundAndRenewalTest {

	private final RelaySubscriptionRepository subscriptions = mock(RelaySubscriptionRepository.class);
	private final RelayPaddleCheckoutService paddle = mock(RelayPaddleCheckoutService.class);
	private final RelaySubscriptionServiceImpl service = new RelaySubscriptionServiceImpl(
			subscriptions, mock(RelayUserRepository.class), new RelaySubscriptionMapper(),
			mock(RelayStripeCardCheckoutService.class), paddle, mock(RelayPaymentProviderFactory.class),
			new com.expnai.relay.features.subscription.service.SubscriptionAccessService(subscriptions));

	private static RelaySubscription sub(String reference) {
		RelaySubscription sub = new RelaySubscription();
		sub.setId(10L);
		sub.setPlan(RelaySubscriptionPlan.SIX_MONTHS);
		sub.setStatus(RelaySubscriptionStatus.ACTIVE);
		sub.setPaymentProvider("PADDLE");
		sub.setPaymentReference(reference);
		sub.setStripeSubscriptionId(reference);
		sub.setCurrentPeriodEnd(Instant.now().plusSeconds(3600));
		return sub;
	}

	private void webhook(String json) throws Exception {
		when(paddle.parseAndVerifyWebhook("body", "signature")).thenReturn(new ObjectMapper().readTree(json));
		service.handlePaddleWebhook("body", "signature");
	}

	@Test
	void approvedFullRefundEndsThatRowOnly() throws Exception {
		RelaySubscription first = sub("txn_01h");
		RelaySubscription other = sub("txn_other");
		when(subscriptions.findByPaymentOrAdjustmentRef(anyString())).thenReturn(List.of());
		when(subscriptions.findByPaymentOrAdjustmentRef("txn_01h")).thenReturn(List.of(first));
		webhook("{\"event_type\":\"adjustment.updated\",\"data\":{\"id\":\"adj_1\",\"action\":\"refund\",\"type\":\"full\",\"status\":\"approved\",\"transaction_id\":\"txn_01h\"}}");
		assertEquals(RelaySubscriptionStatus.CANCELED, first.getStatus());
		assertNotNull(first.getRefundedAt());
		assertNotNull(first.getCanceledAt());
		assertEquals(false, first.isCancelAtPeriodEnd());
		assertEquals(RelaySubscriptionStatus.ACTIVE, other.getStatus());
		assertNull(other.getRefundedAt());
	}

	@Test
	void pendingAndPartialRefundsDoNotEndThePlan() throws Exception {
		RelaySubscription pending = sub("txn_01h");
		when(subscriptions.findByPaymentOrAdjustmentRef(anyString())).thenReturn(List.of());
		when(subscriptions.findByPaymentOrAdjustmentRef("txn_01h")).thenReturn(List.of(pending));
		webhook("{\"event_type\":\"adjustment.created\",\"data\":{\"id\":\"adj_1\",\"action\":\"refund\",\"type\":\"full\",\"status\":\"pending_approval\",\"transaction_id\":\"txn_01h\"}}");
		assertEquals(RelaySubscriptionStatus.ACTIVE, pending.getStatus());
		assertNull(pending.getRefundedAt());

		RelaySubscription partial = sub("txn_01h");
		when(subscriptions.findByPaymentOrAdjustmentRef("txn_01h")).thenReturn(List.of(partial));
		webhook("{\"event_type\":\"adjustment.updated\",\"data\":{\"id\":\"adj_2\",\"action\":\"refund\",\"type\":\"partial\",\"status\":\"approved\",\"transaction_id\":\"txn_01h\"}}");
		assertEquals(RelaySubscriptionStatus.ACTIVE, partial.getStatus());
		assertNull(partial.getRefundedAt());
	}

	@Test
	void renewalWithNewTransactionIdGivesNewFullPeriod() throws Exception {
		RelayUser user = new RelayUser();
		user.setId(1L);
		when(subscriptions.findFirstByStripeSubscriptionId("txn_new")).thenReturn(Optional.empty());
		when(subscriptions.findFirstByUserIdAndStatusInOrderByCreatedAtDesc(any(), any()))
				.thenReturn(Optional.empty());
		when(subscriptions.save(any())).thenAnswer(inv -> inv.getArgument(0));
		when(paddle.parseAndVerifyWebhook("body", "signature")).thenReturn(new ObjectMapper().readTree(
				"{\"event_type\":\"transaction.completed\",\"data\":{\"id\":\"txn_new\",\"status\":\"completed\",\"custom_data\":{\"user_id\":\"1\",\"plan\":\"SIX_MONTHS\"}}}"));
		// requirePaidPayload is a real method on the mock, so stub it directly.
		when(paddle.requirePaidPayload(any())).thenReturn(new com.expnai.relay.features.subscription.payment.RelayPaidCheckoutPayload(
				com.expnai.relay.features.subscription.payment.RelayPaymentProvider.PADDLE, 1L,
				RelaySubscriptionPlan.SIX_MONTHS, "txn_new", "ctm_1", null));
		com.expnai.relay.domain.repository.RelayUserRepository users = mock(com.expnai.relay.domain.repository.RelayUserRepository.class);
		// service was built with a mock userRepository; re-stub via the shared mock is not possible, so
		// activateFromPaidCheckout looks the user up through the constructor mock (returns empty by default).
		// Instead assert the webhook path reaches activation without error by using a fresh service below.
		RelaySubscriptionServiceImpl fresh = new RelaySubscriptionServiceImpl(
				subscriptions, users, new RelaySubscriptionMapper(),
				mock(RelayStripeCardCheckoutService.class), paddle, mock(RelayPaymentProviderFactory.class),
				new com.expnai.relay.features.subscription.service.SubscriptionAccessService(subscriptions));
		when(users.findById(1L)).thenReturn(Optional.of(user));
		fresh.handlePaddleWebhook("body", "signature");
		// A new row was saved with a fresh period end in the future.
		org.mockito.ArgumentCaptor<RelaySubscription> captor = org.mockito.ArgumentCaptor.forClass(RelaySubscription.class);
		verify(subscriptions).save(captor.capture());
		assertEquals(RelaySubscriptionStatus.ACTIVE, captor.getValue().getStatus());
		assertTrue(captor.getValue().getCurrentPeriodEnd().isAfter(Instant.now()));
		assertEquals("txn_new", captor.getValue().getPaymentReference());
	}
}
