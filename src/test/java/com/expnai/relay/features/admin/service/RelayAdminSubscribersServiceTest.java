package com.expnai.relay.features.admin.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;

import com.expnai.relay.domain.entity.RelaySubscription;
import com.expnai.relay.domain.entity.RelayUser;
import com.expnai.relay.domain.enums.RelaySubscriptionPlan;
import com.expnai.relay.domain.enums.RelaySubscriptionStatus;
import com.expnai.relay.domain.repository.RelaySubscriptionRepository;
import com.expnai.relay.domain.repository.RelayUserRepository;
import com.expnai.relay.features.admin.dto.RelayAdminSubscriberActionRequest;
import com.expnai.relay.features.subscription.payment.RelayPaddleCheckoutService;
import com.expnai.relay.features.subscription.payment.RelayPaddleCheckoutService.PaddleAdjustment;

class RelayAdminSubscribersServiceTest {

	private RelayUserRepository users;
	private RelaySubscriptionRepository subscriptions;
	private RelayPaddleCheckoutService paddle;
	private RelayAdminSubscribersService service;

	@BeforeEach
	void setUp() {
		users = mock(RelayUserRepository.class);
		subscriptions = mock(RelaySubscriptionRepository.class);
		paddle = mock(RelayPaddleCheckoutService.class);
		service = new RelayAdminSubscribersService(subscriptions, users, paddle);
		when(users.count()).thenReturn(2L);
		when(users.countWithoutSubscription()).thenReturn(1L);
		when(subscriptions.countUsersByLatestStatus(any())).thenReturn(0L);
	}

	@Test
	void listIncludesUsersWhoNeverBoughtAPlan() {
		RelayUser buyer = user(1L, "Buyer", "buyer@example.com");
		RelayUser plain = user(2L, "relay914", "relay914@example.com");
		RelaySubscription paid = subscription(buyer, "txn_01h", RelaySubscriptionPlan.YEARLY);
		when(users.searchAdmin(eq(null), eq("ALL"), eq(null), eq(null), any(Pageable.class)))
				.thenReturn(new PageImpl<>(List.of(buyer, plain)));
		when(subscriptions.findLatestForUsers(anyCollection())).thenReturn(List.of(paid));
		when(subscriptions.countGroupedByUserId(anyCollection()))
				.thenReturn(List.<Object[]>of(new Object[] { 1L, 1L }));

		var page = service.list(null, null, null, 0, 25);

		assertEquals(2, page.items().size());
		assertEquals("YEARLY", page.items().get(0).plan());
		assertNull(page.items().get(0).amountUsd());
		assertEquals("none", page.items().get(0).amountKind());
		assertEquals("PADDLE", page.items().get(0).paymentProvider());
		assertEquals("txn_01h", page.items().get(0).paymentReference());
		assertEquals("", page.items().get(1).plan());
		assertEquals("NONE", page.items().get(1).status());
		assertNull(page.items().get(1).amountUsd());
		assertEquals(1, page.summary().none());
	}

	@Test
	void refundKeepsThePaidAmountAndRecordsPaddle() {
		RelayUser buyer = user(1L, "Buyer", "buyer@example.com");
		RelaySubscription paid = subscription(buyer, "txn_01h", RelaySubscriptionPlan.SIX_MONTHS);
		paid.setAmountUsd(new BigDecimal("99.00"));
		paid.setPaymentProvider("PADDLE");
		when(users.findById(1L)).thenReturn(Optional.of(buyer));
		when(subscriptions.findFirstByUserIdOrderByCreatedAtDesc(1L)).thenReturn(Optional.of(paid));
		when(subscriptions.findByUserIdOrderByCreatedAtDesc(1L)).thenReturn(List.of(paid));
		when(paddle.refundTransaction("txn_01h")).thenReturn(pendingRefund("adj_1"));

		var outcome = service.apply(1L, new RelayAdminSubscriberActionRequest("refund", null, null));

		assertTrue(outcome.message().contains("adj_1"));
		assertTrue(outcome.message().contains("Refund requested"));
		assertEquals("99.00", outcome.detail().current().amountUsd());
		assertEquals("CANCELED", outcome.detail().current().status());
		assertNull(outcome.detail().current().refundedAt());
		assertTrue(outcome.detail().current().refundRequestedAt() != null);
		verify(paddle).refundTransaction("txn_01h");
	}

	@Test
	void anApprovedPaddleRefundIsMarkedRefunded() {
		RelayUser buyer = user(1L, "Buyer", "buyer@example.com");
		RelaySubscription paid = subscription(buyer, "txn_01h", RelaySubscriptionPlan.SIX_MONTHS);
		paid.setPaymentProvider("PADDLE");
		when(users.findById(1L)).thenReturn(Optional.of(buyer));
		when(subscriptions.findFirstByUserIdOrderByCreatedAtDesc(1L)).thenReturn(Optional.of(paid));
		when(subscriptions.findByUserIdOrderByCreatedAtDesc(1L)).thenReturn(List.of(paid));
		when(paddle.refundTransaction("txn_01h")).thenReturn(
				new PaddleAdjustment("adj_ok", "refund", "approved", "full", "txn_01h", null));

		var outcome = service.apply(1L, new RelayAdminSubscriberActionRequest("refund", null, null));

		assertTrue(outcome.message().contains("approved"));
		assertTrue(outcome.detail().current().refundedAt() != null);
		assertTrue(paid.getRefundedAt() != null);
	}

	@Test
	void blockSignsTheUserOutByBumpingTokenVersion() {
		RelayUser plain = user(2L, "relay914", "relay914@example.com");
		plain.setTokenVersion(3L);
		when(users.findById(2L)).thenReturn(Optional.of(plain));
		when(subscriptions.findByUserIdOrderByCreatedAtDesc(2L)).thenReturn(List.of());

		var outcome = service.apply(2L, new RelayAdminSubscriberActionRequest("block", null, null));

		assertTrue(plain.isBlocked());
		assertEquals(4L, plain.getTokenVersion());
		assertTrue(outcome.detail().current().blocked());
		verify(users).save(plain);
	}

	@Test
	void paddleSubscriptionIdIsNotLabeledStripe() {
		RelayUser buyer = user(1L, "Buyer", "buyer@example.com");
		RelaySubscription paid = subscription(buyer, "sub_01hpaddle", RelaySubscriptionPlan.SIX_MONTHS);
		paid.setPaymentProvider("STRIPE");
		paid.setAmountUsd(new BigDecimal("79.00"));
		when(users.searchAdmin(eq(null), eq("ALL"), eq(null), eq(null), any(Pageable.class)))
				.thenReturn(new PageImpl<>(List.of(buyer)));
		when(subscriptions.findLatestForUsers(anyCollection())).thenReturn(List.of(paid));
		when(subscriptions.countGroupedByUserId(anyCollection()))
				.thenReturn(List.<Object[]>of(new Object[] { 1L, 1L }));

		var page = service.list(null, null, null, 0, 25);

		assertEquals("PADDLE", page.items().get(0).paymentProvider());
		assertEquals("79.00", page.items().get(0).amountUsd());
		assertEquals("paid", page.items().get(0).amountKind());
	}

	@Test
	void cancelStopsThePaddleSubscription() {
		RelayUser buyer = user(1L, "Buyer", "buyer@example.com");
		RelaySubscription paid = subscription(buyer, "sub_01hpaddle", RelaySubscriptionPlan.SIX_MONTHS);
		paid.setPaymentProvider("PADDLE");
		paid.setCurrentPeriodEnd(Instant.parse("2099-06-01T00:00:00Z"));
		when(users.findById(1L)).thenReturn(Optional.of(buyer));
		when(subscriptions.findFirstByUserIdOrderByCreatedAtDesc(1L)).thenReturn(Optional.of(paid));
		when(subscriptions.findByUserIdOrderByCreatedAtDesc(1L)).thenReturn(List.of(paid));

		var outcome = service.apply(1L, new RelayAdminSubscriberActionRequest("cancel", null, null));

		verify(paddle).cancelSubscriptionAtPeriodEnd("sub_01hpaddle");
		verify(paddle, never()).cancelSubscription(anyString());
		verify(paddle, never()).refundTransaction(anyString());
		assertTrue(outcome.message().contains("stays active until the current period ends"));
		assertTrue(outcome.message().contains("No refund"));
		assertEquals("ACTIVE", outcome.detail().current().status());
		assertTrue(outcome.detail().current().cancelAtPeriodEnd());
		assertEquals("2099-06-01T00:00:00Z", outcome.detail().current().currentPeriodEnd());
		assertTrue(paid.isCancelAtPeriodEnd());
		assertEquals(RelaySubscriptionStatus.ACTIVE, paid.getStatus());
	}

	@Test
	void cancelFindsTheSubscriptionBehindACheckoutTransaction() {
		givenBuyerWith("txn_01h");
		when(paddle.subscriptionIdFor("txn_01h")).thenReturn("sub_01abc");

		var outcome = service.apply(1L, new RelayAdminSubscriberActionRequest("cancel_at_period_end", null, null));

		verify(paddle).cancelSubscriptionAtPeriodEnd("sub_01abc");
		verify(paddle, never()).cancelSubscription(anyString());
		assertTrue(outcome.message().contains("end of the billing period"));
		assertEquals("ACTIVE", outcome.detail().current().status());
	}

	@Test
	void extendMovesTheNextPaddleBill() {
		RelaySubscription paid = givenBuyerWith("txn_01h");
		paid.setCurrentPeriodEnd(Instant.parse("2099-01-01T00:00:00.123456Z"));
		when(paddle.subscriptionIdFor("txn_01h")).thenReturn("sub_01abc");

		service.apply(1L, new RelayAdminSubscriberActionRequest("extend", 30, null));

		verify(paddle).postponeNextBill("sub_01abc", Instant.parse("2099-01-31T00:00:00Z"));
	}

	@Test
	void extendMessageShowsNewEndDateForPaddlePlan() {
		RelaySubscription paid = givenBuyerWith("txn_01h");
		paid.setCurrentPeriodEnd(Instant.parse("2099-01-01T00:00:00.123456Z"));
		when(paddle.subscriptionIdFor("txn_01h")).thenReturn("sub_01abc");

		var outcome = service.apply(1L, new RelayAdminSubscriberActionRequest("extend", 30, null));

		verify(paddle).postponeNextBill("sub_01abc", Instant.parse("2099-01-31T00:00:00Z"));
		assertTrue(outcome.message().contains("Access extended by 30 days. New end date: 31 Jan 2099."));
		assertTrue(outcome.message().contains("Paddle next bill moved to 31 Jan 2099."));
	}

	@Test
	void extendMessageShowsNewEndDateForNonPaddlePlan() {
		RelaySubscription free = givenBuyerWith(null);
		free.setPaymentProvider("FREE");
		free.setCurrentPeriodEnd(Instant.parse("2099-01-01T00:00:00Z"));

		var outcome = service.apply(1L, new RelayAdminSubscriberActionRequest("extend", 30, null));

		verify(paddle, never()).postponeNextBill(any(), any());
		assertTrue(outcome.message().contains("Access extended by 30 days. New end date: 31 Jan 2099."));
	}

	@Test
	void extendMessageUsesBangkokDateWhenInstantCrossesMidnight() {
		// 2099-01-31T17:30:00Z is 2099-02-01 00:30 in Asia/Bangkok, so the
		// formatted date must be 1 Feb 2099, not 31 Jan 2099.
		RelaySubscription free = givenBuyerWith(null);
		free.setPaymentProvider("FREE");
		free.setCurrentPeriodEnd(Instant.parse("2099-01-01T17:30:00Z"));

		var outcome = service.apply(1L, new RelayAdminSubscriberActionRequest("extend", 30, null));

		assertTrue(outcome.message().contains("New end date: 1 Feb 2099."));
	}

	@Test
	void refundTakesTheLatestChargeAndStopsRenewal() {
		givenBuyerWith("txn_01h");
		when(paddle.subscriptionIdFor("txn_01h")).thenReturn("sub_01abc");
		when(paddle.latestTransactionId("sub_01abc")).thenReturn("txn_02renewal");
		when(paddle.refundTransaction("txn_02renewal")).thenReturn(pendingRefund("adj_2"));

		var outcome = service.apply(1L, new RelayAdminSubscriberActionRequest("refund", null, null));

		verify(paddle).cancelSubscription("sub_01abc");
		verify(paddle).refundTransaction("txn_02renewal");
		assertTrue(outcome.message().contains("adj_2"));
	}

	@Test
	void amountFetchedFromPaddleIsKeptOnTheSubscription() {
		RelaySubscription paid = givenBuyerWith("txn_01h");
		when(paddle.transactionAmountUsd("txn_01h")).thenReturn(new BigDecimal("105.93"));

		var detail = service.detail(1L);

		assertEquals("105.93", detail.current().amountUsd());
		assertEquals(new BigDecimal("105.93"), paid.getAmountUsd());
	}

	@Test
	void aPurchaseStoredTwiceIsCountedAndRefundedOnce() {
		RelaySubscription bySubscription = givenBuyerWith("sub_01abc");
		RelaySubscription byTransaction = subscription(bySubscription.getUser(), "txn_01h", RelaySubscriptionPlan.SIX_MONTHS);
		when(subscriptions.findFirstByStripeSubscriptionId("txn_01h")).thenReturn(Optional.of(byTransaction));
		when(paddle.latestTransactionId("sub_01abc")).thenReturn("txn_01h");
		when(paddle.transactionAmountUsd("txn_01h")).thenReturn(new BigDecimal("105.93"));
		when(paddle.refundTransaction("txn_01h")).thenReturn(pendingRefund("adj_3"));

		assertEquals("105.93", service.detail(1L).current().amountUsd());
		assertNull(bySubscription.getAmountUsd());

		service.apply(1L, new RelayAdminSubscriberActionRequest("refund", null, null));

		assertNull(byTransaction.getRefundedAt());
		assertTrue(byTransaction.getRefundRequestedAt() != null);
	}

	@Test
	void cancelStopsEarlierPaddleSubscriptionsToo() {
		RelaySubscription latest = givenBuyerWith("sub_01new");
		RelaySubscription older = subscription(latest.getUser(), "sub_01old", RelaySubscriptionPlan.YEARLY);
		older.setStatus(RelaySubscriptionStatus.CANCELED);
		when(subscriptions.findByUserIdOrderByCreatedAtDesc(1L)).thenReturn(List.of(latest, older));

		var outcome = service.apply(1L, new RelayAdminSubscriberActionRequest("cancel", null, null));

		verify(paddle).cancelSubscriptionAtPeriodEnd("sub_01new");
		verify(paddle).cancelSubscriptionAtPeriodEnd("sub_01old");
		verify(paddle, never()).cancelSubscription(anyString());
		assertTrue(outcome.message().contains("2 Paddle subscriptions"));
		assertEquals(RelaySubscriptionStatus.ACTIVE, latest.getStatus());
		assertTrue(latest.isCancelAtPeriodEnd());
		assertEquals(RelaySubscriptionStatus.CANCELED, older.getStatus());
	}

	@Test
	void cancelNowRefundCancelsImmediatelyAndRefunds() {
		givenBuyerWith("sub_01abc");
		when(paddle.latestTransactionId("sub_01abc")).thenReturn("txn_02renewal");
		when(paddle.refundTransaction("txn_02renewal")).thenReturn(pendingRefund("adj_9"));

		var outcome = service.apply(1L, new RelayAdminSubscriberActionRequest("cancel_now_refund", null, null));

		verify(paddle).cancelSubscription("sub_01abc");
		verify(paddle).refundTransaction("txn_02renewal");
		verify(paddle, never()).cancelSubscriptionAtPeriodEnd(anyString());
		assertTrue(outcome.message().contains("adj_9"));
		assertEquals("CANCELED", outcome.detail().current().status());
		assertNull(outcome.detail().current().refundedAt());
		assertTrue(outcome.detail().current().refundRequestedAt() != null);
	}

	@Test
	void aRefundStillPendingOnPaddleIsShownAsRequested() {
		RelaySubscription paid = givenBuyerWith("txn_01h");
		paid.setPaymentProvider("PADDLE");
		paid.setRefundedAt(Instant.parse("2026-12-17T00:00:00Z"));
		when(paddle.latestRefund("txn_01h")).thenReturn(
				new PaddleAdjustment("adj_9", "refund", "pending_approval", "full", "txn_01h", null));

		var detail = service.detail(1L);

		assertNull(detail.current().refundedAt());
		assertEquals("2026-12-17T00:00:00Z", detail.current().refundRequestedAt());
		assertNull(paid.getRefundedAt());
		assertEquals("adj_9", paid.getRefundAdjustmentId());
	}

	@Test
	void openingTheSubscriberMarksAnApprovedAdjustmentRefunded() {
		RelaySubscription paid = givenBuyerWith("txn_01h");
		paid.setPaymentProvider("PADDLE");
		paid.setRefundRequestedAt(Instant.parse("2026-12-17T00:00:00Z"));
		paid.setRefundAdjustmentId("adj_9");
		when(paddle.getAdjustment("adj_9")).thenReturn(
				new PaddleAdjustment("adj_9", "refund", "approved", "full", "txn_01h", null));

		var detail = service.detail(1L);

		assertTrue(detail.current().refundedAt() != null);
		assertEquals("2026-12-17T00:00:00Z", detail.current().refundRequestedAt());
	}

	@Test
	void requestingAgainDoesNotCreateASecondPaddleRefund() {
		RelaySubscription paid = givenBuyerWith("txn_01h");
		paid.setPaymentProvider("PADDLE");
		paid.setRefundedAt(Instant.parse("2026-12-17T00:00:00Z"));
		when(paddle.latestRefund("txn_01h")).thenReturn(
				new PaddleAdjustment("adj_9", "refund", "pending_approval", "full", "txn_01h", null));

		var outcome = service.apply(1L, new RelayAdminSubscriberActionRequest("refund", null, null));

		verify(paddle, never()).refundTransaction(anyString());
		assertTrue(outcome.message().contains("already requested"));
		assertNull(outcome.detail().current().refundedAt());
		assertEquals("2026-12-17T00:00:00Z", outcome.detail().current().refundRequestedAt());
	}

	@Test
	void blockEndsAPlanThatHasNoPaddleSubscription() {
		RelaySubscription free = givenBuyerWith(null);

		service.apply(1L, new RelayAdminSubscriberActionRequest("block", null, null));

		assertEquals(RelaySubscriptionStatus.CANCELED, free.getStatus());
		assertTrue(free.getUser().isBlocked());
	}

	private static PaddleAdjustment pendingRefund(String id) {
		return new PaddleAdjustment(id, "refund", "pending_approval", "full", null, null);
	}

	private RelaySubscription givenBuyerWith(String reference) {
		RelayUser buyer = user(1L, "Buyer", "buyer@example.com");
		RelaySubscription paid = subscription(buyer, reference, RelaySubscriptionPlan.SIX_MONTHS);
		when(users.findById(1L)).thenReturn(Optional.of(buyer));
		when(subscriptions.findFirstByUserIdOrderByCreatedAtDesc(1L)).thenReturn(Optional.of(paid));
		when(subscriptions.findByUserIdOrderByCreatedAtDesc(1L)).thenReturn(List.of(paid));
		return paid;
	}

	private static RelayUser user(Long id, String name, String email) {
		RelayUser user = new RelayUser();
		user.setId(id);
		user.setName(name);
		user.setEmail(email);
		return user;
	}

	private static RelaySubscription subscription(RelayUser user, String reference, RelaySubscriptionPlan plan) {
		RelaySubscription sub = new RelaySubscription();
		sub.setId(10L);
		sub.setUser(user);
		sub.setPlan(plan);
		sub.setStatus(RelaySubscriptionStatus.ACTIVE);
		sub.setStripeSubscriptionId(reference);
		return sub;
	}
}
