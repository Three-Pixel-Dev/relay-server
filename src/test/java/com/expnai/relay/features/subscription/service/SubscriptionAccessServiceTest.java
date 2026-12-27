package com.expnai.relay.features.subscription.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.expnai.relay.common.exception.SubscriptionRequiredException;
import com.expnai.relay.domain.entity.RelaySubscription;
import com.expnai.relay.domain.enums.RelaySubscriptionStatus;
import com.expnai.relay.domain.repository.RelaySubscriptionRepository;

class SubscriptionAccessServiceTest {

	private static final Instant NOW = Instant.parse("2026-12-27T12:00:00Z");

	private final RelaySubscriptionRepository subscriptions = mock(RelaySubscriptionRepository.class);
	private final SubscriptionAccessService service = new SubscriptionAccessService(subscriptions);

	private static RelaySubscription sub(RelaySubscriptionStatus status, Instant end) {
		RelaySubscription sub = new RelaySubscription();
		sub.setStatus(status);
		sub.setCurrentPeriodEnd(end);
		return sub;
	}

	private void given(List<RelaySubscription> rows) {
		when(subscriptions.findByUserIdOrderByCreatedAtDesc(7L)).thenReturn(rows);
	}

	@Test
	void activePlanGivesAccess() {
		given(List.of(sub(RelaySubscriptionStatus.ACTIVE, NOW.plus(Duration.ofDays(30)))));
		assertTrue(service.activePlan(7L, NOW).isPresent());
		assertTrue(service.hasActivePlan(7L));
	}

	@Test
	void endedWithinGraceGivesAccess() {
		given(List.of(sub(RelaySubscriptionStatus.ACTIVE, NOW.minus(Duration.ofHours(12)))));
		assertTrue(service.activePlan(7L, NOW).isPresent());
	}

	@Test
	void endedAfterGraceDoesNotGiveAccess() {
		given(List.of(sub(RelaySubscriptionStatus.ACTIVE, NOW.minus(Duration.ofDays(4)))));
		assertFalse(service.activePlan(7L, NOW).isPresent());
	}

	@Test
	void cancelledAtPeriodEndJustAfterEndDoesNotGiveAccess() {
		RelaySubscription sub = sub(RelaySubscriptionStatus.ACTIVE, NOW.minus(Duration.ofHours(1)));
		sub.setCancelAtPeriodEnd(true);
		given(List.of(sub));
		assertFalse(service.activePlan(7L, NOW).isPresent());
	}

	@Test
	void refundedDoesNotGiveAccess() {
		RelaySubscription sub = sub(RelaySubscriptionStatus.ACTIVE, NOW.plus(Duration.ofDays(30)));
		sub.setRefundedAt(NOW.minus(Duration.ofDays(1)));
		given(List.of(sub));
		assertFalse(service.activePlan(7L, NOW).isPresent());
	}

	@Test
	void nullEndGivesAccess() {
		given(List.of(sub(RelaySubscriptionStatus.TRIALING, null)));
		assertTrue(service.activePlan(7L, NOW).isPresent());
	}

	@Test
	void newestEndedButOlderValidGivesAccess() {
		given(List.of(
				sub(RelaySubscriptionStatus.ACTIVE, NOW.minus(Duration.ofDays(10))),
				sub(RelaySubscriptionStatus.ACTIVE, NOW.plus(Duration.ofDays(30)))));
		assertTrue(service.activePlan(7L, NOW).isPresent());
	}

	@Test
	void noRowsGivesNoAccess() {
		given(List.of());
		assertFalse(service.activePlan(7L, NOW).isPresent());
		assertThrows(SubscriptionRequiredException.class,
				() -> service.requireActivePlan(7L, "Choose a plan to continue."));
	}

	@Test
	void requireActivePlanPassesWithAPlan() {
		given(List.of(sub(RelaySubscriptionStatus.ACTIVE, NOW.plus(Duration.ofDays(30)))));
		service.requireActivePlan(7L, "Choose a plan to continue.");
	}

	@Test
	void pastDueDoesNotGiveAccess() {
		given(List.of(sub(RelaySubscriptionStatus.PAST_DUE, NOW.plus(Duration.ofDays(30)))));
		assertFalse(service.activePlan(7L, NOW).isPresent());
	}
}
