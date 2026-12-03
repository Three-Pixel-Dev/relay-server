package com.expnai.relay.features.admin.service;

import java.util.Locale;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import com.expnai.relay.common.exception.BusinessRuleException;
import com.expnai.relay.domain.entity.RelaySubscription;
import com.expnai.relay.domain.entity.RelayUser;
import com.expnai.relay.domain.enums.RelaySubscriptionPlan;
import com.expnai.relay.domain.enums.RelaySubscriptionStatus;
import com.expnai.relay.domain.repository.RelaySubscriptionRepository;
import com.expnai.relay.features.admin.dto.RelayAdminSubscriberRow;
import com.expnai.relay.features.admin.dto.RelayAdminSubscribersResponse;
import com.expnai.relay.features.admin.dto.RelayAdminSubscribersResponse.Summary;

import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
public class RelayAdminSubscribersService {

	private static final int MAX_PAGE_SIZE = 100;

	private final RelaySubscriptionRepository subscriptionRepository;

	@Transactional(readOnly = true)
	public RelayAdminSubscribersResponse list(String q, String statusRaw, String planRaw, int page, int size) {
		int safePage = Math.max(0, page);
		int safeSize = size <= 0 ? 25 : Math.min(size, MAX_PAGE_SIZE);

		RelaySubscriptionStatus status = parseStatus(statusRaw);
		RelaySubscriptionPlan plan = parsePlan(planRaw);
		String query = StringUtils.hasText(q) ? q.trim() : null;

		Page<RelaySubscription> result = subscriptionRepository.searchAdmin(
				query,
				status,
				plan,
				PageRequest.of(safePage, safeSize, Sort.by(Sort.Direction.DESC, "createdAt")));

		Summary summary = new Summary(
				subscriptionRepository.count(),
				subscriptionRepository.countByStatus(RelaySubscriptionStatus.ACTIVE),
				subscriptionRepository.countByStatus(RelaySubscriptionStatus.TRIALING),
				subscriptionRepository.countByStatus(RelaySubscriptionStatus.PAST_DUE),
				subscriptionRepository.countByStatus(RelaySubscriptionStatus.CANCELED),
				subscriptionRepository.countByStatus(RelaySubscriptionStatus.EXPIRED));

		return new RelayAdminSubscribersResponse(
				result.getContent().stream().map(this::toRow).toList(),
				result.getTotalElements(),
				result.getNumber(),
				result.getSize(),
				result.getTotalPages(),
				summary);
	}

	private RelayAdminSubscriberRow toRow(RelaySubscription sub) {
		RelayUser user = sub.getUser();
		return new RelayAdminSubscriberRow(
				sub.getId(),
				user != null ? user.getId() : 0L,
				user != null && user.getName() != null ? user.getName() : "",
				user != null && user.getEmail() != null ? user.getEmail() : "",
				sub.getPlan() != null ? sub.getPlan().getCode() : "",
				sub.getStatus() != null ? sub.getStatus().getCode() : "",
				sub.isCancelAtPeriodEnd(),
				instant(sub.getCurrentPeriodStart()),
				instant(sub.getCurrentPeriodEnd()),
				instant(sub.getCanceledAt()),
				instant(sub.getCreatedAt()),
				user != null && StringUtils.hasText(user.getGoogleId()));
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
