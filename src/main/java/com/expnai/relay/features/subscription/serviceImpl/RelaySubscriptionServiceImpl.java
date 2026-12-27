package com.expnai.relay.features.subscription.serviceImpl;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import com.expnai.relay.common.exception.BusinessRuleException;
import com.expnai.relay.common.exception.InvalidSessionException;
import com.expnai.relay.common.exception.ResourceNotFoundException;
import com.expnai.relay.common.mapper.BaseMapper;
import com.expnai.relay.common.service.BaseServiceImpl;
import com.expnai.relay.common.web.ApiResponse;
import com.expnai.relay.domain.entity.RelaySubscription;
import com.expnai.relay.domain.entity.RelayUser;
import com.expnai.relay.domain.enums.RelaySubscriptionPlan;
import com.expnai.relay.domain.enums.RelaySubscriptionStatus;
import com.expnai.relay.domain.repository.RelaySubscriptionRepository;
import com.expnai.relay.domain.repository.RelayUserRepository;
import com.expnai.relay.features.auth.security.RelayUserPrincipal;
import com.expnai.relay.features.subscription.SubmitClock;
import com.expnai.relay.features.subscription.dto.request.RelayConfirmCheckoutRequest;
import com.expnai.relay.features.subscription.dto.request.RelaySubscribeRequest;
import com.expnai.relay.features.subscription.dto.response.RelayBillingMessageResponse;
import com.expnai.relay.features.subscription.dto.response.RelayCheckoutSessionResponse;
import com.expnai.relay.features.subscription.dto.response.RelayPaymentProvidersResponse;
import com.expnai.relay.features.subscription.dto.response.RelayPlanResponse;
import com.expnai.relay.features.subscription.dto.response.RelaySubscriptionResponse;
import com.expnai.relay.features.subscription.mapper.RelaySubscriptionMapper;
import com.expnai.relay.features.subscription.payment.RelayCheckoutCreateResult;
import com.expnai.relay.features.subscription.payment.RelayPaidCheckoutPayload;
import com.expnai.relay.features.subscription.payment.RelayPaymentCheckoutStrategy;
import com.expnai.relay.features.subscription.payment.RelayPaymentProvider;
import com.expnai.relay.features.subscription.payment.RelayPaymentProviderFactory;
import com.expnai.relay.features.subscription.payment.RelayPaddleCheckoutService;
import com.expnai.relay.features.subscription.payment.RelayPaddleCheckoutService.PaddleAdjustment;
import com.expnai.relay.features.subscription.payment.RelayPaddleSubscriptionResolver;
import com.expnai.relay.features.subscription.service.RelayStripeCardCheckoutService;
import com.expnai.relay.features.subscription.service.SubscriptionAccessService;
import com.expnai.relay.features.subscription.service.RelayStripeCardCheckoutService.PaidCheckoutPayload;
import com.expnai.relay.features.subscription.service.RelaySubscriptionService;
import com.fasterxml.jackson.databind.JsonNode;
import com.stripe.model.Event;
import com.stripe.model.EventDataObjectDeserializer;
import com.stripe.model.StripeObject;
import com.stripe.model.checkout.Session;

import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
public class RelaySubscriptionServiceImpl
		extends BaseServiceImpl<RelaySubscription, RelaySubscriptionResponse, RelaySubscribeRequest, RelaySubscribeRequest>
		implements RelaySubscriptionService {

	private static final Logger log = LoggerFactory.getLogger(RelaySubscriptionServiceImpl.class);

	private static final List<RelaySubscriptionStatus> ACTIVE_STATUSES = List.of(
			RelaySubscriptionStatus.ACTIVE,
			RelaySubscriptionStatus.PAST_DUE);

	private final RelaySubscriptionRepository subscriptionRepository;
	private final RelayUserRepository userRepository;
	private final RelaySubscriptionMapper subscriptionMapper;
	private final RelayStripeCardCheckoutService stripeCardCheckoutService;
	private final RelayPaddleCheckoutService paddleCheckoutService;
	private final RelayPaymentProviderFactory paymentProviderFactory;
	private final SubscriptionAccessService subscriptionAccess;

	@Value("${relay.billing.six-months-price-usd:99}")
	private BigDecimal sixMonthsPriceUsd;

	@Value("${relay.billing.yearly-price-usd:149}")
	private BigDecimal yearlyPriceUsd;

	@Override
	protected JpaRepository<RelaySubscription, Long> repository() {
		return subscriptionRepository;
	}

	@Override
	protected BaseMapper<RelaySubscription, RelaySubscriptionResponse> mapper() {
		return subscriptionMapper;
	}

	@Override
	protected RelaySubscription createEntity(RelaySubscribeRequest request) {
		throw new BusinessRuleException("Use createCheckout() / subscribe() for creating subscriptions");
	}

	@Override
	protected void updateEntity(RelaySubscription entity, RelaySubscribeRequest request) {
		throw new BusinessRuleException("Use subscribe/cancel/resume for billing changes");
	}

	@Override
	@Transactional(readOnly = true)
	public ApiResponse<List<RelayPlanResponse>> listPlans() {
		return ApiResponse.ok("OK", List.of(
				new RelayPlanResponse(
						RelaySubscriptionPlan.SIX_MONTHS.name(),
						"6 months",
						6,
						sixMonthsPriceUsd,
						false),
				new RelayPlanResponse(
						RelaySubscriptionPlan.YEARLY.name(),
						"Yearly",
						12,
						yearlyPriceUsd,
						false)));
	}

	@Override
	@Transactional(readOnly = true)
	public ApiResponse<RelayPaymentProvidersResponse> listPaymentProviders() {
		boolean paddleOn = paymentProviderFactory.isEnabled(RelayPaymentProvider.PADDLE);
		String paddleToken = paddleOn ? paddleCheckoutService.clientTokenOrEmpty() : "";
		return ApiResponse.ok(
				"OK",
				new RelayPaymentProvidersResponse(
						paymentProviderFactory.defaultProvider().wireName(),
						paymentProviderFactory.enabledProviderNames(),
						paddleOn && StringUtils.hasText(paddleToken) ? paddleToken : null));
	}

	@Override
	@Transactional(readOnly = true)
	public ApiResponse<RelaySubscriptionResponse> current() {
		RelaySubscription subscription = requireCurrentSubscription(currentUserId());
		return ApiResponse.ok("OK", subscriptionMapper.toDto(subscription));
	}

	@Override
	@Transactional
	public ApiResponse<RelaySubscriptionResponse> subscribe(RelaySubscribeRequest request) {
		if (paymentProviderFactory.anyConfigured()) {
			throw new BusinessRuleException(
					"A payment provider is configured. Use POST /api/subscription/checkout with provider stripe or paddle.");
		}
		RelayUser user = requireCurrentUser();
		RelaySubscriptionPlan plan = requireSupportedPlan(request.getPlan());
		SubmitClock.Captured clock = SubmitClock.parse(request.getTimezone(), request.getLocalDateTime());
		RelaySubscription saved = activatePlan(user, plan, null, null);
		recordSubmitClock(saved, clock);
		return ApiResponse.created(
				"Subscription activated locally (no payment provider configured)",
				subscriptionMapper.toDto(saved));
	}

	@Override
	@Transactional
	public ApiResponse<RelayCheckoutSessionResponse> createCheckout(RelaySubscribeRequest request) {
		RelayUser user = requireCurrentUser();
		RelaySubscriptionPlan plan = requireSupportedPlan(request.getPlan());
		RelayPaymentCheckoutStrategy strategy = paymentProviderFactory.resolve(request.getProvider());
		RelayCheckoutCreateResult session = strategy.createCheckout(user, plan);
		return ApiResponse.ok(
				"Checkout session created",
				new RelayCheckoutSessionResponse(
						session.sessionId(),
						session.clientSecret(),
						session.publishableKey(),
						session.plan(),
						session.mode(),
						session.provider().wireName(),
						session.checkoutUrl()));
	}

	@Override
	@Transactional
	public ApiResponse<RelaySubscriptionResponse> confirmCheckout(RelayConfirmCheckoutRequest request) {
		RelayUser user = requireCurrentUser();
		SubmitClock.Captured clock = SubmitClock.parse(request.getTimezone(), request.getLocalDateTime());
		String sessionId = request.getSessionId() == null ? "" : request.getSessionId().trim();
		if (sessionId.startsWith("txn_")) {
			JsonNode transaction = paddleCheckoutService.getTransaction(sessionId);
			RelayPaidCheckoutPayload payload = paddleCheckoutService.requirePaidPayload(transaction);
			if (!payload.userId().equals(user.getId())) {
				throw new BusinessRuleException("Checkout session does not belong to the current user.");
			}
			RelaySubscription saved = activateFromPaidCheckout(payload);
			recordSubmitClock(saved, clock);
			return ApiResponse.ok("Subscription activated", subscriptionMapper.toDto(saved));
		}
		Session session = stripeCardCheckoutService.retrieveSession(sessionId);
		PaidCheckoutPayload stripePayload = stripeCardCheckoutService.requirePaidPayload(session);
		if (!stripePayload.userId().equals(user.getId())) {
			throw new BusinessRuleException("Checkout session does not belong to the current user.");
		}
		RelayPaidCheckoutPayload payload = new RelayPaidCheckoutPayload(
				RelayPaymentProvider.STRIPE,
				stripePayload.userId(),
				stripePayload.plan(),
				stripePayload.checkoutSessionId(),
				stripePayload.stripeCustomerId(),
				stripeAmount(session));
		RelaySubscription saved = activateFromPaidCheckout(payload);
		recordSubmitClock(saved, clock);
		return ApiResponse.ok("Subscription activated", subscriptionMapper.toDto(saved));
	}

	@Override
	@Transactional
	public ApiResponse<Map<String, Object>> handleStripeWebhook(String rawBody, String stripeSignature) {
		Event event = stripeCardCheckoutService.constructEvent(rawBody, stripeSignature);
		String type = event.getType();
		if ("checkout.session.completed".equals(type) || "checkout.session.async_payment_succeeded".equals(type)) {
			Session session = unwrapSession(event);
			if (session != null) {
				try {
					PaidCheckoutPayload stripePayload = stripeCardCheckoutService.requirePaidPayload(session);
					RelayPaidCheckoutPayload payload = new RelayPaidCheckoutPayload(
							RelayPaymentProvider.STRIPE,
							stripePayload.userId(),
							stripePayload.plan(),
							stripePayload.checkoutSessionId(),
							stripePayload.stripeCustomerId(),
							stripeAmount(session));
					activateFromPaidCheckout(payload);
					return ApiResponse.ok("OK", Map.of("activated", true, "sessionId", session.getId()));
				}
				catch (BusinessRuleException ex) {
					log.info("Stripe webhook session not activated yet: {}", ex.getMessage());
					return ApiResponse.ok("OK", Map.of("activated", false, "reason", ex.getMessage()));
				}
			}
		}
		return ApiResponse.ok("OK", Map.of("accepted", true, "type", type != null ? type : ""));
	}

	@Override
	@Transactional
	public ApiResponse<Map<String, Object>> handlePaddleWebhook(String rawBody, String paddleSignature) {
		JsonNode root = paddleCheckoutService.parseAndVerifyWebhook(rawBody, paddleSignature);
		String eventType = text(root, "event_type");
		if (eventType == null) {
			eventType = text(root, "eventType");
		}
		JsonNode data = root.path("data");
		if ("transaction.completed".equals(eventType) || "transaction.paid".equals(eventType)) {
			try {
				RelayPaidCheckoutPayload payload = paddleCheckoutService.requirePaidPayload(data);
				activateFromPaidCheckout(payload);
				return ApiResponse.ok(
						"OK",
						Map.of(
								"activated", true,
								"provider", "paddle",
								"sessionId", payload.providerCheckoutId() != null ? payload.providerCheckoutId() : ""));
			}
			catch (BusinessRuleException ex) {
				log.info("Paddle webhook not activated yet: {}", ex.getMessage());
				return ApiResponse.ok("OK", Map.of("activated", false, "reason", ex.getMessage()));
			}
		}
		// adjustment.* is the refund. pending_approval stays "Refund requested".
		// approved is the only status that marks the subscription refunded.
		if (eventType != null && eventType.startsWith("adjustment.")) {
			applyPaddleAdjustment(data);
			return ApiResponse.ok("OK", Map.of("accepted", true, "type", eventType));
		}
		// subscription.* events repeat a purchase that the transaction event records. They arrive in
		// the same second, so handling both stored it twice.
		return ApiResponse.ok("OK", Map.of("accepted", true, "type", eventType != null ? eventType : ""));
	}

	private void applyPaddleAdjustment(JsonNode data) {
		PaddleAdjustment adjustment = RelayPaddleCheckoutService.readAdjustment(data);
		if (adjustment == null || !adjustment.isRefund()) {
			return;
		}
		List<RelaySubscription> matches = refundTargets(adjustment);
		if (matches.isEmpty()) {
			return;
		}
		Instant now = Instant.now();
		for (RelaySubscription sub : matches) {
			if (adjustment.approvedFullRefund()) {
				if (sub.getRefundRequestedAt() == null) {
					sub.setRefundRequestedAt(now);
				}
				if (sub.getRefundedAt() == null) {
					sub.setRefundedAt(now);
				}
				if (StringUtils.hasText(adjustment.id())) {
					sub.setRefundAdjustmentId(adjustment.id());
				}
				sub.setStatus(RelaySubscriptionStatus.CANCELED);
				if (sub.getCanceledAt() == null) {
					sub.setCanceledAt(now);
				}
				sub.setCancelAtPeriodEnd(false);
				subscriptionRepository.save(sub);
			}
			else if (adjustment.pendingApproval()) {
				// A later pending event must not undo a refund Paddle already approved.
				if (sub.getRefundedAt() != null) {
					continue;
				}
				if (sub.getRefundRequestedAt() == null) {
					sub.setRefundRequestedAt(now);
				}
				if (StringUtils.hasText(adjustment.id())) {
					sub.setRefundAdjustmentId(adjustment.id());
				}
				subscriptionRepository.save(sub);
			}
			else if ("rejected".equalsIgnoreCase(adjustment.status()) && sub.getRefundedAt() == null) {
				sub.setRefundRequestedAt(null);
				sub.setRefundAdjustmentId(null);
				subscriptionRepository.save(sub);
			}
		}
	}

	private List<RelaySubscription> refundTargets(PaddleAdjustment adjustment) {
		Map<Long, RelaySubscription> found = new LinkedHashMap<>();
		for (String ref : new String[] { adjustment.id(), adjustment.transactionId(), adjustment.subscriptionId() }) {
			if (!StringUtils.hasText(ref)) {
				continue;
			}
			for (RelaySubscription sub : subscriptionRepository.findByPaymentOrAdjustmentRef(ref)) {
				if (sub.getId() != null) {
					found.putIfAbsent(sub.getId(), sub);
				}
			}
		}
		return List.copyOf(found.values());
	}

	@Override
	@Transactional
	public ApiResponse<RelaySubscriptionResponse> cancelAtPeriodEnd() {
		RelaySubscription subscription = requireCurrentSubscription(currentUserId());
		// Paddle first: if it throws, the DB flag stays untouched and the user sees the error.
		for (String subscriptionId : RelayPaddleSubscriptionResolver.paddleSubscriptionIds(
				paddleCheckoutService,
				subscriptionRepository.findByUserIdOrderByCreatedAtDesc(currentUserId()))) {
			paddleCheckoutService.cancelSubscriptionAtPeriodEnd(subscriptionId);
		}
		subscription.setCancelAtPeriodEnd(true);
		RelaySubscription saved = subscriptionRepository.save(subscription);
		return ApiResponse.ok("Subscription will cancel at period end", subscriptionMapper.toDto(saved));
	}

	@Override
	@Transactional
	public ApiResponse<RelaySubscriptionResponse> resume() {
		RelaySubscription subscription = requireCurrentSubscription(currentUserId());
		if (!subscription.isCancelAtPeriodEnd()) {
			throw new BusinessRuleException("Subscription is not scheduled to cancel");
		}
		// Only the current plan is revived; older Paddle subscriptions stay as they are.
		String reference = RelayPaddleSubscriptionResolver.paymentReference(subscription);
		if ("PADDLE".equals(RelayPaddleSubscriptionResolver.paymentProvider(subscription, reference))) {
			String subscriptionId = RelayPaddleSubscriptionResolver.paddleSubscriptionId(
					paddleCheckoutService, reference);
			if (subscriptionId != null) {
				paddleCheckoutService.resumeScheduledCancellation(subscriptionId);
			}
		}
		subscription.setCancelAtPeriodEnd(false);
		RelaySubscription saved = subscriptionRepository.save(subscription);
		return ApiResponse.ok("Cancellation withdrawn", subscriptionMapper.toDto(saved));
	}

	@Override
	@Transactional(readOnly = true)
	public ApiResponse<List<RelaySubscriptionResponse>> history() {
		List<RelaySubscriptionResponse> rows = subscriptionRepository
				.findByUserIdOrderByCreatedAtDesc(currentUserId())
				.stream()
				.map(subscriptionMapper::toDto)
				.toList();
		return ApiResponse.ok("OK", rows);
	}

	@Override
	@Transactional(readOnly = true)
	public ApiResponse<RelayBillingMessageResponse> billingPortal() {
		List<String> enabled = paymentProviderFactory.enabledProviderNames();
		if (!enabled.isEmpty()) {
			return ApiResponse.ok(
					"OK",
					new RelayBillingMessageResponse(
							"Card billing runs through "
									+ String.join(" or ", enabled)
									+ ". Cancel or resume from Connections, or pick a new plan to pay again."));
		}
		return ApiResponse.ok(
				"Billing portal not available yet",
				new RelayBillingMessageResponse(
						"No payment provider is configured. Set Stripe and/or Paddle credentials to enable checkout."));
	}

	/** First user submit wins. Webhook activation leaves these null until confirm stamps them. */
	private void recordSubmitClock(RelaySubscription subscription, SubmitClock.Captured clock) {
		if (StringUtils.hasText(subscription.getSubmittedTimezone())) {
			return;
		}
		subscription.setSubmittedTimezone(clock.timezone());
		subscription.setSubmittedLocalAt(clock.localIso());
		subscriptionRepository.save(subscription);
	}

	private RelaySubscription activateFromPaidCheckout(RelayPaidCheckoutPayload payload) {
		return subscriptionRepository
				.findFirstByStripeSubscriptionId(payload.providerCheckoutId())
				.orElseGet(() -> {
					RelayUser user = userRepository.findById(payload.userId())
							.orElseThrow(() -> new ResourceNotFoundException("User not found"));
					return activatePlan(
							user,
							payload.plan(),
							payload.providerCheckoutId(),
							payload.providerCustomerId(),
							payload.provider(),
							payload.amountUsd());
				});
	}

	private RelaySubscription activatePlan(
			RelayUser user,
			RelaySubscriptionPlan plan,
			String checkoutSessionId,
			String stripeCustomerId) {
		return activatePlan(user, plan, checkoutSessionId, stripeCustomerId, null, null);
	}

	private RelaySubscription activatePlan(
			RelayUser user,
			RelaySubscriptionPlan plan,
			String checkoutSessionId,
			String stripeCustomerId,
			RelayPaymentProvider provider,
			java.math.BigDecimal amountUsd) {
		subscriptionRepository
				.findFirstByUserIdAndStatusInOrderByCreatedAtDesc(user.getId(), ACTIVE_STATUSES)
				.ifPresent(existing -> {
					existing.setStatus(RelaySubscriptionStatus.CANCELED);
					existing.setCanceledAt(Instant.now());
					existing.setCancelAtPeriodEnd(false);
					subscriptionRepository.save(existing);
				});

		Instant now = Instant.now();
		RelaySubscription subscription = new RelaySubscription();
		subscription.setUser(user);
		subscription.setPlan(plan);
		subscription.setStatus(RelaySubscriptionStatus.ACTIVE);
		subscription.setCurrentPeriodStart(now);
		subscription.setCurrentPeriodEnd(now.atZone(ZoneOffset.UTC).plusMonths(monthsFor(plan)).toInstant());
		subscription.setCancelAtPeriodEnd(false);
		if (StringUtils.hasText(checkoutSessionId)) {
			subscription.setStripeSubscriptionId(checkoutSessionId);
			subscription.setPaymentReference(checkoutSessionId);
		}
		if (StringUtils.hasText(stripeCustomerId)) {
			subscription.setStripeCustomerId(stripeCustomerId);
		}
		if (provider != null) {
			subscription.setPaymentProvider(provider.name());
		}
		if (amountUsd != null) {
			subscription.setAmountUsd(amountUsd);
		}
		return subscriptionRepository.save(subscription);
	}

	private static java.math.BigDecimal stripeAmount(com.stripe.model.checkout.Session session) {
		if (session == null || session.getAmountTotal() == null) {
			return null;
		}
		return java.math.BigDecimal.valueOf(session.getAmountTotal(), 2);
	}

	private Session unwrapSession(Event event) {
		EventDataObjectDeserializer deserializer = event.getDataObjectDeserializer();
		StripeObject obj = deserializer.getObject().orElse(null);
		if (obj instanceof Session session) {
			return session;
		}
		String raw = deserializer.getRawJson();
		if (StringUtils.hasText(raw)) {
			int idx = raw.indexOf("\"id\"");
			if (idx >= 0) {
				int start = raw.indexOf("cs_", idx);
				if (start >= 0) {
					int end = start;
					while (end < raw.length()) {
						char c = raw.charAt(end);
						if (!(Character.isLetterOrDigit(c) || c == '_')) {
							break;
						}
						end++;
					}
					String sessionId = raw.substring(start, end);
					try {
						return stripeCardCheckoutService.retrieveSession(sessionId);
					}
					catch (Exception ex) {
						log.warn("Failed to retrieve Checkout Session {}: {}", sessionId, ex.getMessage());
					}
				}
			}
		}
		log.warn("Could not deserialize Checkout Session from Stripe event type={}", event.getType());
		return null;
	}

	private RelaySubscriptionPlan requireSupportedPlan(RelaySubscriptionPlan plan) {
		if (plan != RelaySubscriptionPlan.SIX_MONTHS && plan != RelaySubscriptionPlan.YEARLY) {
			throw new BusinessRuleException("Only SIX_MONTHS and YEARLY plans are available");
		}
		return plan;
	}

	private long monthsFor(RelaySubscriptionPlan plan) {
		return plan == RelaySubscriptionPlan.YEARLY ? 12L : 6L;
	}

	private RelaySubscription requireCurrentSubscription(Long userId) {
		return subscriptionAccess.activePlan(userId)
				.orElseThrow(() -> new ResourceNotFoundException("No active subscription"));
	}

	private RelayUser requireCurrentUser() {
		return userRepository.findById(currentUserId())
				.orElseThrow(() -> new ResourceNotFoundException("User not found"));
	}

	private Long currentUserId() {
		Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
		if (authentication == null || !(authentication.getPrincipal() instanceof RelayUserPrincipal principal)) {
			throw new InvalidSessionException("Not authenticated");
		}
		return principal.getId();
	}

	private static String text(JsonNode node, String field) {
		if (node == null || !node.has(field) || node.get(field).isNull()) {
			return null;
		}
		String value = node.get(field).asText(null);
		return StringUtils.hasText(value) ? value : null;
	}
}
