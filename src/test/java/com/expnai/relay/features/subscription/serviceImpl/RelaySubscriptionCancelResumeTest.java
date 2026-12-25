package com.expnai.relay.features.subscription.serviceImpl;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import com.expnai.relay.common.exception.BusinessRuleException;
import com.expnai.relay.domain.entity.RelaySubscription;
import com.expnai.relay.domain.entity.RelayUser;
import com.expnai.relay.domain.enums.RelaySubscriptionPlan;
import com.expnai.relay.domain.enums.RelaySubscriptionStatus;
import com.expnai.relay.domain.repository.RelaySubscriptionRepository;
import com.expnai.relay.domain.repository.RelayUserRepository;
import com.expnai.relay.features.auth.security.RelayUserPrincipal;
import com.expnai.relay.features.subscription.mapper.RelaySubscriptionMapper;
import com.expnai.relay.features.subscription.payment.RelayPaddleCheckoutService;
import com.expnai.relay.features.subscription.payment.RelayPaymentProviderFactory;
import com.expnai.relay.features.subscription.service.RelayStripeCardCheckoutService;

class RelaySubscriptionCancelResumeTest {

	private RelaySubscriptionRepository subscriptions;
	private RelayPaddleCheckoutService paddle;
	private RelaySubscriptionServiceImpl service;

	@BeforeEach
	void setUp() {
		subscriptions = mock(RelaySubscriptionRepository.class);
		paddle = mock(RelayPaddleCheckoutService.class);
		RelayUser user = new RelayUser();
		user.setId(1L);
		user.setEmail("buyer@example.com");
		SecurityContextHolder.getContext().setAuthentication(
				new UsernamePasswordAuthenticationToken(new RelayUserPrincipal(user), null, List.of()));
		service = new RelaySubscriptionServiceImpl(
				subscriptions, mock(RelayUserRepository.class), new RelaySubscriptionMapper(),
				mock(RelayStripeCardCheckoutService.class), paddle, mock(RelayPaymentProviderFactory.class));
	}

	@AfterEach
	void tearDown() {
		SecurityContextHolder.clearContext();
	}

	private void stubCurrent(RelaySubscription current, List<RelaySubscription> history) {
		when(subscriptions.findFirstByUserIdAndStatusInOrderByCreatedAtDesc(eq(1L), anyList()))
				.thenReturn(Optional.of(current));
		when(subscriptions.findByUserIdOrderByCreatedAtDesc(1L)).thenReturn(history);
		when(subscriptions.save(any())).thenAnswer(inv -> inv.getArgument(0));
	}

	@Test
	void cancelAtPeriodEndTellsPaddleAndSetsFlag() {
		RelaySubscription current = paddleSub("sub_01new");
		stubCurrent(current, List.of(current));

		service.cancelAtPeriodEnd();

		verify(paddle).cancelSubscriptionAtPeriodEnd("sub_01new");
		assertTrue(current.isCancelAtPeriodEnd());
		verify(subscriptions).save(current);
	}

	@Test
	void cancelAtPeriodEndAlsoSchedulesOlderPaddlePlans() {
		RelaySubscription current = paddleSub("sub_01new");
		RelaySubscription older = paddleSub("sub_01old");
		stubCurrent(current, List.of(current, older));

		service.cancelAtPeriodEnd();

		verify(paddle).cancelSubscriptionAtPeriodEnd("sub_01new");
		verify(paddle).cancelSubscriptionAtPeriodEnd("sub_01old");
		assertTrue(current.isCancelAtPeriodEnd());
	}

	@Test
	void cancelAtPeriodEndResolvesPaddleIdFromTransactionReference() {
		RelaySubscription current = paddleSub("txn_01h");
		stubCurrent(current, List.of(current));
		when(paddle.subscriptionIdFor("txn_01h")).thenReturn("sub_01abc");

		service.cancelAtPeriodEnd();

		verify(paddle).cancelSubscriptionAtPeriodEnd("sub_01abc");
	}

	@Test
	void cancelAtPeriodEndMakesNoPaddleCallForNonPaddlePlan() {
		RelaySubscription current = stripeSub("sub_stripe_1");
		stubCurrent(current, List.of(current));

		service.cancelAtPeriodEnd();

		verify(paddle, never()).cancelSubscriptionAtPeriodEnd(any());
		assertTrue(current.isCancelAtPeriodEnd());
		verify(subscriptions).save(current);
	}

	@Test
	void cancelAtPeriodEndLeavesDbUnchangedWhenPaddleFails() {
		RelaySubscription current = paddleSub("sub_01new");
		stubCurrent(current, List.of(current));
		doThrow(new BusinessRuleException("Paddle down")).when(paddle).cancelSubscriptionAtPeriodEnd("sub_01new");

		assertThrows(BusinessRuleException.class, () -> service.cancelAtPeriodEnd());

		assertFalse(current.isCancelAtPeriodEnd());
		verify(subscriptions, never()).save(any());
	}

	@Test
	void resumeTellsPaddleForCurrentIdOnly() {
		RelaySubscription current = paddleSub("sub_01new");
		current.setCancelAtPeriodEnd(true);
		RelaySubscription older = paddleSub("sub_01old");
		older.setCancelAtPeriodEnd(true);
		stubCurrent(current, List.of(current, older));

		service.resume();

		verify(paddle).resumeScheduledCancellation("sub_01new");
		verify(paddle, never()).resumeScheduledCancellation("sub_01old");
		assertFalse(current.isCancelAtPeriodEnd());
		verify(subscriptions).save(current);
	}

	@Test
	void resumeLeavesFlagWhenPaddleFails() {
		RelaySubscription current = paddleSub("sub_01new");
		current.setCancelAtPeriodEnd(true);
		stubCurrent(current, List.of(current));
		doThrow(new BusinessRuleException("Paddle down")).when(paddle).resumeScheduledCancellation("sub_01new");

		assertThrows(BusinessRuleException.class, () -> service.resume());

		assertTrue(current.isCancelAtPeriodEnd());
		verify(subscriptions, never()).save(any());
	}

	@Test
	void resumeWorksForNonPaddlePlanWithoutPaddleCall() {
		RelaySubscription current = stripeSub("sub_stripe_1");
		current.setCancelAtPeriodEnd(true);
		stubCurrent(current, List.of(current));

		service.resume();

		verify(paddle, never()).resumeScheduledCancellation(any());
		assertFalse(current.isCancelAtPeriodEnd());
		verify(subscriptions).save(current);
	}

	private static RelaySubscription paddleSub(String reference) {
		RelaySubscription sub = new RelaySubscription();
		sub.setId(10L);
		sub.setPlan(RelaySubscriptionPlan.SIX_MONTHS);
		sub.setStatus(RelaySubscriptionStatus.ACTIVE);
		sub.setPaymentProvider("PADDLE");
		sub.setPaymentReference(reference);
		return sub;
	}

	private static RelaySubscription stripeSub(String reference) {
		RelaySubscription sub = new RelaySubscription();
		sub.setId(10L);
		sub.setPlan(RelaySubscriptionPlan.SIX_MONTHS);
		sub.setStatus(RelaySubscriptionStatus.ACTIVE);
		sub.setPaymentProvider("STRIPE");
		sub.setPaymentReference(reference);
		return sub;
	}
}

