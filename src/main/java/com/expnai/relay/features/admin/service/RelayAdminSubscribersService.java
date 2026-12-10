package com.expnai.relay.features.admin.service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.springframework.beans.factory.annotation.Value;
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
	private final BigDecimal sixMonthsPriceUsd;
	private final BigDecimal yearlyPriceUsd;

	public RelayAdminSubscribersService(
			RelaySubscriptionRepository subscriptionRepository,
			RelayUserRepository userRepository,
			RelayPaddleCheckoutService paddleCheckoutService,
			@Value("${relay.billing.six-months-price-usd:99}") BigDecimal sixMonthsPriceUsd,
			@Value("${relay.billing.yearly-price-usd:149}") BigDecimal yearlyPriceUsd) {
		this.subscriptionRepository = subscriptionRepository;
		this.userRepository = userRepository;
		this.paddleCheckoutService = paddleCheckoutService;
		this.sixMonthsPriceUsd = sixMonthsPriceUsd;
		this.yearlyPriceUsd = yearlyPriceUsd;
	}

	@Transactional(readOnly = true)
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

	@Transactional(readOnly = true)
	public RelayAdminSubscriberDetailResponse detail(Long userId) {
		RelayUser user = requireUser(userId);
		List<RelaySubscription> history = subscriptionRepository.findByUserIdOrderByCreatedAtDesc(userId);
		return toDetail(user, history);
	}

	@Transactional
	public ActionOutcome apply(Long userId, RelayAdminSubscriberActionRequest request) {
		if (request == null || !StringUtils.hasText(request.action())) {
			throw new BusinessRuleException("Action is required.");
		}
		String action = request.action().trim().toLowerCase(Locale.ROOT).replace('-', '_');
		RelayUser user = requireUser(userId);
		String message = switch (action) {
			case "cancel" -> cancel(user);
			case "extend" -> extend(user, request.days());
			case "refund" -> refund(user);
			case "block" -> block(user, true);
			case "unblock" -> block(user, false);
			case "free_access", "free" -> freeAccess(user, request.plan());
			default -> throw new BusinessRuleException(
					"Action must be one of: cancel, extend, refund, block, unblock, free_access.");
		};
		List<RelaySubscription> history = subscriptionRepository.findByUserIdOrderByCreatedAtDesc(userId);
		return new ActionOutcome(message, toDetail(user, history));
	}

	public record ActionOutcome(String message, RelayAdminSubscriberDetailResponse detail) {
	}

	private String cancel(RelayUser user) {
		RelaySubscription latest = latest(user.getId());
		if (latest == null) {
			throw new BusinessRuleException("This user has no subscription to cancel.");
		}
		if (latest.getStatus() == RelaySubscriptionStatus.CANCELED) {
			return "Subscription is already canceled.";
		}
		latest.setStatus(RelaySubscriptionStatus.CANCELED);
		latest.setCanceledAt(Instant.now());
		latest.setCancelAtPeriodEnd(false);
		subscriptionRepository.save(latest);
		return "Subscription canceled.";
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
		latest.setCurrentPeriodEnd(base.plus(days, ChronoUnit.DAYS));
		latest.setStatus(RelaySubscriptionStatus.ACTIVE);
		latest.setCancelAtPeriodEnd(false);
		latest.setCanceledAt(null);
		subscriptionRepository.save(latest);
		return "Access extended by " + days + " days.";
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
		if ("PADDLE".equals(provider) && StringUtils.hasText(reference)) {
			try {
				String adjustmentId = paddleCheckoutService.refundTransaction(reference);
				message = "Paddle refund created (" + adjustmentId + ").";
			}
			catch (BusinessRuleException ex) {
				if (ex.getMessage() != null && ex.getMessage().contains("not configured")) {
					message = "Refund recorded in RelayGuy. Paddle is not configured, so finish it in Paddle with "
							+ reference + ".";
				}
				else {
					throw ex;
				}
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
		user.setBlocked(blocked);
		user.setTokenVersion(user.getTokenVersion() + 1);
		userRepository.save(user);
		return blocked ? "User blocked. Existing sessions are signed out." : "User unblocked.";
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
		if (sub.getRefundedAt() != null && sub.getAmountUsd() != null) {
			return new Money(formatMoney(sub.getAmountUsd()), "paid", provider, reference);
		}
		if ("FREE".equals(provider)) {
			return new Money(formatMoney(sub.getAmountUsd() != null ? sub.getAmountUsd() : BigDecimal.ZERO), "free", provider, reference);
		}
		if (sub.getAmountUsd() != null && ("PADDLE".equals(provider) || "STRIPE".equals(provider))) {
			return new Money(formatMoney(sub.getAmountUsd()), "paid", provider, reference);
		}
		if (StringUtils.hasText(reference) && looksPaid(reference, provider) && sub.getPlan() != null) {
			return new Money(formatMoney(listPrice(sub.getPlan())), "list", provider, reference);
		}
		if (sub.getAmountUsd() != null) {
			return new Money(formatMoney(sub.getAmountUsd()), "paid", provider, reference);
		}
		return new Money(null, "none", provider, reference);
	}

	private BigDecimal listPrice(RelaySubscriptionPlan plan) {
		return plan == RelaySubscriptionPlan.YEARLY ? yearlyPriceUsd : sixMonthsPriceUsd;
	}

	private static boolean looksPaid(String reference, String provider) {
		if ("PADDLE".equals(provider) || "STRIPE".equals(provider)) {
			return true;
		}
		if (reference == null) {
			return false;
		}
		return reference.startsWith("txn_") || reference.startsWith("cs_") || reference.startsWith("sub_");
	}

	private static String paymentReference(RelaySubscription sub) {
		if (StringUtils.hasText(sub.getPaymentReference())) {
			return sub.getPaymentReference().trim();
		}
		return StringUtils.hasText(sub.getStripeSubscriptionId()) ? sub.getStripeSubscriptionId().trim() : null;
	}

	private static String paymentProvider(RelaySubscription sub, String reference) {
		if (StringUtils.hasText(sub.getPaymentProvider())) {
			return sub.getPaymentProvider().trim().toUpperCase(Locale.ROOT);
		}
		if (reference == null) {
			return null;
		}
		if (reference.startsWith("txn_")) {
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
