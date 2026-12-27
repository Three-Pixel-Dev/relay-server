package com.expnai.relay.features.subscription.payment;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import com.expnai.relay.common.exception.BadGatewayException;
import com.expnai.relay.common.exception.BusinessRuleException;
import com.expnai.relay.domain.entity.RelayUser;
import com.expnai.relay.domain.enums.RelaySubscriptionPlan;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Paddle Billing API — create automatic transactions for Relay plans and verify webhooks.
 * Docs: https://developer.paddle.com/api-reference/transactions/create-transaction
 */
@Service
public class RelayPaddleCheckoutService {

	private static final Logger log = LoggerFactory.getLogger(RelayPaddleCheckoutService.class);
	private static final String SANDBOX_BASE = "https://sandbox-api.paddle.com";
	private static final String LIVE_BASE = "https://api.paddle.com";
	private static final long WEBHOOK_TOLERANCE_SECONDS = 300L;

	private final ObjectMapper objectMapper;
	private final HttpClient http = HttpClient.newBuilder()
			.connectTimeout(Duration.ofSeconds(10))
			.build();

	@Value("${paddle.api-key:}")
	private String apiKey;

	@Value("${paddle.client-token:}")
	private String clientToken;

	@Value("${paddle.webhook-secret:}")
	private String webhookSecret;

	@Value("${paddle.env:sandbox}")
	private String paddleEnv;

	/** Test-only override; null in production so apiBase() uses sandbox/live. */
	private String apiBaseOverride;

	@Value("${paddle.price-six-months:}")
	private String priceSixMonths;

	@Value("${paddle.price-yearly:}")
	private String priceYearly;

	@Value("${paddle.success-url:https://www.relayguy.com/connections?paddle=success}")
	private String successUrl;

	@Value("${paddle.cancel-url:https://www.relayguy.com/connections?paddle=cancel}")
	private String cancelUrl;

	public RelayPaddleCheckoutService(ObjectMapper objectMapper) {
		this.objectMapper = objectMapper;
	}

	public boolean isConfigured() {
		return StringUtils.hasText(apiKey)
				&& StringUtils.hasText(priceSixMonths)
				&& StringUtils.hasText(priceYearly);
	}

	public boolean isWebhookConfigured() {
		return StringUtils.hasText(webhookSecret);
	}

	public String clientTokenOrEmpty() {
		return StringUtils.hasText(clientToken) ? clientToken.trim() : "";
	}

	public RelayCheckoutCreateResult createTransactionCheckout(RelayUser user, RelaySubscriptionPlan plan) {
		if (!isConfigured()) {
			throw new BusinessRuleException(
					"Paddle is not configured. Set PADDLE_API_KEY, PADDLE_PRICE_SIX_MONTHS, and PADDLE_PRICE_YEARLY.");
		}
		String priceId = priceFor(plan);
		Map<String, Object> body = new LinkedHashMap<>();
		body.put("items", List.of(Map.of("price_id", priceId, "quantity", 1)));
		body.put("collection_mode", "automatic");
		Map<String, String> customData = new LinkedHashMap<>();
		customData.put("relay_kind", "subscription");
		customData.put("user_id", String.valueOf(user.getId()));
		customData.put("plan", plan.name());
		body.put("custom_data", customData);
		if (StringUtils.hasText(user.getEmail())) {
			body.put("customer", Map.of("email", user.getEmail().trim()));
		}
		// Optional override of Paddle default payment link (must be an approved checkout domain).
		String checkoutDomain = checkoutDomainFromSuccessUrl();
		if (StringUtils.hasText(checkoutDomain)) {
			body.put("checkout", Map.of("url", checkoutDomain));
		}

		JsonNode data = post("/transactions", body);
		String transactionId = text(data, "id");
		if (!StringUtils.hasText(transactionId)) {
			throw new BadGatewayException("Paddle did not return a transaction id.");
		}
		String checkoutUrl = null;
		JsonNode checkout = data.path("checkout");
		if (checkout.isObject()) {
			checkoutUrl = text(checkout, "url");
		}
		log.info("Paddle transaction created txn={} user={} plan={}", transactionId, user.getId(), plan);
		return new RelayCheckoutCreateResult(
				RelayPaymentProvider.PADDLE,
				transactionId,
				null,
				clientTokenOrEmpty(),
				plan.name(),
				StringUtils.hasText(checkoutUrl) ? "redirect" : "paddle_overlay",
				checkoutUrl);
	}

	public JsonNode getTransaction(String transactionId) {
		if (!StringUtils.hasText(transactionId)) {
			throw new BusinessRuleException("transactionId is required");
		}
		return get("/transactions/" + transactionId.trim());
	}

	public RelayPaidCheckoutPayload requirePaidPayload(JsonNode transaction) {
		if (transaction == null || transaction.isMissingNode() || transaction.isNull()) {
			throw new BusinessRuleException("Paddle transaction not found.");
		}
		String status = text(transaction, "status");
		if (!"completed".equalsIgnoreCase(status) && !"paid".equalsIgnoreCase(status)) {
			throw new BusinessRuleException("Paddle payment is not completed yet (status=" + status + ").");
		}
		JsonNode custom = transaction.path("custom_data");
		String userIdRaw = text(custom, "user_id");
		String planRaw = text(custom, "plan");
		if (!StringUtils.hasText(userIdRaw) || !StringUtils.hasText(planRaw)) {
			throw new BusinessRuleException("Paddle transaction custom_data is incomplete.");
		}
		RelaySubscriptionPlan plan;
		try {
			plan = RelaySubscriptionPlan.valueOf(planRaw.trim());
		}
		catch (IllegalArgumentException ex) {
			throw new BusinessRuleException("Unknown plan in Paddle custom_data: " + planRaw);
		}
		Long userId;
		try {
			userId = Long.parseLong(userIdRaw.trim());
		}
		catch (NumberFormatException ex) {
			throw new BusinessRuleException("Invalid user_id in Paddle custom_data.");
		}
		String transactionId = text(transaction, "id");
		String customerId = text(transaction, "customer_id");
		return new RelayPaidCheckoutPayload(
				RelayPaymentProvider.PADDLE,
				userId,
				plan,
				transactionId,
				customerId,
				usdAmount(transaction));
	}

	/**
	 * Charged total in major units, or null when Paddle has no total for this transaction.
	 */
	public java.math.BigDecimal transactionAmountUsd(String transactionId) {
		if (!StringUtils.hasText(transactionId)) {
			return null;
		}
		try {
			JsonNode transaction = getTransaction(transactionId.trim());
			if (transaction == null || transaction.isMissingNode() || transaction.isNull()) {
				return null;
			}
			return usdAmount(transaction);
		}
		catch (RuntimeException ex) {
			log.info("Paddle amount lookup skipped for {}: {}", transactionId, ex.getMessage());
			return null;
		}
	}

	/** Subscription that a transaction started or renewed, or null for a one-time charge. */
	public String subscriptionIdFor(String transactionId) {
		return text(getTransaction(transactionId), "subscription_id");
	}

	public boolean isSubscriptionCanceled(String subscriptionId) {
		return "canceled".equalsIgnoreCase(text(get("/subscriptions/" + subscriptionId.trim()), "status"));
	}

	/** Paddle's view of a subscription: status and paid-until date, or null when Paddle cannot be reached. */
	public PaddleSubscription getSubscription(String subscriptionId) {
		if (!StringUtils.hasText(subscriptionId)) {
			return null;
		}
		JsonNode node = get("/subscriptions/" + subscriptionId.trim());
		String status = text(node, "status");
		String nextBilledAt = text(node, "next_billed_at");
		String periodEndsAt = text(node.path("current_billing_period"), "ends_at");
		if (status == null && nextBilledAt == null && periodEndsAt == null) {
			return null;
		}
		Instant paidUntil = parseInstant(periodEndsAt, subscriptionId, "current_billing_period.ends_at");
		if (paidUntil == null) {
			paidUntil = parseInstant(nextBilledAt, subscriptionId, "next_billed_at");
		}
		return new PaddleSubscription(status, paidUntil);
	}

	private Instant parseInstant(String raw, String subscriptionId, String field) {
		if (raw == null) {
			return null;
		}
		try {
			return Instant.parse(raw);
		}
		catch (RuntimeException ex) {
			log.warn("Paddle subscription {} has unreadable {} {}", subscriptionId, field, raw);
			return null;
		}
	}

	public record PaddleSubscription(String status, Instant paidUntil) {
		public boolean isActive() {
			return "active".equalsIgnoreCase(status) || "trialing".equalsIgnoreCase(status);
		}
	}

	/** Newest completed transaction id on a Paddle subscription, or null. */
	public String latestTransactionId(String subscriptionId) {
		if (!StringUtils.hasText(subscriptionId)) {
			return null;
		}
		try {
			JsonNode data = get("/transactions?subscription_id=" + subscriptionId.trim()
					+ "&status=completed&order_by=billed_at%5BDESC%5D&per_page=1");
			if (data != null && data.isArray() && !data.isEmpty()) {
				return text(data.get(0), "id");
			}
			return text(data, "id");
		}
		catch (RuntimeException ex) {
			log.info("Paddle transaction lookup skipped for {}: {}", subscriptionId, ex.getMessage());
			return null;
		}
	}

	/** Cancels a Paddle subscription immediately so it stops renewing. */
	public void cancelSubscription(String subscriptionId) {
		if (!StringUtils.hasText(subscriptionId)) {
			throw new BusinessRuleException("Paddle subscription id is required.");
		}
		post("/subscriptions/" + subscriptionId.trim() + "/cancel", java.util.Map.of(
				"effective_from", "immediately"));
	}

	/**
	 * Stops renewal at the end of the current billing period. The subscription stays active
	 * until then, and this does not refund. A cancel that Paddle has already scheduled is left as-is.
	 */
	public void cancelSubscriptionAtPeriodEnd(String subscriptionId) {
		if (!StringUtils.hasText(subscriptionId)) {
			throw new BusinessRuleException("Paddle subscription id is required.");
		}
		String id = subscriptionId.trim();
		JsonNode subscription = get("/subscriptions/" + id);
		if ("canceled".equalsIgnoreCase(text(subscription, "status"))) {
			return;
		}
		if ("cancel".equalsIgnoreCase(text(subscription.path("scheduled_change"), "action"))) {
			return;
		}
		post("/subscriptions/" + id + "/cancel", java.util.Map.of(
				"effective_from", "next_billing_period"));
	}

	/**
	 * Withdraws a scheduled cancellation so the subscription keeps renewing. A subscription
	 * Paddle has already canceled cannot be revived, so the caller must pick a plan again.
	 */
	public void resumeScheduledCancellation(String subscriptionId) {
		if (!StringUtils.hasText(subscriptionId)) {
			throw new BusinessRuleException("Paddle subscription id is required.");
		}
		String id = subscriptionId.trim();
		JsonNode subscription = get("/subscriptions/" + id);
		if ("canceled".equalsIgnoreCase(text(subscription, "status"))) {
			throw new BusinessRuleException(
					"This plan has already ended at Paddle. Choose a plan again to continue.");
		}
		if (!"cancel".equalsIgnoreCase(text(subscription.path("scheduled_change"), "action"))) {
			return;
		}
		// ObjectNode + putNull: Map.of rejects null and the ObjectMapper may drop nulls.
		com.fasterxml.jackson.databind.node.ObjectNode body = objectMapper.createObjectNode();
		body.putNull("scheduled_change");
		patch("/subscriptions/" + id, body);
	}

	/** Moves the next Paddle bill to {@code nextBilledAt} without a proration charge. */
	public void postponeNextBill(String subscriptionId, Instant nextBilledAt) {
		if (!StringUtils.hasText(subscriptionId) || nextBilledAt == null) {
			throw new BusinessRuleException("Paddle subscription id and next bill date are required.");
		}
		patch("/subscriptions/" + subscriptionId.trim(), java.util.Map.of(
				"next_billed_at", nextBilledAt.toString(),
				"proration_billing_mode", "do_not_bill"));
	}

	/**
	 * Full refund of a completed Paddle transaction. The returned status is Paddle's,
	 * usually {@code pending_approval} until the adjustment is approved.
	 */
	public PaddleAdjustment refundTransaction(String transactionId) {
		JsonNode transaction = getTransaction(transactionId);
		JsonNode items = transaction.path("details").path("line_items");
		if (!items.isArray() || items.isEmpty()) {
			items = transaction.path("items");
		}
		java.util.List<java.util.Map<String, String>> refundItems = new java.util.ArrayList<>();
		if (items.isArray()) {
			for (JsonNode item : items) {
				String itemId = text(item, "id");
				if (itemId != null && !itemId.isBlank()) {
					refundItems.add(java.util.Map.of("item_id", itemId, "type", "full"));
				}
			}
		}
		if (refundItems.isEmpty()) {
			throw new BusinessRuleException("Paddle transaction has no line items to refund.");
		}
		String txn = transactionId.trim();
		JsonNode adjustment = post("/adjustments", java.util.Map.of(
				"action", "refund",
				"transaction_id", txn,
				"reason", "Admin refund",
				"items", refundItems));
		PaddleAdjustment read = readAdjustment(adjustment);
		if (read != null && StringUtils.hasText(read.id())) {
			return read;
		}
		return new PaddleAdjustment(txn, "refund", null, "full", txn, null);
	}

	/** Current Paddle adjustment, including status ({@code pending_approval}, {@code approved}, …). */
	public PaddleAdjustment getAdjustment(String adjustmentId) {
		if (!StringUtils.hasText(adjustmentId)) {
			return null;
		}
		return readAdjustment(get("/adjustments/" + adjustmentId.trim()));
	}

	/**
	 * Newest refund adjustment on a transaction. An approved full refund wins over one
	 * that is still pending approval.
	 */
	public PaddleAdjustment latestRefund(String transactionId) {
		if (!StringUtils.hasText(transactionId)) {
			return null;
		}
		String encoded = java.net.URLEncoder.encode(transactionId.trim(), StandardCharsets.UTF_8);
		JsonNode data = get("/adjustments?transaction_id=" + encoded);
		if (data == null || !data.isArray()) {
			return null;
		}
		PaddleAdjustment pending = null;
		PaddleAdjustment approved = null;
		for (JsonNode node : data) {
			PaddleAdjustment adjustment = readAdjustment(node);
			if (adjustment == null || !adjustment.isRefund()) {
				continue;
			}
			if (adjustment.approvedFullRefund()) {
				approved = adjustment;
			}
			else if (pending == null && adjustment.pendingApproval()) {
				pending = adjustment;
			}
		}
		return approved != null ? approved : pending;
	}

	public static PaddleAdjustment readAdjustment(JsonNode node) {
		if (node == null || node.isNull() || node.isMissingNode() || !node.isObject()) {
			return null;
		}
		String id = text(node, "id");
		String action = text(node, "action");
		String status = text(node, "status");
		String type = text(node, "type");
		String transactionId = text(node, "transaction_id");
		String subscriptionId = text(node, "subscription_id");
		if (id == null && action == null && status == null && transactionId == null) {
			return null;
		}
		return new PaddleAdjustment(id, action, status, type, transactionId, subscriptionId);
	}

	/**
	 * Paddle adjustment. {@code status} {@code pending_approval} is the dashboard line
	 * "Full refund requested". {@code approved} is the completed refund.
	 */
	public record PaddleAdjustment(
			String id,
			String action,
			String status,
			String type,
			String transactionId,
			String subscriptionId) {

		public boolean isRefund() {
			return !StringUtils.hasText(action) || "refund".equalsIgnoreCase(action);
		}

		/** Paddle has approved a full refund. This is the only state that means Refunded. */
		public boolean approvedFullRefund() {
			boolean full = !StringUtils.hasText(type) || "full".equalsIgnoreCase(type);
			return isRefund() && full && "approved".equalsIgnoreCase(status);
		}

		public boolean pendingApproval() {
			return isRefund() && "pending_approval".equalsIgnoreCase(status);
		}
	}

	private static java.math.BigDecimal usdAmount(JsonNode transaction) {
		JsonNode totals = transaction.path("details").path("totals");
		String currency = text(transaction, "currency_code");
		if (currency != null && !"USD".equalsIgnoreCase(currency)) {
			// Localized checkout: only the payout totals can give a real USD figure.
			totals = transaction.path("details").path("payout_totals");
			if (!"USD".equalsIgnoreCase(text(totals, "currency_code"))) {
				return null;
			}
		}
		String raw = text(totals, "grand_total");
		if (raw == null) {
			raw = text(totals, "total");
		}
		if (raw == null) {
			raw = text(transaction.path("details"), "grand_total");
		}
		if (raw == null || raw.isBlank()) {
			return null;
		}
		try {
			java.math.BigDecimal minor = new java.math.BigDecimal(raw.trim());
			return minor.movePointLeft(2);
		}
		catch (NumberFormatException ex) {
			return null;
		}
	}

	public JsonNode parseAndVerifyWebhook(String rawBody, String paddleSignatureHeader) {
		if (!isWebhookConfigured()) {
			throw new BusinessRuleException("PADDLE_WEBHOOK_SECRET is not configured.");
		}
		if (!StringUtils.hasText(paddleSignatureHeader)) {
			throw new BusinessRuleException("Missing Paddle-Signature header.");
		}
		verifySignature(rawBody, paddleSignatureHeader.trim());
		try {
			return objectMapper.readTree(rawBody);
		}
		catch (IOException ex) {
			throw new BusinessRuleException("Invalid Paddle webhook JSON.");
		}
	}

	private void verifySignature(String rawBody, String header) {
		String ts = null;
		String h1 = null;
		for (String part : header.split(";")) {
			String[] kv = part.trim().split("=", 2);
			if (kv.length != 2) {
				continue;
			}
			if ("ts".equals(kv[0])) {
				ts = kv[1];
			}
			else if ("h1".equals(kv[0])) {
				h1 = kv[1];
			}
		}
		if (!StringUtils.hasText(ts) || !StringUtils.hasText(h1)) {
			throw new BusinessRuleException("Invalid Paddle-Signature header.");
		}
		long timestamp;
		try {
			timestamp = Long.parseLong(ts);
		}
		catch (NumberFormatException ex) {
			throw new BusinessRuleException("Invalid Paddle signature timestamp.");
		}
		long now = Instant.now().getEpochSecond();
		if (Math.abs(now - timestamp) > WEBHOOK_TOLERANCE_SECONDS) {
			throw new BusinessRuleException("Paddle webhook timestamp is outside tolerance.");
		}
		String signedPayload = ts + ":" + rawBody;
		String expected = hmacSha256Hex(webhookSecret.trim(), signedPayload);
		if (!constantTimeEquals(expected, h1)) {
			throw new BusinessRuleException("Invalid Paddle signature.");
		}
	}

	private String priceFor(RelaySubscriptionPlan plan) {
		String priceId = plan == RelaySubscriptionPlan.YEARLY ? priceYearly : priceSixMonths;
		if (!StringUtils.hasText(priceId)) {
			throw new BusinessRuleException("Paddle price id missing for plan " + plan);
		}
		return priceId.trim();
	}

	private String apiBase() {
		if (apiBaseOverride != null && !apiBaseOverride.isBlank()) {
			return apiBaseOverride.trim();
		}
		String env = paddleEnv == null ? "sandbox" : paddleEnv.trim().toLowerCase(Locale.ROOT);
		return "production".equals(env) || "live".equals(env) ? LIVE_BASE : SANDBOX_BASE;
	}

	private JsonNode post(String path, Object body) {
		return call("POST", path, body);
	}

	private JsonNode patch(String path, Object body) {
		return call("PATCH", path, body);
	}

	private JsonNode get(String path) {
		return call("GET", path, null);
	}

	private JsonNode call(String method, String path, Object body) {
		if (!StringUtils.hasText(apiKey)) {
			throw new BusinessRuleException("PADDLE_API_KEY is not configured.");
		}
		try {
			HttpRequest.Builder builder = HttpRequest.newBuilder()
					.uri(URI.create(apiBase() + path))
					.timeout(Duration.ofSeconds(30))
					.header("Authorization", "Bearer " + apiKey.trim())
					.header("Accept", "application/json");
			if (body != null) {
				byte[] bytes = objectMapper.writeValueAsBytes(body);
				builder.header("Content-Type", "application/json")
						.method(method, HttpRequest.BodyPublishers.ofByteArray(bytes));
			}
			else {
				builder.method(method, HttpRequest.BodyPublishers.noBody());
			}
			HttpResponse<String> response = http.send(builder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
			JsonNode root = objectMapper.readTree(response.body() == null ? "{}" : response.body());
			if (response.statusCode() >= 400) {
				String detail = root.path("error").path("detail").asText(root.path("error").path("code").asText("Paddle error"));
				log.warn("Paddle {} {} failed status={} detail={}", method, path, response.statusCode(), detail);
				throw new BadGatewayException("Paddle API error: " + detail);
			}
			JsonNode data = root.path("data");
			return data.isMissingNode() || data.isNull() ? root : data;
		}
		catch (BusinessRuleException | BadGatewayException ex) {
			throw ex;
		}
		catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			throw new BadGatewayException("Paddle request interrupted.");
		}
		catch (Exception ex) {
			log.warn("Paddle {} {} failed: {}", method, path, ex.getMessage());
			throw new BadGatewayException("Paddle request failed: " + ex.getMessage());
		}
	}

	private static String text(JsonNode node, String field) {
		if (node == null || !node.has(field) || node.get(field).isNull()) {
			return null;
		}
		String value = node.get(field).asText(null);
		return StringUtils.hasText(value) ? value : null;
	}

	private static String hmacSha256Hex(String secret, String payload) {
		try {
			Mac mac = Mac.getInstance("HmacSHA256");
			mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
			byte[] digest = mac.doFinal(payload.getBytes(StandardCharsets.UTF_8));
			return HexFormat.of().formatHex(digest);
		}
		catch (Exception ex) {
			throw new BusinessRuleException("Could not compute Paddle signature.");
		}
	}

	private static boolean constantTimeEquals(String a, String b) {
		if (a == null || b == null || a.length() != b.length()) {
			return false;
		}
		int result = 0;
		for (int i = 0; i < a.length(); i++) {
			result |= a.charAt(i) ^ b.charAt(i);
		}
		return result == 0;
	}

	/** Strip query/hash so Paddle receives an approved checkout domain page. */
	private String checkoutDomainFromSuccessUrl() {
		if (!StringUtils.hasText(successUrl)) {
			return null;
		}
		String raw = successUrl.trim();
		int q = raw.indexOf('?');
		if (q >= 0) {
			raw = raw.substring(0, q);
		}
		int hash = raw.indexOf('#');
		if (hash >= 0) {
			raw = raw.substring(0, hash);
		}
		return raw;
	}

	/** Exposed for docs / ops notes. */
	public String cancelUrl() {
		return cancelUrl;
	}
}
