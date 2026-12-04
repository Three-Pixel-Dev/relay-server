package com.expnai.relay.features.admin.service;

import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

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
import com.expnai.relay.features.admin.dto.RelayAdminSubscriberDetailResponse;
import com.expnai.relay.features.admin.dto.RelayAdminSubscriberRow;
import com.expnai.relay.features.admin.dto.RelayAdminSubscribersResponse;
import com.expnai.relay.features.admin.dto.RelayAdminSubscribersResponse.Summary;
import com.expnai.relay.features.admin.dto.RelayAdminSubscriptionHistoryItem;

import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
public class RelayAdminSubscribersService {

	private static final int MAX_PAGE_SIZE = 100;

	private final RelaySubscriptionRepository subscriptionRepository;
	private final RelayUserRepository userRepository;

	@Transactional(readOnly = true)
	public RelayAdminSubscribersResponse list(String q, String statusRaw, String planRaw, int page, int size) {
		int safePage = Math.max(0, page);
		int safeSize = size <= 0 ? 25 : Math.min(size, MAX_PAGE_SIZE);

		RelaySubscriptionStatus status = parseStatus(statusRaw);
		RelaySubscriptionPlan plan = parsePlan(planRaw);
		String query = StringUtils.hasText(q) ? q.trim() : null;

		Page<RelaySubscription> result = subscriptionRepository.searchLatestPerUser(
				query,
				status,
				plan,
				PageRequest.of(safePage, safeSize, Sort.by(Sort.Direction.DESC, "createdAt")));

		List<Long> userIds = result.getContent().stream()
				.map(s -> s.getUser() != null ? s.getUser().getId() : null)
				.filter(id -> id != null)
				.toList();
		Map<Long, Integer> counts = subscriptionCounts(userIds);

		Summary summary = new Summary(
				subscriptionRepository.countDistinctSubscriberUsers(),
				subscriptionRepository.countUsersByLatestStatus(RelaySubscriptionStatus.ACTIVE),
				subscriptionRepository.countUsersByLatestStatus(RelaySubscriptionStatus.TRIALING),
				subscriptionRepository.countUsersByLatestStatus(RelaySubscriptionStatus.PAST_DUE),
				subscriptionRepository.countUsersByLatestStatus(RelaySubscriptionStatus.CANCELED),
				subscriptionRepository.countUsersByLatestStatus(RelaySubscriptionStatus.EXPIRED));

		return new RelayAdminSubscribersResponse(
				result.getContent().stream()
						.map(s -> toUserRow(s, counts.getOrDefault(
								s.getUser() != null ? s.getUser().getId() : 0L,
								1)))
						.toList(),
				result.getTotalElements(),
				result.getNumber(),
				result.getSize(),
				result.getTotalPages(),
				summary);
	}

	@Transactional(readOnly = true)
	public RelayAdminSubscriberDetailResponse detail(Long userId) {
		RelayUser user = userRepository.findById(userId)
				.orElseThrow(() -> new ResourceNotFoundException("Subscriber not found."));
		List<RelaySubscription> history = subscriptionRepository.findByUserIdOrderByCreatedAtDesc(userId);
		if (history.isEmpty()) {
			throw new ResourceNotFoundException("Subscriber not found.");
		}
		RelaySubscription latest = history.get(0);
		RelayAdminSubscriberRow current = toUserRow(latest, history.size());
		List<RelayAdminSubscriptionHistoryItem> items = history.stream()
				.map(this::toHistoryItem)
				.toList();
		return new RelayAdminSubscriberDetailResponse(
				user.getId(),
				user.getName() != null ? user.getName() : "",
				user.getEmail() != null ? user.getEmail() : "",
				StringUtils.hasText(user.getGoogleId()),
				instant(user.getCreatedAt()),
				current,
				items);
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

	private RelayAdminSubscriberRow toUserRow(RelaySubscription latest, int subscriptionCount) {
		RelayUser user = latest.getUser();
		return new RelayAdminSubscriberRow(
				user != null ? user.getId() : 0L,
				user != null && user.getName() != null ? user.getName() : "",
				user != null && user.getEmail() != null ? user.getEmail() : "",
				user != null && StringUtils.hasText(user.getGoogleId()),
				instant(user != null ? user.getCreatedAt() : null),
				subscriptionCount,
				latest.getId(),
				latest.getPlan() != null ? latest.getPlan().getCode() : "",
				latest.getStatus() != null ? latest.getStatus().getCode() : "",
				latest.isCancelAtPeriodEnd(),
				instant(latest.getCurrentPeriodEnd()),
				instant(latest.getCanceledAt()));
	}

	private RelayAdminSubscriptionHistoryItem toHistoryItem(RelaySubscription sub) {
		return new RelayAdminSubscriptionHistoryItem(
				sub.getId(),
				sub.getPlan() != null ? sub.getPlan().getCode() : "",
				sub.getStatus() != null ? sub.getStatus().getCode() : "",
				sub.isCancelAtPeriodEnd(),
				instant(sub.getCurrentPeriodStart()),
				instant(sub.getCurrentPeriodEnd()),
				instant(sub.getCanceledAt()),
				instant(sub.getCreatedAt()));
	}

	private static String instant(java.time.Instant value) {
		return value != null ? value.toString() : null;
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
					"Status must be one of: ACTIVE, TRIALING, PAST_DUE, CANCELED, EXPIRED.");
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
}
