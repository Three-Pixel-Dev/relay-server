package com.expnai.relay.features.subscription.service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import com.expnai.relay.common.exception.SubscriptionRequiredException;
import com.expnai.relay.domain.entity.RelaySubscription;
import com.expnai.relay.domain.enums.RelaySubscriptionStatus;
import com.expnai.relay.domain.repository.RelaySubscriptionRepository;

import lombok.RequiredArgsConstructor;

/** The one rule for whether a user has a plan that still gives access. */
@Service
@RequiredArgsConstructor
public class SubscriptionAccessService {

	public static final Duration GRACE_PERIOD = Duration.ofDays(3);

	private final RelaySubscriptionRepository subscriptions;
	private final Clock clock;

	@Autowired
	public SubscriptionAccessService(RelaySubscriptionRepository subscriptions) {
		this(subscriptions, Clock.systemUTC());
	}

	public Optional<RelaySubscription> activePlan(Long userId) {
		return activePlan(userId, Instant.now(clock));
	}

	Optional<RelaySubscription> activePlan(Long userId, Instant now) {
		for (RelaySubscription sub : subscriptions.findByUserIdOrderByCreatedAtDesc(userId)) {
			if (givesAccess(sub, now)) {
				return Optional.of(sub);
			}
		}
		return Optional.empty();
	}

	public boolean hasActivePlan(Long userId) {
		return activePlan(userId).isPresent();
	}

	public void requireActivePlan(Long userId, String message) {
		if (!hasActivePlan(userId)) {
			throw new SubscriptionRequiredException(message);
		}
	}

	static boolean givesAccess(RelaySubscription sub, Instant now) {
		if (sub == null || sub.getStatus() == null) {
			return false;
		}
		if (sub.getStatus() != RelaySubscriptionStatus.ACTIVE
				&& sub.getStatus() != RelaySubscriptionStatus.TRIALING) {
			return false;
		}
		if (sub.getRefundedAt() != null) {
			return false;
		}
		Instant end = sub.getCurrentPeriodEnd();
		if (end == null) {
			return true;
		}
		if (now.isBefore(end)) {
			return true;
		}
		// A renewal webhook can land late; keep access briefly unless the plan was set to cancel.
		return !sub.isCancelAtPeriodEnd() && now.isBefore(end.plus(GRACE_PERIOD));
	}
}
