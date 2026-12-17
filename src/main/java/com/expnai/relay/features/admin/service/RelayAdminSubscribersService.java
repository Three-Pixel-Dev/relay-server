package com.expnai.relay.features.admin.service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import com.expnai.relay.common.exception.BusinessRuleException;
import com.expnai.relay.common.exception.ResourceNotFoundException;
import com.expnai.relay.domain.entity.RelaySubscription;
import com.expnai.relay.domain.entity.RelayUser;
import com.expnai.relay.domain.enums.RelaySubscriptionPlan;
import com.expnai.relay.domain.enums.RelaySubscriptionStatus;
import com.expnai.relay.domain.repository.RelaySubscriptionRepository;
import com.expnai.relay.domain.repository.RelayUserRepository;
import com.expnai.relay.features.admin.dto.RelayAdminSubscriberActionRequest;
import com.expnai.relay.features.admin.dto.RelayAdminSubscriberDetailResponse;
import com.expnai.relay.features.admin.dto.RelayAdminSubscriberRow;
import com.expnai.relay.features.admin.dto.RelayAdminSubscribersResponse;
import com.expnai.relay.features.admin.dto.RelayAdminSubscribersResponse.Summary;
import com.expnai.relay.features.admin.dto.RelayAdminSubscriptionHistoryItem;
import com.expnai.relay.features.subscription.payment.RelayPaddleCheckoutService;

@Service
public class RelayAdminSubscribersService {

	private static final int MAX_PAGE_SIZE = 100;
	private static final int MAX_EXTEND_DAYS = 3650;

	private final RelaySubscriptionRepository subscriptionRepository;
	private final RelayUserRepository userRepository;
	private final RelayPaddleCheckoutService paddleCheckoutService;

	public RelayAdminSubscribersService(
			RelaySubscriptionRepository subscriptionRepository,
			RelayUserRepository userRepository,
			RelayPaddleCheckoutService paddleCheckoutService) {
		this.subscriptionRepository = subscriptionRepository;
		this.userRepository = userRepository;
		this.paddleCheckoutService = paddleCheckoutService;
	}

	@Transactional
	public RelayAdminSubscribersResponse list(String q, String statusRaw, String planRaw, int page, int size) {
		int safePage = Math.max(0, page);
		int safeSize = size <= 0 ? 25 : Math.min(size, MAX_PAGE_SIZE);
		String query = StringUtils.hasText(q) ? q.trim() : null;
		boolean noPlan = isNoPlan(statusRaw);
		RelaySubscriptionStatus status = noPlan ? null : parseStatus(statusRaw);
		RelaySubscriptionPlan plan = parsePlan(planRaw);
		String mode = noPlan ? "NONE" : (status != null || plan != null ? "MATCH" : "ALL");
		if (noPlan && plan != null) {
			return new RelayAdminSubscribersResponse(List.of(), 0, safePage, safeSize, 0, summary());
		}

		Page<RelayUser> result = userRepository.searchAdmin(
				query,
				mode,
				status,
				plan,
				PageRequest.of(safePage, safeSize, Sort.by(Sort.Direction.DESC, "createdAt")));

		List<Long> userIds = result.getContent().stream().map(RelayUser::getId).toList();
		Map<Long, RelaySubscription> latest = latestByUser(userIds);
		Map<Long, Integer> counts = subscriptionCounts(userIds);

		return new RelayAdminSubscribersResponse(
				result.getContent().stream()
						.map(user -> toUserRow(
								user,
								latest.get(user.getId()),
								counts.getOrDefault(user.getId(), 0)))
						.toList(),
				result.getTotalElements(),
				result.getNumber(),
				result.getSize(),
				result.getTotalPages(),
				summary());
	}

	@Transactional
	public RelayAdminSubscriberDetailResponse detail(Long userId) {
		RelayUser user = requireUser(userId);
		List<RelaySubscription> history = subscriptionRepository.findByUserIdOrderByCreatedAtDesc(userId);
		return toDetail(user, history);
	}

	/** Asks Paddle what older payments actually charged, so the revenue total includes them. */
	@Transactional
	public void fillMissingPaddleAmounts() {
		for (RelaySubscription sub : subscriptionRepository.findTop50ByAmountUsdIsNullOrderByCreatedAtDesc()) {
			String reference = paymentReference(sub);
			// Only transaction ids can be saved without counting a payment twice.
			if (reference != null && reference.startsWith("txn_")) {
				actualPaid(sub, paymentProvider(sub, reference), reference);
			}
		}
	}

	@Transactional
	public ActionOutcome apply(Long userId, RelayAdminSubscriberActionRequest request) {
		if (request == null || !StringUtils.hasText(request.action())) {
			throw new BusinessRuleException("Action is required.");
		}
		String action = request.action().trim().toLowerCase(Locale.ROOT).replace('-', '_');
		RelayUser user = requireUser(userId);
		String message = switch (action) {
			case "cancel", "cancel_at_period_end" -> cancelAtPeriodEnd(user);
			case "cancel_now_refund" -> refund(user);
			case "extend" -> extend(user, request.days());
			case "refund" -> refund(user);
			case "block" -> block(user, true);
			case "unblock" -> block(user, false);
			case "free_access", "free" -> freeAccess(user, request.plan());
			default -> throw new BusinessRuleException(
					"Action must be one of: cancel, cancel_now_refund, extend, refund, block, unblock, free_access.");
		};
		List<RelaySubscription> history = subscriptionRepository.findByUserIdOrderByCreatedAtDesc(userId);
		return new ActionOutcome(message, toDetail(user, history));
	}

	public record ActionOutcome(String message, RelayAdminSubscriberDetailResponse detail) {
	}

	/**
	 * Default admin cancel. Access stays on until the current period ends, and nothing is refunded.
	 */
	private String cancelAtPeriodEnd(RelayUser user) {
		List<RelaySubscription> history = subscriptionRepository.findByUserIdOrderByCreatedAtDesc(user.getId());
		if (history.isEmpty()) {
			throw new BusinessRuleException("This user has no subscription to cancel.");
		}
		// Ask Paddle even when RelayGuy says canceled: an older subscription may still be set to renew.
		int scheduled = scheduleCancelAtPeriodEndOnPaddle(history);
		int marked = markCancelAtPeriodEnd(history);
		if (scheduled == 0 && marked == 0) {
			return "Subscription is already set to cancel at period end.";
		}
		return "Subscription stays active until the current period ends. No refund."
				+ paddlePeriodEndNote(scheduled);
	}

	/**
	 * Buying a new plan ends the old one only in RelayGuy, so earlier Paddle subscriptions can
	 * still be set to renew. Schedules each one to stop at its period end and returns how many.
	 */
	private int scheduleCancelAtPeriodEndOnPaddle(List<RelaySubscription> history) {
		int scheduled = 0;
		for (String subscriptionId : paddleSubscriptionIds(history)) {
			if (!paddleCheckoutService.isSubscriptionCanceled(subscriptionId)) {
				paddleCheckoutService.cancelSubscriptionAtPeriodEnd(subscriptionId);
				scheduled++;
			}
		}
		return scheduled;
	}

	/** Keeps every plan that still gives access, and flags it to stop when the period ends. */
	private int markCancelAtPeriodEnd(List<RelaySubscription> history) {
		int marked = 0;
		for (RelaySubscription sub : history) {
			if (sub.getStatus() == RelaySubscriptionStatus.CANCELED || sub.getStatus() == RelaySubscriptionStatus.EXPIRED) {
				continue;
			}
			if (sub.isCancelAtPeriodEnd()) {
				continue;
			}
			sub.setCancelAtPeriodEnd(true);
			subscriptionRepository.save(sub);
			marked++;
		}
		return marked;
	}

	private static String paddlePeriodEndNote(int scheduled) {
		if (scheduled == 0) {
			return "";
		}
		return scheduled == 1
				? " Paddle will cancel at the end of the billing period."
				: " " + scheduled + " Paddle subscriptions will cancel at the end of the billing period.";
	}

	/**
	 * Buying a new plan ends the old one only in RelayGuy, so earlier Paddle subscriptions can
	 * still be billing. Stops every one of them and returns how many.
	 */
	private int cancelAllOnPaddle(List<RelaySubscription> history) {
		int stopped = 0;
		for (String subscriptionId : paddleSubscriptionIds(history)) {
			if (!paddleCheckoutService.isSubscriptionCanceled(subscriptionId)) {
				paddleCheckoutService.cancelSubscription(subscriptionId);
				stopped++;
			}
		}
		return stopped;
	}

	private Set<String> paddleSubscriptionIds(List<RelaySubscription> history) {
		Set<String> subscriptionIds = new LinkedHashSet<>();
		for (RelaySubscription sub : history) {
			String reference = paymentReference(sub);
			if ("PADDLE".equals(paymentProvider(sub, reference))) {
				String subscriptionId = paddleSubscriptionId(reference);
				if (subscriptionId != null) {
					subscriptionIds.add(subscriptionId);
				}
			}
		}
		return subscriptionIds;
	}

	/** Ends any plan that still gives access in RelayGuy and returns how many. */
	private int endPlans(List<RelaySubscription> history) {
		int ended = 0;
		for (RelaySubscription sub : history) {
			if (sub.getStatus() == RelaySubscriptionStatus.CANCELED || sub.getStatus() == RelaySubscriptionStatus.EXPIRED) {
				continue;
			}
			sub.setStatus(RelaySubscriptionStatus.CANCELED);
			sub.setCanceledAt(Instant.now());
			sub.setCancelAtPeriodEnd(false);
			subscriptionRepository.save(sub);
			ended++;
		}
		return ended;
	}

	private static String paddleCanceledNote(int stopped) {
		if (stopped == 0) {
			return "";
		}
		return stopped == 1
				? " Paddle subscription canceled immediately."
				: " " + stopped + " Paddle subscriptions canceled immediately.";
	}

	private String extend(RelayUser user, Integer daysRaw) {
		int days = daysRaw == null || daysRaw <= 0 ? 30 : Math.min(daysRaw, MAX_EXTEND_DAYS);
		RelaySubscription latest = latest(user.getId());
		if (latest == null) {
			throw new BusinessRuleException("This user has no subscription to extend. Give free access first.");
		}
		Instant now = Instant.now();
		Instant base = latest.getCurrentPeriodEnd() != null && latest.getCurrentPeriodEnd().isAfter(now)
				? latest.getCurrentPeriodEnd()
				: now;
		Instant nextEnd = base.plus(days, ChronoUnit.DAYS);
		String paddleNote = extendOnPaddle(latest, nextEnd);
		latest.setCurrentPeriodEnd(nextEnd);
		latest.setStatus(RelaySubscriptionStatus.ACTIVE);
		latest.setCancelAtPeriodEnd(false);
		latest.setCanceledAt(null);
		subscriptionRepository.save(latest);
		return "Access extended by " + days + " days." + paddleNote;
	}

	private String refund(RelayUser user) {
		RelaySubscription latest = latest(user.getId());
		if (latest == null) {
			throw new BusinessRuleException("This user has no payment to refund.");
		}
		if (latest.getRefundedAt() != null) {
			return "This subscription is already marked refunded.";
		}
		String reference = paymentReference(latest);
		String provider = paymentProvider(latest, reference);
		String message = "Refund recorded in RelayGuy.";
		if ("PADDLE".equals(provider)) {
			String subscriptionId = paddleSubscriptionId(reference);
			// A renewed subscription's latest charge is newer than the stored reference.
			String transactionId = paddleTransactionId(subscriptionId != null ? subscriptionId : reference);
			if (!StringUtils.hasText(transactionId)) {
				throw new BusinessRuleException(
						"Paddle has no completed transaction to refund for " + reference + ".");
			}
			// Cancel first: if the refund then fails, running this again is safe.
			String cancelNote = cancelOnPaddle(latest);
			String adjustmentId = paddleCheckoutService.refundTransaction(transactionId);
			message = "Paddle refund created (" + adjustmentId + ")." + cancelNote;
			RelaySubscription twin = twin(latest, transactionId);
			if (twin != null) {
				// Otherwise revenue would still count the refunded money.
				twin.setRefundedAt(Instant.now());
				subscriptionRepository.save(twin);
			}
		}
		else if (StringUtils.hasText(reference)) {
			message = "Refund recorded in RelayGuy. Finish it with the payment provider using " + reference + ".";
		}
		Instant now = Instant.now();
		latest.setRefundedAt(now);
		latest.setStatus(RelaySubscriptionStatus.CANCELED);
		latest.setCanceledAt(now);
		latest.setCancelAtPeriodEnd(false);
		subscriptionRepository.save(latest);
		return message;
	}

	private String block(RelayUser user, boolean blocked) {
		String paddleNote = "";
		if (blocked) {
			List<RelaySubscription> history = subscriptionRepository.findByUserIdOrderByCreatedAtDesc(user.getId());
			paddleNote = paddleCanceledNote(cancelAllOnPaddle(history));
			endPlans(history);
		}
		user.setBlocked(blocked);
		user.setTokenVersion(user.getTokenVersion() + 1);
		userRepository.save(user);
		if (!blocked) {
			return "User unblocked.";
		}
		return "User blocked. Existing sessions are signed out." + paddleNote;
	}

	private String cancelOnPaddle(RelaySubscription sub) {
		String reference = paymentReference(sub);
		if (!"PADDLE".equals(paymentProvider(sub, reference))) {
			return "";
		}
		String subscriptionId = paddleSubscriptionId(reference);
		if (subscriptionId == null || paddleCheckoutService.isSubscriptionCanceled(subscriptionId)) {
			return "";
		}
		paddleCheckoutService.cancelSubscription(subscriptionId);
		return " Paddle subscription canceled immediately.";
	}

	private String extendOnPaddle(RelaySubscription sub, Instant nextEnd) {
		String reference = paymentReference(sub);
		if (!"PADDLE".equals(paymentProvider(sub, reference))) {
			return "";
		}
		String subscriptionId = paddleSubscriptionId(reference);
		if (subscriptionId == null) {
			return " RelayGuy access is longer. Paddle has no subscription for this payment, so there is no renewal date to move.";
		}
		if (paddleCheckoutService.isSubscriptionCanceled(subscriptionId)) {
			return " RelayGuy access is longer. The Paddle subscription is already canceled, so it will not bill again.";
		}
		Instant nextBill = nextEnd.truncatedTo(ChronoUnit.SECONDS);
		paddleCheckoutService.postponeNextBill(subscriptionId, nextBill);
		return " Paddle next bill moved to " + nextBill + ".";
	}

	/** Checkouts are stored by transaction id, so the subscription id comes from Paddle. */
	private String paddleSubscriptionId(String reference) {
		if (isPaddleSubscription(reference)) {
			return reference;
		}
		if (reference != null && reference.startsWith("txn_")) {
			return paddleCheckoutService.subscriptionIdFor(reference);
		}
		return null;
	}

	private String paddleTransactionId(String reference) {
		if (!StringUtils.hasText(reference)) {
			return null;
		}
		if (reference.startsWith("txn_")) {
			return reference;
		}
		if (isPaddleSubscription(reference)) {
			return paddleCheckoutService.latestTransactionId(reference);
		}
		return null;
	}

	private static boolean isPaddleSubscription(String reference) {
		return reference != null && reference.startsWith("sub_01");
	}

	private String freeAccess(RelayUser user, String planRaw) {
		RelaySubscriptionPlan plan = parsePlan(planRaw);
		if (plan == null) {
			plan = RelaySubscriptionPlan.SIX_MONTHS;
		}
		subscriptionRepository
				.findFirstByUserIdAndStatusInOrderByCreatedAtDesc(
						user.getId(),
						List.of(RelaySubscriptionStatus.ACTIVE, RelaySubscriptionStatus.TRIALING, RelaySubscriptionStatus.PAST_DUE))
				.ifPresent(existing -> {
					existing.setStatus(RelaySubscriptionStatus.CANCELED);
					existing.setCanceledAt(Instant.now());
					existing.setCancelAtPeriodEnd(false);
					subscriptionRepository.save(existing);
				});
		Instant now = Instant.now();
		long months = plan == RelaySubscriptionPlan.YEARLY ? 12L : 6L;
		RelaySubscription grant = new RelaySubscription();
		grant.setUser(user);
		grant.setPlan(plan);
		grant.setStatus(RelaySubscriptionStatus.ACTIVE);
		grant.setCurrentPeriodStart(now);
		grant.setCurrentPeriodEnd(now.atZone(ZoneOffset.UTC).plusMonths(months).toInstant());
		grant.setCancelAtPeriodEnd(false);
		grant.setAmountUsd(BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP));
		grant.setPaymentProvider("FREE");
		subscriptionRepository.save(grant);
		return "Free " + plan.getCode() + " access granted.";
	}

	private RelayAdminSubscriberDetailResponse toDetail(RelayUser user, List<RelaySubscription> history) {
		RelaySubscription latest = history.isEmpty() ? null : history.get(0);
		RelayAdminSubscriberRow current = toUserRow(user, latest, history.size());
		List<RelayAdminSubscriptionHistoryItem> items = history.stream().map(this::toHistoryItem).toList();
		return new RelayAdminSubscriberDetailResponse(
				user.getId(),
				user.getName() != null ? user.getName() : "",
				user.getEmail() != null ? user.getEmail() : "",
				StringUtils.hasText(user.getGoogleId()),
				instant(user.getCreatedAt()),
				current,
				items);
	}

	private Summary summary() {
		long total = userRepository.count();
		return new Summary(
				total,
				subscriptionRepository.countUsersByLatestStatus(RelaySubscriptionStatus.ACTIVE),
				subscriptionRepository.countUsersByLatestStatus(RelaySubscriptionStatus.TRIALING),
				subscriptionRepository.countUsersByLatestStatus(RelaySubscriptionStatus.PAST_DUE),
				subscriptionRepository.countUsersByLatestStatus(RelaySubscriptionStatus.CANCELED),
				subscriptionRepository.countUsersByLatestStatus(RelaySubscriptionStatus.EXPIRED),
				userRepository.countWithoutSubscription());
	}

	private Map<Long, RelaySubscription> latestByUser(List<Long> userIds) {
		Map<Long, RelaySubscription> out = new HashMap<>();
		if (userIds.isEmpty()) {
			return out;
		}
		for (RelaySubscription sub : subscriptionRepository.findLatestForUsers(userIds)) {
			if (sub.getUser() != null && sub.getUser().getId() != null) {
				out.put(sub.getUser().getId(), sub);
			}
		}
		return out;
	}

	private Map<Long, Integer> subscriptionCounts(List<Long> userIds) {
		Map<Long, Integer> out = new HashMap<>();
		if (userIds.isEmpty()) {
			return out;
		}
		for (Object[] row : subscriptionRepository.countGroupedByUserId(userIds)) {
			Long id = (Long) row[0];
			Number count = (Number) row[1];
			out.put(id, count.intValue());
		}
		return out;
	}

	private RelaySubscription latest(Long userId) {
		return subscriptionRepository.findFirstByUserIdOrderByCreatedAtDesc(userId).orElse(null);
	}

	private RelayUser requireUser(Long userId) {
		return userRepository.findById(userId)
				.orElseThrow(() -> new ResourceNotFoundException("User not found."));
	}

	private RelayAdminSubscriberRow toUserRow(RelayUser user, RelaySubscription latest, int subscriptionCount) {
		Money money = money(latest);
		return new RelayAdminSubscriberRow(
				user.getId(),
				user.getName() != null ? user.getName() : "",
				user.getEmail() != null ? user.getEmail() : "",
				StringUtils.hasText(user.getGoogleId()),
				instant(user.getCreatedAt()),
				user.isBlocked(),
				subscriptionCount,
				latest != null ? latest.getId() : null,
				latest != null && latest.getPlan() != null ? latest.getPlan().getCode() : "",
				latest != null && latest.getStatus() != null ? latest.getStatus().getCode() : "NONE",
				latest != null && latest.isCancelAtPeriodEnd(),
				instant(latest != null ? latest.getCurrentPeriodEnd() : null),
				instant(latest != null ? latest.getCanceledAt() : null),
				money.amount(),
				money.kind(),
				money.provider(),
				money.reference(),
				instant(latest != null ? latest.getRefundedAt() : null));
	}

	private RelayAdminSubscriptionHistoryItem toHistoryItem(RelaySubscription sub) {
		Money money = money(sub);
		return new RelayAdminSubscriptionHistoryItem(
				sub.getId(),
				sub.getPlan() != null ? sub.getPlan().getCode() : "",
				sub.getStatus() != null ? sub.getStatus().getCode() : "",
				sub.isCancelAtPeriodEnd(),
				instant(sub.getCurrentPeriodStart()),
				instant(sub.getCurrentPeriodEnd()),
				instant(sub.getCanceledAt()),
				instant(sub.getCreatedAt()),
				money.amount(),
				money.kind(),
				money.provider(),
				money.reference(),
				instant(sub.getRefundedAt()));
	}

	private Money money(RelaySubscription sub) {
		if (sub == null) {
			return new Money(null, "none", null, null);
		}
		String reference = paymentReference(sub);
		String provider = paymentProvider(sub, reference);
		if ("FREE".equals(provider)) {
			return new Money(formatMoney(sub.getAmountUsd() != null ? sub.getAmountUsd() : BigDecimal.ZERO), "free", provider, reference);
		}
		BigDecimal paid = actualPaid(sub, provider, reference);
		if (paid != null) {
			return new Money(formatMoney(paid), "paid", provider, reference);
		}
		return new Money(null, "none", provider, reference);
	}

	private BigDecimal actualPaid(RelaySubscription sub, String provider, String reference) {
		if (sub.getAmountUsd() != null) {
			return sub.getAmountUsd();
		}
		if (!"PADDLE".equals(provider)) {
			return null;
		}
		String transactionId = paddleTransactionId(reference);
		if (!StringUtils.hasText(transactionId)) {
			return null;
		}
		BigDecimal fetched = paddleCheckoutService.transactionAmountUsd(transactionId);
		if (fetched != null && twin(sub, transactionId) == null) {
			// Keep it, so revenue counts it and Paddle is asked only once.
			sub.setAmountUsd(fetched);
		}
		return fetched;
	}

	/** Older purchases were stored twice: once by transaction id, once by subscription id. */
	private RelaySubscription twin(RelaySubscription sub, String transactionId) {
		if (transactionId.equals(paymentReference(sub))) {
			return null;
		}
		return subscriptionRepository.findFirstByStripeSubscriptionId(transactionId).orElse(null);
	}

	private static String paymentReference(RelaySubscription sub) {
		if (StringUtils.hasText(sub.getPaymentReference())) {
			return sub.getPaymentReference().trim();
		}
		return StringUtils.hasText(sub.getStripeSubscriptionId()) ? sub.getStripeSubscriptionId().trim() : null;
	}

	private static String paymentProvider(RelaySubscription sub, String reference) {
		String stored = StringUtils.hasText(sub.getPaymentProvider())
				? sub.getPaymentProvider().trim().toUpperCase(Locale.ROOT)
				: null;
		String inferred = providerFromReference(reference);
		if ("PADDLE".equals(inferred) && (stored == null || "STRIPE".equals(stored))) {
			return "PADDLE";
		}
		return stored != null ? stored : inferred;
	}

	private static String providerFromReference(String reference) {
		if (reference == null) {
			return null;
		}
		if (reference.startsWith("txn_") || reference.startsWith("ctm_") || reference.startsWith("sub_01")) {
			return "PADDLE";
		}
		if (reference.startsWith("cs_") || reference.startsWith("sub_")) {
			return "STRIPE";
		}
		return null;
	}

	private static String formatMoney(BigDecimal amount) {
		return amount.setScale(2, RoundingMode.HALF_UP).toPlainString();
	}

	private static String instant(Instant value) {
		return value != null ? value.toString() : null;
	}

	private static boolean isNoPlan(String raw) {
		if (!StringUtils.hasText(raw)) {
			return false;
		}
		String value = raw.trim().toUpperCase(Locale.ROOT);
		return "NONE".equals(value) || "NO_PLAN".equals(value);
	}

	private static RelaySubscriptionStatus parseStatus(String raw) {
		if (!StringUtils.hasText(raw) || "all".equalsIgnoreCase(raw.trim())) {
			return null;
		}
		try {
			return RelaySubscriptionStatus.fromCode(raw.trim().toUpperCase(Locale.ROOT));
		}
		catch (IllegalArgumentException ex) {
			throw new BusinessRuleException(
					"Status must be one of: ACTIVE, TRIALING, PAST_DUE, CANCELED, EXPIRED, NONE.");
		}
	}

	private static RelaySubscriptionPlan parsePlan(String raw) {
		if (!StringUtils.hasText(raw) || "all".equalsIgnoreCase(raw.trim())) {
			return null;
		}
		String normalized = raw.trim().toUpperCase(Locale.ROOT).replace('-', '_');
		if ("SIXMONTHS".equals(normalized) || "6_MONTHS".equals(normalized) || "6MONTHS".equals(normalized)) {
			normalized = "SIX_MONTHS";
		}
		try {
			return RelaySubscriptionPlan.fromCode(normalized);
		}
		catch (IllegalArgumentException ex) {
			throw new BusinessRuleException("Plan must be one of: SIX_MONTHS, YEARLY.");
		}
	}

	private record Money(String amount, String kind, String provider, String reference) {
	}
}
