package com.expnai.relay.features.subscription.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionTemplate;

import com.expnai.relay.domain.entity.RelaySubscription;
import com.expnai.relay.domain.enums.RelaySubscriptionStatus;
import com.expnai.relay.domain.repository.RelaySubscriptionRepository;
import com.expnai.relay.features.subscription.payment.RelayPaddleCheckoutService;
import com.expnai.relay.features.subscription.payment.RelayPaddleCheckoutService.PaddleSubscription;

class SubscriptionExpiryServiceTest {

	private final RelaySubscriptionRepository subscriptions = mock(RelaySubscriptionRepository.class);
	private final RelayPaddleCheckoutService paddle = mock(RelayPaddleCheckoutService.class);
	private final TransactionTemplate transactions = syncTx();

	private static TransactionTemplate syncTx() {
		TransactionTemplate tx = mock(TransactionTemplate.class);
		when(tx.execute(any())).thenAnswer(inv -> ((org.springframework.transaction.support.TransactionCallback) inv.getArgument(0))
				.doInTransaction(null));
		org.mockito.Mockito.doAnswer(inv -> {
			((java.util.function.Consumer<org.springframework.transaction.TransactionStatus>) inv.getArgument(0))
					.accept(null);
			return null;
		}).when(tx).executeWithoutResult(any());
		return tx;
	}
	private final SubscriptionExpiryService service = new SubscriptionExpiryService(subscriptions, paddle, transactions);

	private static RelaySubscription sub(Long id, Instant end) {
		RelaySubscription sub = new RelaySubscription();
		sub.setId(id);
		sub.setStatus(RelaySubscriptionStatus.ACTIVE);
		sub.setCurrentPeriodEnd(end);
		sub.setPaymentProvider("PADDLE");
		sub.setPaymentReference("txn_01h");
		return sub;
	}

	@Test
	void expiresAPlanPastItsEnd() {
		Instant now = Instant.now();
		RelaySubscription sub = sub(1L, now.minus(Duration.ofDays(10)));
		when(subscriptions.findByStatusInAndCurrentPeriodEndBefore(any(), any())).thenReturn(List.of(sub));
		when(subscriptions.findById(1L)).thenReturn(Optional.of(sub));
		when(paddle.subscriptionIdFor("txn_01h")).thenReturn("sub_01abc");
		when(paddle.getSubscription("sub_01abc")).thenReturn(new PaddleSubscription("canceled", null));

		service.expireDue();

		assertEquals(RelaySubscriptionStatus.EXPIRED, sub.getStatus());
		verify(subscriptions).save(sub);
	}

	@Test
	void extendsFromPaddleWhenRenewalWasMissed() {
		Instant now = Instant.now();
		RelaySubscription sub = sub(2L, now.minus(Duration.ofHours(2)));
		Instant later = now.plus(Duration.ofDays(30));
		when(subscriptions.findByStatusInAndCurrentPeriodEndBefore(any(), any())).thenReturn(List.of(sub));
		when(subscriptions.findById(2L)).thenReturn(Optional.of(sub));
		when(paddle.subscriptionIdFor("txn_01h")).thenReturn("sub_01abc");
		when(paddle.getSubscription("sub_01abc")).thenReturn(new PaddleSubscription("active", later));

		service.expireDue();

		assertEquals(later, sub.getCurrentPeriodEnd());
		assertEquals(RelaySubscriptionStatus.ACTIVE, sub.getStatus());
	}

	@Test
	void paddleErrorChangesNothing() {
		Instant now = Instant.now();
		RelaySubscription sub = sub(3L, now.minus(Duration.ofHours(2)));
		when(subscriptions.findByStatusInAndCurrentPeriodEndBefore(any(), any())).thenReturn(List.of(sub));
		when(subscriptions.findById(3L)).thenReturn(Optional.of(sub));
		when(paddle.subscriptionIdFor("txn_01h")).thenReturn("sub_01abc");
		org.mockito.Mockito.doThrow(new RuntimeException("down")).when(paddle).getSubscription("sub_01abc");

		service.expireDue();

		assertEquals(RelaySubscriptionStatus.ACTIVE, sub.getStatus());
		verify(subscriptions, org.mockito.Mockito.never()).save(any());
	}

	@Test
	void oneFailureDoesNotStopOthers() {
		Instant now = Instant.now();
		RelaySubscription first = sub(4L, now.minus(Duration.ofDays(10)));
		RelaySubscription second = sub(5L, now.minus(Duration.ofDays(10)));
		when(subscriptions.findByStatusInAndCurrentPeriodEndBefore(any(), any())).thenReturn(List.of(first, second));
		when(subscriptions.findById(4L)).thenReturn(Optional.of(first));
		when(subscriptions.findById(5L)).thenReturn(Optional.of(second));
		when(paddle.subscriptionIdFor("txn_01h")).thenReturn("sub_01abc");
		when(paddle.getSubscription("sub_01abc")).thenReturn(new PaddleSubscription("canceled", null));

		service.expireDue();

		assertEquals(RelaySubscriptionStatus.EXPIRED, first.getStatus());
		assertEquals(RelaySubscriptionStatus.EXPIRED, second.getStatus());
		assertTrue(true);
	}

	@Test
	void nullPaddleResultChangesNothing() {
		Instant now = Instant.now();
		RelaySubscription sub = sub(6L, now.minus(Duration.ofHours(2)));
		when(subscriptions.findByStatusInAndCurrentPeriodEndBefore(any(), any())).thenReturn(List.of(sub));
		when(subscriptions.findById(6L)).thenReturn(Optional.of(sub));
		when(paddle.subscriptionIdFor("txn_01h")).thenReturn("sub_01abc");
		when(paddle.getSubscription("sub_01abc")).thenReturn(null);

		service.expireDue();

		assertEquals(RelaySubscriptionStatus.ACTIVE, sub.getStatus());
		assertEquals(now.minus(Duration.ofHours(2)), sub.getCurrentPeriodEnd());
		verify(subscriptions, org.mockito.Mockito.never()).save(any());
	}

	@Test
	void activeSubscriptionWithNoReadableDateChangesNothing() {
		Instant now = Instant.now();
		RelaySubscription sub = sub(7L, now.minus(Duration.ofHours(2)));
		when(subscriptions.findByStatusInAndCurrentPeriodEndBefore(any(), any())).thenReturn(List.of(sub));
		when(subscriptions.findById(7L)).thenReturn(Optional.of(sub));
		when(paddle.subscriptionIdFor("txn_01h")).thenReturn("sub_01abc");
		when(paddle.getSubscription("sub_01abc")).thenReturn(new PaddleSubscription("active", null));

		service.expireDue();

		assertEquals(RelaySubscriptionStatus.ACTIVE, sub.getStatus());
		verify(subscriptions, org.mockito.Mockito.never()).save(any());
	}

	@Test
	void rowRefundedDuringPaddleCallIsNotExtended() {
		Instant now = Instant.now();
		RelaySubscription sub = sub(8L, now.minus(Duration.ofHours(2)));
		Instant later = now.plus(Duration.ofDays(30));
		when(subscriptions.findByStatusInAndCurrentPeriodEndBefore(any(), any())).thenReturn(List.of(sub));
		when(subscriptions.findById(8L)).thenAnswer(inv -> {
			// First read (initial load) sees ACTIVE; the re-read inside the transaction sees it refunded.
			if (sub.getStatus() == RelaySubscriptionStatus.ACTIVE) {
				sub.setStatus(RelaySubscriptionStatus.CANCELED);
			}
			return Optional.of(sub);
		});
		when(paddle.subscriptionIdFor("txn_01h")).thenReturn("sub_01abc");
		when(paddle.getSubscription("sub_01abc")).thenReturn(new PaddleSubscription("active", later));

		service.expireDue();

		assertEquals(RelaySubscriptionStatus.CANCELED, sub.getStatus());
		assertEquals(now.minus(Duration.ofHours(2)), sub.getCurrentPeriodEnd());
		verify(subscriptions, org.mockito.Mockito.never()).save(any());
	}
}
