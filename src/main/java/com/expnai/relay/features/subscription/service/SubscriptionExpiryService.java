package com.expnai.relay.features.subscription.service;

import java.time.Clock;
import java.time.Instant;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import com.expnai.relay.domain.entity.RelaySubscription;
import com.expnai.relay.domain.enums.RelaySubscriptionStatus;
import com.expnai.relay.domain.repository.RelaySubscriptionRepository;
import com.expnai.relay.features.subscription.payment.RelayPaddleCheckoutService;
import com.expnai.relay.features.subscription.payment.RelayPaddleCheckoutService.PaddleSubscription;
import com.expnai.relay.features.subscription.payment.RelayPaddleSubscriptionResolver;

import lombok.RequiredArgsConstructor;

/** Expires plans whose period has ended, extending them first when Paddle shows a later renewal. */
@Service
@RequiredArgsConstructor
public class SubscriptionExpiryService {

	private static final Logger log = LoggerFactory.getLogger(SubscriptionExpiryService.class);
	private static final List<RelaySubscriptionStatus> EXPIRABLE = List.of(
			RelaySubscriptionStatus.ACTIVE, RelaySubscriptionStatus.TRIALING);

	private final RelaySubscriptionRepository subscriptions;
	private final RelayPaddleCheckoutService paddle;
	private final TransactionTemplate transactions;
	private final Clock clock;

	@Autowired
	public SubscriptionExpiryService(
			RelaySubscriptionRepository subscriptions,
			RelayPaddleCheckoutService paddle,
			TransactionTemplate transactions) {
		this(subscriptions, paddle, transactions, Clock.systemUTC());
	}

	public void expireDue() {
		Instant now = Instant.now(clock);
		List<Long> ids;
		try {
			ids = transactions.execute(status -> subscriptions
					.findByStatusInAndCurrentPeriodEndBefore(EXPIRABLE, now).stream()
					.map(RelaySubscription::getId).toList());
		}
		catch (RuntimeException ex) {
			log.warn("Could not load plans to expire: {}", ex.getMessage());
			return;
		}
		if (ids == null) {
			return;
		}
		for (Long id : ids) {
			try {
				expireOne(id, now);
			}
			catch (RuntimeException ex) {
				log.warn("Could not expire subscription {}: {}", id, ex.getMessage());
			}
		}
	}

	private void expireOne(Long id, Instant now) {
		RelaySubscription sub = transactions.execute(status -> subscriptions.findById(id).orElse(null));
		if (sub == null || !EXPIRABLE.contains(sub.getStatus()) || sub.getCurrentPeriodEnd() == null
				|| !sub.getCurrentPeriodEnd().isBefore(now)) {
			return;
		}
		if (isPaddle(sub) && !sub.isCancelAtPeriodEnd()) {
			String subscriptionId;
			try {
				subscriptionId = RelayPaddleSubscriptionResolver.paddleSubscriptionId(
						paddle, RelayPaddleSubscriptionResolver.paymentReference(sub));
			}
			catch (RuntimeException ex) {
				log.warn("Paddle unreachable for subscription {}: {}", id, ex.getMessage());
				return;
			}
			if (subscriptionId != null) {
				PaddleSubscription remote;
				try {
					remote = paddle.getSubscription(subscriptionId);
				}
				catch (RuntimeException ex) {
					log.warn("Paddle unreachable for subscription {}: {}", id, ex.getMessage());
					return;
				}
				if (remote == null) {
					log.warn("Paddle unreachable for subscription {}: no subscription returned", id);
					return;
				}
				if (remote.isActive() && remote.paidUntil() != null
						&& remote.paidUntil().isAfter(sub.getCurrentPeriodEnd())) {
					transactions.executeWithoutResult(status -> {
						RelaySubscription fresh = subscriptions.findById(id).orElse(null);
						if (fresh != null && EXPIRABLE.contains(fresh.getStatus())
								&& fresh.getCurrentPeriodEnd() != null
								&& fresh.getCurrentPeriodEnd().isBefore(remote.paidUntil())) {
							fresh.setCurrentPeriodEnd(remote.paidUntil());
							subscriptions.save(fresh);
						}
					});
					return;
				}
				if (remote.isActive() && remote.paidUntil() == null) {
					log.warn("Paddle subscription {} has no readable paid-until date; leaving subscription {} unchanged",
							subscriptionId, id);
					return;
				}
			}
		}
		if (SubscriptionAccessService.givesAccess(sub, now)) {
			return;
		}
		transactions.executeWithoutResult(status -> {
			RelaySubscription fresh = subscriptions.findById(id).orElse(null);
			if (fresh != null && EXPIRABLE.contains(fresh.getStatus())
					&& !SubscriptionAccessService.givesAccess(fresh, Instant.now(clock))) {
				fresh.setStatus(RelaySubscriptionStatus.EXPIRED);
				subscriptions.save(fresh);
			}
		});
	}

	private static boolean isPaddle(RelaySubscription sub) {
		return "PADDLE".equals(RelayPaddleSubscriptionResolver.paymentProvider(
				sub, RelayPaddleSubscriptionResolver.paymentReference(sub)));
	}
}
