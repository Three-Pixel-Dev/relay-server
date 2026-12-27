package com.expnai.relay.features.whop.client;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import com.expnai.relay.common.exception.BadGatewayException;
import com.expnai.relay.common.exception.BusinessRuleException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Thin client for the Whop REST API (v1). The API key is passed per call because every Relay user
 * connects their own Whop account. Keys are never logged.
 */
@Component
public class WhopApiClient {

	private static final Logger log = LoggerFactory.getLogger(WhopApiClient.class);
	private static final int ERROR_BODY_LIMIT = 300;
	private static final int MAX_UPLOAD_BYTES = 10 * 1024 * 1024;
	private static final int MAX_FILE_POLL_ATTEMPTS = 20;
	private static final long FILE_POLL_DELAY_MS = 1000L;
	private static final java.util.regex.Pattern NO_SUCH_USER = java.util.regex.Pattern.compile(
			"no user|user\\b.*(not (found|exist|find)|n't (found|exist|find))|(not|n't) find.*\\buser",
			java.util.regex.Pattern.CASE_INSENSITIVE);
	private static final Set<String> ALLOWED_IMAGE_TYPES = Set.of("image/png", "image/jpeg", "image/webp");

	private final ObjectMapper objectMapper;
	private final String baseUrl;
	private final String versionDate;
	private final Duration timeout;
	private final HttpClient http;

	@Autowired
	public WhopApiClient(
			ObjectMapper objectMapper,
			@Value("${relay.whop.api-base-url:https://api.whop.com/api/v1}") String baseUrl,
			@Value("${relay.whop.api-version-date:}") String versionDate,
			@Value("${relay.whop.timeout-seconds:30}") int timeoutSeconds) {
		this.objectMapper = objectMapper;
		this.baseUrl = stripTrailingSlash(baseUrl);
		this.versionDate = versionDate == null ? "" : versionDate.trim();
		this.timeout = Duration.ofSeconds(Math.max(5, timeoutSeconds));
		this.http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
	}

	public record WhopAccount(String id, String title) {
	}

	public record WhopUploadedFile(String id, String directUploadId) {
	}

	public record WhopProductRequest(
			String title,
			String headline,
			String description,
			String redirectPurchaseUrl,
			BigDecimal affiliatePercent,
			List<WhopUploadedFile> galleryImages,
			String accountId
	) {
		public WhopProductRequest(
				String title,
				String headline,
				String description,
				String redirectPurchaseUrl,
				BigDecimal affiliatePercent,
				List<WhopUploadedFile> galleryImages) {
			this(title, headline, description, redirectPurchaseUrl, affiliatePercent, galleryImages, null);
		}
	}

	public record WhopProduct(String id, String route, Boolean affiliateVerified) {
		public WhopProduct(String id, String route) {
			this(id, route, null);
		}
	}

	public record WhopPlan(String id, String purchaseUrl) {
	}

	public record WhopCheckout(String id, String purchaseUrl) {
	}

	/** {@code username} is null when the user has not chosen one. */
	public record WhopAffiliate(String id, String username) {
	}

	/** Whop answered with an error. The status tells a wrong value from a passing fault. */
	static class WhopStatusException extends BadGatewayException {
		private final int status;

		WhopStatusException(int status, String message) {
			super(message);
			this.status = status;
		}
	}

	public record WhopWebhook(String id, String secret) {
	}

	public record WhopUserAccess(boolean hasAccess, String accessLevel) {
	}

	public WhopAccount getCurrentAccount(String apiKey) {
		JsonNode node = call("GET", "/accounts/me", apiKey, null);
		String id = text(node, "id");
		if (id == null) {
			throw new BadGatewayException("Whop did not return an account for this API key.");
		}
		String title = text(node, "title");
		if (title == null) {
			title = text(node, "business_name");
		}
		return new WhopAccount(id, title);
	}

	/**
	 * Uploads an image via Whop's Files API: POST /files -> PUT presigned upload_url -> poll GET /files/{id}.
	 */
	public WhopUploadedFile uploadImage(String apiKey, String filename, String contentType, byte[] bytes) {
		if (bytes == null || bytes.length == 0) {
			throw new BusinessRuleException("Image file is empty and cannot be uploaded to Whop.");
		}
		if (bytes.length > MAX_UPLOAD_BYTES) {
			throw new BusinessRuleException("Image file exceeds Whop's 10 MB upload limit.");
		}
		String normalizedType = contentType == null ? "" : contentType.trim().toLowerCase(Locale.ROOT);
		if (!ALLOWED_IMAGE_TYPES.contains(normalizedType)) {
			throw new BusinessRuleException("Unsupported Whop gallery image type: " + normalizedType);
		}
		String safeFilename = (filename == null || filename.isBlank()) ? "image.png" : filename.trim();

		Map<String, Object> createBody = new LinkedHashMap<>();
		createBody.put("filename", safeFilename);
		createBody.put("content_type", normalizedType);

		JsonNode created = call("POST", "/files", apiKey, createBody);
		String fileId = text(created, "id");
		String uploadUrl = text(created, "upload_url");
		String directUploadId = text(created, "direct_upload_id");
		if (fileId == null || uploadUrl == null) {
			throw new BadGatewayException("Whop did not return a file id and upload URL.");
		}

		Map<String, String> uploadHeaders = new LinkedHashMap<>();
		JsonNode headersNode = created.path("upload_headers");
		if (headersNode.isObject()) {
			Iterator<Map.Entry<String, JsonNode>> fields = headersNode.fields();
			while (fields.hasNext()) {
				Map.Entry<String, JsonNode> entry = fields.next();
				if (entry.getValue() != null && entry.getValue().isValueNode()) {
					uploadHeaders.put(entry.getKey(), entry.getValue().asText());
				}
			}
		}

		putPresignedBytes(uploadUrl, normalizedType, uploadHeaders, bytes);
		waitForFileReady(apiKey, fileId);
		return new WhopUploadedFile(fileId, directUploadId);
	}

	public WhopProduct createProduct(String apiKey, String title, String headline, String redirectPurchaseUrl,
			BigDecimal affiliatePercent) {
		return createProduct(apiKey, new WhopProductRequest(
				title, headline, null, redirectPurchaseUrl, affiliatePercent, List.of()));
	}

	public WhopProduct createProduct(String apiKey, WhopProductRequest request) {
		Map<String, Object> body = buildProductPayload(request, true);
		JsonNode node = call("POST", "/products", apiKey, body);
		String id = text(node, "id");
		if (id == null) {
			throw new BadGatewayException("Whop did not return a product id.");
		}
		return new WhopProduct(id, publicRoute(node), verifyAffiliateReadback(node, request.affiliatePercent()));
	}

	public WhopProduct updateProduct(String apiKey, String productId, WhopProductRequest request) {
		Map<String, Object> body = buildProductPayload(request, false);
		JsonNode node = call("PATCH", "/products/" + encodeSegment(productId), apiKey, body);
		String id = text(node, "id");
		return new WhopProduct(
				id != null ? id : productId,
				publicRoute(node),
				verifyAffiliateReadback(node, request.affiliatePercent()));
	}

	public void updateProduct(String apiKey, String productId, Map<String, Object> fields) {
		call("PATCH", "/products/" + encodeSegment(productId), apiKey, fields);
	}

	/**
	 * Changes only the commission; whether the programme is on stays as it is. True when Whop answers with the
	 * new rate, false when it answers with another one, null when it does not say.
	 */
	public Boolean updateAffiliateRate(String apiKey, String productId, BigDecimal rate) {
		JsonNode node = call("PATCH", "/products/" + encodeSegment(productId), apiKey,
				Map.of("global_affiliate_percentage", rate));
		JsonNode saved = node.get("global_affiliate_percentage");
		return saved == null || !saved.isNumber() ? null : saved.decimalValue().compareTo(rate) == 0;
	}

	public String getProductDescription(String apiKey, String productId) {
		if (productId == null || productId.isBlank()) {
			return "";
		}
		JsonNode node = call("GET", "/products/" + encodeSegment(productId.trim()), apiKey, null);
		String description = text(node, "description");
		return description == null ? "" : description;
	}

	/** Creator-side payment, including {@code amount_after_fees} when the key can see it. */
	public JsonNode retrievePayment(String apiKey, String paymentId) {
		if (paymentId == null || paymentId.isBlank()) {
			throw new BusinessRuleException("Missing Whop payment id.");
		}
		return call("GET", "/payments/" + encodeSegment(paymentId.trim()), apiKey, null);
	}

	public java.util.Optional<WhopProduct> findProductById(String apiKey, String productId) {
		if (productId == null || productId.isBlank()) {
			return java.util.Optional.empty();
		}
		JsonNode node = call("GET", "/products/" + encodeSegment(productId.trim()), apiKey, null);
		String id = text(node, "id");
		if (id == null) {
			return java.util.Optional.empty();
		}
		return java.util.Optional.of(new WhopProduct(id, publicRoute(node), null));
	}

	/**
	 * Looks up an existing Whop product matching Relay's unique per-product {@code redirect_purchase_url}
	 * so a retry after a crash between {@code POST /products} and local DB save adopts the existing
	 * Whop product instead of creating a duplicate.
	 */
	public java.util.Optional<WhopProduct> findExistingProductByRedirectUrl(String apiKey, String redirectPurchaseUrl) {
		if (redirectPurchaseUrl == null || redirectPurchaseUrl.isBlank()) {
			return java.util.Optional.empty();
		}
		String target = redirectPurchaseUrl.trim();
		String cursor = null;
		for (int page = 0; page < 10; page++) {
			String path = (cursor == null || cursor.isBlank())
					? "/products?limit=50"
					: "/products?limit=50&after=" + encodeSegment(cursor);
			JsonNode node = call("GET", path, apiKey, null);
			JsonNode data = node.isArray() ? node : node.path("data");
			if (!data.isArray() || data.isEmpty()) {
				return java.util.Optional.empty();
			}
			for (JsonNode item : data) {
				if (item == null || !item.isObject()) {
					continue;
				}
				String id = text(item, "id");
				String redirect = text(item, "redirect_purchase_url");
				if (id != null && target.equals(redirect)) {
					return java.util.Optional.of(new WhopProduct(id, publicRoute(item), null));
				}
			}
			JsonNode pageInfo = node.path("page_info");
			boolean hasNext = pageInfo.path("has_next_page").asBoolean(false);
			String nextCursor = text(pageInfo, "end_cursor");
			if (!hasNext || nextCursor == null || nextCursor.equals(cursor)) {
				break;
			}
			cursor = nextCursor;
		}
		return java.util.Optional.empty();
	}

	public WhopPlan createPlan(
			String apiKey,
			String accountId,
			String productId,
			String title,
			BigDecimal price,
			String currency) {
		Map<String, Object> body = new LinkedHashMap<>();
		if (accountId != null && !accountId.isBlank()) {
			body.put("account_id", accountId.trim());
		}
		body.put("product_id", productId);
		body.put("billing_type", "one_time");
		body.put("release_method", "buy_now");
		body.put("visibility", "visible");
		body.put("currency", currency.toLowerCase(Locale.ROOT));
		body.put("initial_price", price);
		if (title != null && !title.isBlank()) {
			body.put("title", title.length() > 30 ? title.substring(0, 30) : title);
		}
		JsonNode node = call("POST", "/plans", apiKey, body);
		String id = text(node, "id");
		String purchaseUrl = text(node, "purchase_url");
		if (id == null || purchaseUrl == null) {
			throw new BadGatewayException("Whop did not return a checkout link for the plan.");
		}
		return new WhopPlan(id, purchaseUrl);
	}

	/** A second checkout link for a plan. Whop copies {@code metadata} to every payment made through it. */
	public WhopCheckout createCheckout(
			String apiKey,
			String accountId,
			String planId,
			String redirectUrl,
			Map<String, String> metadata) {
		return createCheckout(apiKey, accountId, planId, redirectUrl, metadata, null);
	}

	/** @param affiliateCode Whop username that earns the commission; null for none */
	public WhopCheckout createCheckout(
			String apiKey,
			String accountId,
			String planId,
			String redirectUrl,
			Map<String, String> metadata,
			String affiliateCode) {
		Map<String, Object> body = new LinkedHashMap<>();
		if (affiliateCode != null && !affiliateCode.isBlank()) {
			body.put("affiliate_code", affiliateCode.trim());
		}
		if (accountId != null && !accountId.isBlank()) {
			body.put("account_id", accountId.trim());
		}
		body.put("variant_id", planId);
		body.put("metadata", metadata);
		if (redirectUrl != null && !redirectUrl.isBlank()) {
			body.put("redirect_url", redirectUrl);
		}
		JsonNode node = call("POST", "/checkout_configurations", apiKey, body);
		String id = text(node, "id");
		String purchaseUrl = text(node, "purchase_url");
		if (id == null || purchaseUrl == null) {
			throw new BadGatewayException("Whop did not return a checkout link.");
		}
		return new WhopCheckout(id, purchaseUrl);
	}

	public JsonNode retrieveMembership(String apiKey, String membershipId) {
		return call("GET", "/memberships/" + encodeSegment(membershipId), apiKey, null);
	}

	/**
	 * Makes the Whop user with this email an affiliate of the account, or finds them when they already are.
	 * Empty only when Whop says there is no such user; every other error is thrown.
	 */
	public java.util.Optional<WhopAffiliate> createAffiliate(String apiKey, String accountId, String email) {
		Map<String, Object> body = new LinkedHashMap<>();
		body.put("account_id", accountId);
		body.put("user_identifier", email);
		try {
			JsonNode node = call("POST", "/affiliates", apiKey, body);
			String id = text(node, "id");
			if (id == null) {
				throw new BadGatewayException("Whop did not return an affiliate.");
			}
			return java.util.Optional.of(new WhopAffiliate(id, text(node.path("user"), "username")));
		}
		catch (WhopStatusException ex) {
			boolean noSuchUser = (ex.status == 400 || ex.status == 404 || ex.status == 422)
					&& NO_SUCH_USER.matcher(ex.getMessage()).find();
			if (noSuchUser) {
				return java.util.Optional.empty();
			}
			throw ex;
		}
	}

	/** False when the key may not see affiliates; Whop then leaves the affiliate out without an error. */
	public boolean canReadAffiliates(String apiKey, String accountId) {
		try {
			call("GET", "/product_affiliates?first=1&account_id=" + encodeSegment(accountId), apiKey, null);
			return true;
		}
		catch (BusinessRuleException ex) {
			return false;
		}
	}

	/**
	 * Looks up an existing visible one-time plan on Whop for {@code productId} matching the approved
	 * price and currency, so retrying after a failure between plan creation and local save does not
	 * create a duplicate plan.
	 */
	public java.util.Optional<WhopPlan> findExistingOneTimePlan(
			String apiKey,
			String accountId,
			String productId,
			BigDecimal price,
			String currency) {
		if (productId == null || productId.isBlank() || price == null || currency == null || currency.isBlank()) {
			return java.util.Optional.empty();
		}
		// Whop requires account_id on GET /plans (HTTP 400 "account_id is required" without it);
		// the product filter is the array param product_ids.
		StringBuilder path = new StringBuilder("/plans?product_ids%5B%5D=").append(encodeSegment(productId.trim()));
		if (accountId != null && !accountId.isBlank()) {
			path.append("&account_id=").append(encodeSegment(accountId.trim()));
		}
		JsonNode node = call("GET", path.toString(), apiKey, null);
		JsonNode data = node.isArray() ? node : node.path("data");
		if (!data.isArray()) {
			return java.util.Optional.empty();
		}
		String targetCurrency = currency.trim().toLowerCase(Locale.ROOT);
		for (JsonNode item : data) {
			if (item == null || !item.isObject()) {
				continue;
			}
			String id = text(item, "id");
			String purchaseUrl = text(item, "purchase_url");
			if (id == null || purchaseUrl == null) {
				continue;
			}
			String itemProductId = text(item.path("product"), "id");
			if (itemProductId != null && !productId.trim().equals(itemProductId)) {
				continue;
			}
			String billingType = text(item, "billing_type");
			String visibility = text(item, "visibility");
			String itemCurrency = text(item, "currency");
			JsonNode initialPrice = item.get("initial_price");
			if (billingType != null && !"one_time".equalsIgnoreCase(billingType)) {
				continue;
			}
			if (visibility != null && !"visible".equalsIgnoreCase(visibility)) {
				continue;
			}
			if (itemCurrency != null && !targetCurrency.equalsIgnoreCase(itemCurrency)) {
				continue;
			}
			if (initialPrice != null && initialPrice.isNumber()
					&& initialPrice.decimalValue().compareTo(price) == 0) {
				return java.util.Optional.of(new WhopPlan(id, purchaseUrl));
			}
		}
		return java.util.Optional.empty();
	}

	public WhopWebhook createWebhook(String apiKey, String url, String title, List<String> events) {
		Map<String, Object> body = new LinkedHashMap<>();
		body.put("url", url);
		body.put("title", title);
		body.put("events", events);
		JsonNode node = call("POST", "/webhooks", apiKey, body);
		String id = text(node, "id");
		String secret = text(node, "webhook_secret");
		if (id == null || secret == null) {
			throw new BadGatewayException("Whop did not return a webhook signing secret.");
		}
		return new WhopWebhook(id, secret);
	}

	public void deleteWebhook(String apiKey, String webhookId) {
		call("DELETE", "/webhooks/" + encodeSegment(webhookId), apiKey, null);
	}

	/**
	 * Checks whether a verified Whop user holds active access to a Whop product (or resource).
	 * Endpoint: GET /api/v1/users/{id}/access/{resource_id}
	 */
	public WhopUserAccess checkUserAccess(String apiKey, String whopUserId, String resourceId) {
		if (whopUserId == null || whopUserId.isBlank() || resourceId == null || resourceId.isBlank()) {
			throw new BusinessRuleException("Buyer identity and product id are required for access verification.");
		}
		String path = "/users/" + encodeSegment(whopUserId.trim()) + "/access/" + encodeSegment(resourceId.trim());
		JsonNode node = call("GET", path, apiKey, null);
		JsonNode hasAccessNode = node.get("has_access");
		if (hasAccessNode == null || !hasAccessNode.isBoolean()) {
			throw new BadGatewayException("Whop access check did not return a valid entitlement status.");
		}
		return new WhopUserAccess(hasAccessNode.asBoolean(), text(node, "access_level"));
	}

	private Map<String, Object> buildProductPayload(WhopProductRequest request, boolean includeVisibility) {
		Map<String, Object> body = new LinkedHashMap<>();
		if (request.accountId() != null && !request.accountId().isBlank()) {
			body.put("account_id", request.accountId().trim());
		}
		if (request.title() != null && !request.title().isBlank()) {
			body.put("title", request.title().trim());
		}
		if (request.headline() != null && !request.headline().isBlank()) {
			body.put("headline", request.headline().trim());
		}
		if (request.description() != null && !request.description().isBlank()) {
			body.put("description", request.description().trim());
		}
		if (includeVisibility) {
			body.put("visibility", "visible");
		}
		if (request.redirectPurchaseUrl() != null && !request.redirectPurchaseUrl().isBlank()) {
			body.put("redirect_purchase_url", request.redirectPurchaseUrl().trim());
		}
		if (request.galleryImages() != null && !request.galleryImages().isEmpty()) {
			List<Map<String, Object>> gallery = new ArrayList<>();
			for (WhopUploadedFile img : request.galleryImages()) {
				if (img == null || img.id() == null || img.id().isBlank()) {
					continue;
				}
				Map<String, Object> entry = new LinkedHashMap<>();
				entry.put("id", img.id());
				if (img.directUploadId() != null && !img.directUploadId().isBlank()) {
					entry.put("direct_upload_id", img.directUploadId());
				}
				gallery.add(entry);
				if (gallery.size() >= 8) {
					break;
				}
			}
			if (!gallery.isEmpty()) {
				body.put("gallery_images", gallery);
			}
		}

		// Explicit affiliate settings: for 0%, explicitly disable both global and member affiliates
		// rather than relying on omission; for > 0%, enable global affiliate at the requested rate
		// and explicitly disable member affiliates so state is unambiguous.
		BigDecimal rate = request.affiliatePercent() != null ? request.affiliatePercent() : BigDecimal.ZERO;
		if (rate.signum() > 0) {
			body.put("global_affiliate_status", "enabled");
			body.put("global_affiliate_percentage", rate);
			body.put("member_affiliate_status", "disabled");
		}
		else {
			body.put("global_affiliate_status", "disabled");
			body.put("member_affiliate_status", "disabled");
		}
		return body;
	}

	/**
	 * Public page route for a Whop product: {@code <shop>/<product>}. Whop's {@code route} is only the
	 * product slug; the shop slug lives in the embedded {@code account.route} (falling back to
	 * {@code company.route} when {@code account} is absent). Never guess the shop slug from a title.
	 * Returns only the product slug when no shop slug is present, and null when {@code route} is missing.
	 * A route that already contains "/" is kept as-is (after trimming/slash stripping).
	 */
	private static String publicRoute(JsonNode node) {
		if (node == null || !node.isObject()) {
			return null;
		}
		String route = stripSlashes(text(node, "route"));
		if (route == null) {
			return null;
		}
		if (route.contains("/")) {
			return route;
		}
		String shop = stripSlashes(text(node.path("account"), "route"));
		if (shop == null) {
			shop = stripSlashes(text(node.path("company"), "route"));
		}
		return shop == null ? route : shop + "/" + route;
	}

	private static String stripSlashes(String value) {
		if (value == null) {
			return null;
		}
		String cleaned = value.trim();
		while (cleaned.startsWith("/")) {
			cleaned = cleaned.substring(1);
		}
		while (cleaned.endsWith("/")) {
			cleaned = cleaned.substring(0, cleaned.length() - 1);
		}
		return cleaned.isEmpty() ? null : cleaned;
	}

	private static Boolean verifyAffiliateReadback(JsonNode node, BigDecimal requestedRate) {
		if (node == null || !node.isObject()) {
			return null;
		}
		String globalStatus = text(node, "global_affiliate_status");
		String memberStatus = text(node, "member_affiliate_status");
		if (globalStatus == null) {
			return null;
		}
		BigDecimal rate = requestedRate != null ? requestedRate : BigDecimal.ZERO;
		if (rate.signum() <= 0) {
			boolean globalDisabled = "disabled".equalsIgnoreCase(globalStatus);
			boolean memberDisabled = memberStatus == null || "disabled".equalsIgnoreCase(memberStatus);
			return globalDisabled && memberDisabled;
		}
		if (!"enabled".equalsIgnoreCase(globalStatus)) {
			return false;
		}
		JsonNode pctNode = node.get("global_affiliate_percentage");
		if (pctNode == null || !pctNode.isNumber()) {
			return null;
		}
		return pctNode.decimalValue().compareTo(rate) == 0;
	}

	private void putPresignedBytes(String uploadUrl, String contentType, Map<String, String> uploadHeaders, byte[] bytes) {
		try {
			HttpRequest.Builder builder = HttpRequest.newBuilder()
					.uri(URI.create(uploadUrl))
					.timeout(timeout)
					.PUT(HttpRequest.BodyPublishers.ofByteArray(bytes));
			boolean hasContentType = false;
			for (Map.Entry<String, String> entry : uploadHeaders.entrySet()) {
				if ("content-type".equalsIgnoreCase(entry.getKey())) {
					hasContentType = true;
				}
				builder.header(entry.getKey(), entry.getValue());
			}
			if (!hasContentType) {
				builder.header("Content-Type", contentType);
			}
			HttpResponse<String> response = http.send(builder.build(),
					HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
			int status = response.statusCode();
			if (status < 200 || status >= 300) {
				log.warn("Whop presigned file PUT failed with HTTP {}", status);
				throw new BadGatewayException("Could not upload listing image to Whop storage (HTTP " + status + ").");
			}
		}
		catch (BadGatewayException ex) {
			throw ex;
		}
		catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			throw new BadGatewayException("Image upload to Whop was interrupted.");
		}
		catch (IOException | RuntimeException ex) {
			log.warn("Whop presigned file PUT failed: {}", ex.getClass().getSimpleName());
			throw new BadGatewayException("Could not upload listing image to Whop storage.");
		}
	}

	private void waitForFileReady(String apiKey, String fileId) {
		for (int attempt = 0; attempt < MAX_FILE_POLL_ATTEMPTS; attempt++) {
			JsonNode node = call("GET", "/files/" + encodeSegment(fileId), apiKey, null);
			String uploadStatus = text(node, "upload_status");
			if (uploadStatus == null || "ready".equalsIgnoreCase(uploadStatus) || "uploaded".equalsIgnoreCase(uploadStatus)) {
				return;
			}
			if ("failed".equalsIgnoreCase(uploadStatus) || "error".equalsIgnoreCase(uploadStatus)) {
				throw new BadGatewayException("Whop failed to process the uploaded listing image.");
			}
			if (attempt + 1 < MAX_FILE_POLL_ATTEMPTS) {
				try {
					Thread.sleep(FILE_POLL_DELAY_MS);
				}
				catch (InterruptedException ex) {
					Thread.currentThread().interrupt();
					throw new BadGatewayException("Waiting for Whop image processing was interrupted.");
				}
			}
		}
		throw new BadGatewayException("Whop took too long to process the uploaded listing image.");
	}

	private JsonNode call(String method, String path, String apiKey, Object body) {
		if (apiKey == null || apiKey.isBlank()) {
			throw new BusinessRuleException("Connect your Whop account first.");
		}
		try {
			HttpRequest.Builder builder = HttpRequest.newBuilder()
					.uri(URI.create(baseUrl + path))
					.timeout(timeout)
					.header("Authorization", "Bearer " + apiKey.trim())
					.header("Accept", "application/json");
			if (!versionDate.isEmpty()) {
				builder.header("Api-Version-Date", versionDate);
			}
			if (body != null) {
				builder.header("Content-Type", "application/json");
				builder.method(method, HttpRequest.BodyPublishers.ofString(
						objectMapper.writeValueAsString(body), StandardCharsets.UTF_8));
			}
			else {
				builder.method(method, HttpRequest.BodyPublishers.noBody());
			}
			HttpResponse<String> response = http.send(builder.build(),
					HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
			int status = response.statusCode();
			if (status == 401 || status == 403) {
				throw new BusinessRuleException(
						"Whop rejected this API key. Check it is for the right account and has product, plan, file, member-access and webhook permissions.");
			}
			if (status < 200 || status >= 300) {
				log.warn("Whop {} {} failed with HTTP {}", method, path, status);
				throw new WhopStatusException(status, "Whop returned an error (HTTP " + status + "): "
						+ errorMessage(response.body()));
			}
			String payload = response.body();
			if (payload == null || payload.isBlank()) {
				return objectMapper.createObjectNode();
			}
			return objectMapper.readTree(payload);
		}
		catch (BusinessRuleException | BadGatewayException ex) {
			throw ex;
		}
		catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			throw new BadGatewayException("Request to Whop was interrupted.");
		}
		catch (IOException | RuntimeException ex) {
			log.warn("Whop {} {} failed: {}", method, path, ex.getClass().getSimpleName());
			throw new BadGatewayException("Could not reach Whop. Try again in a moment.");
		}
	}

	private String errorMessage(String body) {
		if (body == null || body.isBlank()) {
			return "no details";
		}
		try {
			JsonNode node = objectMapper.readTree(body);
			String message = text(node, "message");
			if (message == null && node.path("error").isObject()) {
				message = text(node.path("error"), "message");
			}
			if (message == null) {
				message = text(node, "error");
			}
			if (message != null) {
				return truncate(message);
			}
		}
		catch (IOException ignored) {
			// fall through to raw body
		}
		return truncate(body);
	}

	private static String encodeSegment(String raw) {
		return URLEncoder.encode(raw == null ? "" : raw.trim(), StandardCharsets.UTF_8).replace("+", "%20");
	}

	private static String truncate(String value) {
		String single = value.replaceAll("\\s+", " ").trim();
		return single.length() > ERROR_BODY_LIMIT ? single.substring(0, ERROR_BODY_LIMIT) + "…" : single;
	}

	private static String text(JsonNode node, String field) {
		JsonNode value = node == null ? null : node.get(field);
		if (value == null || value.isNull() || !value.isValueNode()) {
			return null;
		}
		String text = value.asText();
		return text == null || text.isBlank() ? null : text;
	}

	private static String stripTrailingSlash(String url) {
		String trimmed = url == null ? "" : url.trim();
		return trimmed.endsWith("/") ? trimmed.substring(0, trimmed.length() - 1) : trimmed;
	}
}
