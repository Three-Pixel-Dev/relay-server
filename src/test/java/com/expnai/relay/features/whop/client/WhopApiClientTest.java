package com.expnai.relay.features.whop.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.expnai.relay.common.exception.BadGatewayException;
import com.expnai.relay.common.exception.BusinessRuleException;
import com.expnai.relay.features.whop.client.WhopApiClient.WhopProductRequest;
import com.expnai.relay.features.whop.client.WhopApiClient.WhopUploadedFile;
import com.expnai.relay.features.whop.client.WhopApiClient.WhopUserAccess;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;

class WhopApiClientTest {

	private record Seen(String method, String path, String auth, String version, String body, String query) {
	}

	private record MockReply(int status, String body) {
	}

	private final ObjectMapper mapper = new ObjectMapper();
	private final List<Seen> seen = new CopyOnWriteArrayList<>();
	private HttpServer server;
	private WhopApiClient client;
	private volatile Function<Seen, MockReply> responder = req -> new MockReply(200, "{}");

	@BeforeEach
	void start() throws IOException {
		server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		server.createContext("/", exchange -> {
			String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
			Seen req = new Seen(
					exchange.getRequestMethod(),
					exchange.getRequestURI().getPath(),
					exchange.getRequestHeaders().getFirst("Authorization"),
					exchange.getRequestHeaders().getFirst("Api-Version-Date"),
					body,
					String.valueOf(exchange.getRequestURI().getRawQuery()));
			seen.add(req);
			MockReply reply = responder.apply(req);
			byte[] bytes = reply.body().getBytes(StandardCharsets.UTF_8);
			exchange.getResponseHeaders().add("Content-Type", "application/json");
			exchange.sendResponseHeaders(reply.status(), bytes.length == 0 ? -1 : bytes.length);
			if (bytes.length > 0) {
				exchange.getResponseBody().write(bytes);
			}
			exchange.close();
		});
		server.start();
		client = new WhopApiClient(mapper, "http://127.0.0.1:" + server.getAddress().getPort() + "/api/v1/", "2026-11-20", 10);
	}

	@AfterEach
	void stop() {
		server.stop(0);
	}

	@Test
	void getsAccountWithBearerKeyAndVersionHeader() {
		responder = req -> new MockReply(200, "{\"id\":\"biz_123\",\"title\":\"Acme\"}");
		WhopApiClient.WhopAccount account = client.getCurrentAccount("  key-123456  ");
		assertEquals("biz_123", account.id());
		assertEquals("Acme", account.title());
		Seen call = seen.get(0);
		assertEquals("GET", call.method());
		assertEquals("/api/v1/accounts/me", call.path());
		assertEquals("Bearer key-123456", call.auth());
		assertEquals("2026-11-20", call.version());
	}

	@Test
	void createAffiliateReadsTheUsername() throws Exception {
		responder = req -> new MockReply(200, "{\"id\":\"aff_1\",\"user\":{\"id\":\"user_1\",\"username\":\"anna\"}}");
		assertEquals("anna", client.createAffiliate("key-123456", "biz_1", "anna@mail.com").orElseThrow().username());
		assertEquals("/api/v1/affiliates", seen.get(0).path());
		JsonNode body = mapper.readTree(seen.get(0).body());
		assertEquals("biz_1", body.get("account_id").asText());
		assertEquals("anna@mail.com", body.get("user_identifier").asText());
	}

	@Test
	void onlyAMissingUserMeansNoAccount() {
		responder = req -> new MockReply(404, "{\"error\":{\"message\":\"User not found\"}}");
		assertTrue(client.createAffiliate("key-123456", "biz_1", "a@b.co").isEmpty());

		for (MockReply reply : List.of(
				new MockReply(404, "{\"error\":{\"message\":\"Company not found\"}}"),
				new MockReply(422, "{\"error\":{\"message\":\"User cannot be an affiliate\"}}"),
				new MockReply(429, "{\"error\":{\"message\":\"Too many requests for this user\"}}"),
				new MockReply(500, "{\"error\":{\"message\":\"User not found\"}}"))) {
			responder = req -> reply;
			assertThrows(BadGatewayException.class, () -> client.createAffiliate("key-123456", "biz_1", "a@b.co"));
		}
		responder = req -> new MockReply(403, "{}");
		assertThrows(BusinessRuleException.class, () -> client.createAffiliate("key-123456", "biz_1", "a@b.co"));
	}

	@Test
	void theCommissionChangesAloneAndIsReadBack() throws Exception {
		responder = req -> new MockReply(200, "{\"id\":\"prod_1\",\"global_affiliate_percentage\":40.0}");
		assertEquals(Boolean.TRUE, client.updateAffiliateRate("key-123456", "prod_1", new BigDecimal("40.00")));
		assertEquals("PATCH", seen.get(0).method());
		assertEquals("/api/v1/products/prod_1", seen.get(0).path());
		JsonNode body = mapper.readTree(seen.get(0).body());
		assertEquals(1, body.size());
		assertEquals(40, body.get("global_affiliate_percentage").asInt());
		assertEquals(Boolean.FALSE, client.updateAffiliateRate("key-123456", "prod_1", new BigDecimal("50.00")));
		responder = req -> new MockReply(200, "{\"id\":\"prod_1\"}");
		assertNull(client.updateAffiliateRate("key-123456", "prod_1", new BigDecimal("50.00")));
	}

	@Test
	void aCheckoutCanNameTheAffiliate() throws Exception {
		responder = req -> new MockReply(200, "{\"id\":\"ch_1\",\"purchase_url\":\"https://whop.com/c/1\"}");
		client.createCheckout("key-123456", "biz_1", "plan_1", null, java.util.Map.of("relay_creator", "8"), "anna");
		client.createCheckout("key-123456", "biz_1", "plan_1", null, java.util.Map.of());
		assertEquals("anna", mapper.readTree(seen.get(0).body()).get("affiliate_code").asText());
		assertNull(mapper.readTree(seen.get(1).body()).get("affiliate_code"));
	}

	@Test
	void createsProductWithDescriptionGalleryAndExplicitDisabledAffiliatesForZero() throws Exception {
		responder = req -> new MockReply(200,
				"{\"id\":\"prod_1\",\"route\":\"acme\",\"global_affiliate_status\":\"disabled\",\"member_affiliate_status\":\"disabled\"}");
		WhopApiClient.WhopProduct product = client.createProduct(
				"key-123456",
				new WhopProductRequest(
						"Wi-Fi Blueprint",
						"Fast setup",
						"Full guide\n\nWhat's inside:\n- Step 1",
						"https://api.example.com/api/public/deliveries/tok",
						BigDecimal.ZERO,
						List.of(new WhopUploadedFile("file_cover", "du_1"), new WhopUploadedFile("file_sample", null))));

		assertEquals("prod_1", product.id());
		assertEquals(Boolean.TRUE, product.affiliateVerified());
		JsonNode body = mapper.readTree(seen.get(0).body());
		assertEquals("/api/v1/products", seen.get(0).path());
		assertEquals("Wi-Fi Blueprint", body.get("title").asText());
		assertEquals("Fast setup", body.get("headline").asText());
		assertTrue(body.get("description").asText().contains("What's inside:"));
		assertEquals("visible", body.get("visibility").asText());
		assertEquals("disabled", body.get("global_affiliate_status").asText());
		assertEquals("disabled", body.get("member_affiliate_status").asText());
		assertNull(body.get("global_affiliate_percentage"));
		assertEquals(2, body.get("gallery_images").size());
		assertEquals("file_cover", body.get("gallery_images").get(0).get("id").asText());
		assertEquals("du_1", body.get("gallery_images").get(0).get("direct_upload_id").asText());
		assertEquals("file_sample", body.get("gallery_images").get(1).get("id").asText());
	}

	@Test
	void createsProductWithPositiveAffiliateAndVerifiesReadback() throws Exception {
		responder = req -> new MockReply(200,
				"{\"id\":\"prod_2\",\"route\":\"acme\",\"global_affiliate_status\":\"enabled\",\"global_affiliate_percentage\":20}");
		WhopApiClient.WhopProduct product = client.createProduct(
				"key-123456", "Wi-Fi Blueprint", "Fast", "https://api.example.com/api/public/deliveries/tok",
				new BigDecimal("20"));
		assertEquals("prod_2", product.id());
		assertEquals(Boolean.TRUE, product.affiliateVerified());
		JsonNode body = mapper.readTree(seen.get(0).body());
		assertEquals("enabled", body.get("global_affiliate_status").asText());
		assertEquals(20, body.get("global_affiliate_percentage").asInt());
		assertEquals("disabled", body.get("member_affiliate_status").asText());
	}

	@Test
	void affiliateVerifiedIsNullWhenWhopOmitsAffiliateFieldsInResponse() {
		responder = req -> new MockReply(200, "{\"id\":\"prod_3\",\"route\":\"acme\"}");
		WhopApiClient.WhopProduct product = client.createProduct(
				"key-123456", "Wi-Fi Blueprint", "Fast", null, BigDecimal.ZERO);
		assertNull(product.affiliateVerified());
	}

	@Test
	void uploadsImageViaFilesApiPresignedPutAndReadinessPoll() {
		String uploadUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/presigned-upload/file_9";
		AtomicInteger pollCount = new AtomicInteger(0);
		responder = req -> {
			if ("POST".equals(req.method()) && "/api/v1/files".equals(req.path())) {
				return new MockReply(200,
						"{\"id\":\"file_9\",\"direct_upload_id\":\"du_9\",\"upload_url\":\"" + uploadUrl + "\"}");
			}
			if ("PUT".equals(req.method()) && "/presigned-upload/file_9".equals(req.path())) {
				assertNull(req.auth(), "Whop API key must never be sent to presigned storage URL");
				return new MockReply(200, "");
			}
			if ("GET".equals(req.method()) && "/api/v1/files/file_9".equals(req.path())) {
				String st = pollCount.incrementAndGet() == 1 ? "processing" : "ready";
				return new MockReply(200, "{\"id\":\"file_9\",\"upload_status\":\"" + st + "\"}");
			}
			return new MockReply(404, "{}");
		};

		WhopUploadedFile uploaded = client.uploadImage("key-123456", "cover.png", "image/png", new byte[] { 1, 2, 3, 4 });
		assertEquals("file_9", uploaded.id());
		assertEquals("du_9", uploaded.directUploadId());
		assertEquals(4, seen.size());
	}

	@Test
	void rejectsUnsupportedImageTypeAndEmptyBytesBeforeCallingWhop() {
		assertThrows(BusinessRuleException.class,
				() -> client.uploadImage("key-123456", "cover.svg", "image/svg+xml", new byte[] { 1, 2 }));
		assertThrows(BusinessRuleException.class,
				() -> client.uploadImage("key-123456", "cover.png", "image/png", new byte[0]));
		assertEquals(0, seen.size());
	}

	@Test
	void checksUserAccessViaDocumentedEndpoint() {
		responder = req -> new MockReply(200, "{\"has_access\":true,\"access_level\":\"customer\"}");
		WhopUserAccess access = client.checkUserAccess("key-123456", "user_abc", "prod_xyz");
		assertTrue(access.hasAccess());
		assertEquals("customer", access.accessLevel());
		assertEquals("GET", seen.get(0).method());
		assertEquals("/api/v1/users/user_abc/access/prod_xyz", seen.get(0).path());
	}

	@Test
	void checksUserAccessDenied() {
		responder = req -> new MockReply(200, "{\"has_access\":false,\"access_level\":\"no_access\"}");
		WhopUserAccess access = client.checkUserAccess("key-123456", "user_abc", "prod_xyz");
		assertFalse(access.hasAccess());
	}

	@Test
	void createsOneTimePlanAndReturnsCheckoutLink() throws Exception {
		responder = req -> new MockReply(200, "{\"id\":\"plan_1\",\"purchase_url\":\"https://whop.com/checkout/plan_1\"}");
		WhopApiClient.WhopPlan plan = client.createPlan(
				"key-123456", "biz_1", "prod_1", "A very long plan title that exceeds thirty characters", new BigDecimal("29.00"), "USD");
		assertEquals("https://whop.com/checkout/plan_1", plan.purchaseUrl());
		JsonNode body = mapper.readTree(seen.get(0).body());
		assertEquals("one_time", body.get("billing_type").asText());
		assertEquals("buy_now", body.get("release_method").asText());
		assertEquals("usd", body.get("currency").asText());
		assertEquals(29.0, body.get("initial_price").asDouble());
		assertEquals("prod_1", body.get("product_id").asText());
		assertEquals("biz_1", body.get("account_id").asText());
		assertTrue(body.get("title").asText().length() <= 30);
	}

	@Test
	void findsExistingMatchingOneTimePlanToAvoidDuplicates() {
		responder = req -> new MockReply(200,
				"{\"data\":[{\"id\":\"plan_existing\",\"purchase_url\":\"https://whop.com/checkout/plan_existing\",\"billing_type\":\"one_time\",\"visibility\":\"visible\",\"currency\":\"usd\",\"initial_price\":29.00}]}");
		var found = client.findExistingOneTimePlan("key-123456", "biz_1", "prod_1", new BigDecimal("29.00"), "USD");
		assertTrue(found.isPresent());
		assertEquals("plan_existing", found.get().id());
		assertEquals("GET", seen.get(0).method());
		assertEquals("/api/v1/plans", seen.get(0).path());
		assertTrue(seen.get(0).query().contains("account_id=biz_1"));
		assertTrue(seen.get(0).query().contains("product_ids%5B%5D=prod_1") || seen.get(0).query().contains("product_ids[]=prod_1"));
	}

	@Test
	void findsExistingProductByRedirectUrlToAvoidDuplicates() {
		responder = req -> new MockReply(200,
				"{\"data\":[{\"id\":\"prod_recovered\",\"route\":\"wifi\",\"redirect_purchase_url\":\"https://api.example.com/api/public/deliveries/tok_1\"}]}");
		var found = client.findExistingProductByRedirectUrl(
				"key-123456", "https://api.example.com/api/public/deliveries/tok_1");
		assertTrue(found.isPresent());
		assertEquals("prod_recovered", found.get().id());
		assertEquals("GET", seen.get(0).method());
		assertEquals("/api/v1/products", seen.get(0).path());
	}

	@Test
	void createsWebhookAndReturnsSecret() {
		responder = req -> new MockReply(200, "{\"id\":\"hook_1\",\"webhook_secret\":\"ws_abc\"}");
		WhopApiClient.WhopWebhook webhook = client.createWebhook(
				"key-123456", "https://api.example.com/api/webhooks/whop/tok", "Relay sales", List.of("payment.succeeded"));
		assertEquals("hook_1", webhook.id());
		assertEquals("ws_abc", webhook.secret());
	}

	@Test
	void rejectedKeyBecomesBusinessRuleError() {
		responder = req -> new MockReply(401, "{\"message\":\"nope\"}");
		assertThrows(BusinessRuleException.class, () -> client.getCurrentAccount("key-123456"));
	}

	@Test
	void serverErrorBecomesBadGatewayWithoutLeakingKey() {
		responder = req -> new MockReply(500, "{\"message\":\"boom\"}");
		BadGatewayException error = assertThrows(BadGatewayException.class,
				() -> client.createProduct("secret-key-xyz", "T", null, null, null));
		assertTrue(error.getMessage().contains("boom"));
		assertTrue(!error.getMessage().contains("secret-key-xyz"));
	}

	@Test
	void createProductUsesAccountRouteAsShopSegment() {
		responder = req -> new MockReply(200,
				"{\"id\":\"prod_shop\",\"route\":\"the-borderless-wedding-gift-guide\",\"account\":{\"id\":\"biz_1\",\"route\":\"vinn-s-shop\",\"title\":\"Vinn's Shop\"}}");
		WhopApiClient.WhopProduct product = client.createProduct("key-123456", "T", null, null, BigDecimal.ZERO);
		assertEquals("vinn-s-shop/the-borderless-wedding-gift-guide", product.route());
	}

	@Test
	void createProductFallsBackToCompanyRouteWhenAccountAbsent() {
		responder = req -> new MockReply(200,
				"{\"id\":\"prod_co\",\"route\":\"wifi\",\"company\":{\"id\":\"biz_1\",\"route\":\"acme-shop\"}}");
		WhopApiClient.WhopProduct product = client.createProduct("key-123456", "T", null, null, BigDecimal.ZERO);
		assertEquals("acme-shop/wifi", product.route());
	}

	@Test
	void createProductKeepsBareRouteWhenAccountMissingOrNull() {
		responder = req -> new MockReply(200, "{\"id\":\"prod_bare\",\"route\":\"wifi\"}");
		assertEquals("wifi", client.createProduct("key-123456", "T", null, null, BigDecimal.ZERO).route());

		responder = req -> new MockReply(200, "{\"id\":\"prod_null\",\"route\":\"wifi\",\"account\":null}");
		assertEquals("wifi", client.createProduct("key-123456", "T", null, null, BigDecimal.ZERO).route());
	}

	@Test
	void createProductTrimsAndStripsSlashesFromRouteAndShop() {
		responder = req -> new MockReply(200,
				"{\"id\":\"prod_slash\",\"route\":\" /wifi/ \",\"account\":{\"route\":\"/acme-shop/\"}}");
		assertEquals("acme-shop/wifi", client.createProduct("key-123456", "T", null, null, BigDecimal.ZERO).route());
	}

	@Test
	void createProductReturnsNullRouteWhenRouteMissing() {
		responder = req -> new MockReply(200, "{\"id\":\"prod_noroute\",\"account\":{\"route\":\"acme-shop\"}}");
		assertNull(client.createProduct("key-123456", "T", null, null, BigDecimal.ZERO).route());
	}

	@Test
	void createProductKeepsRouteThatAlreadyContainsSlash() {
		responder = req -> new MockReply(200,
				"{\"id\":\"prod_full\",\"route\":\"/acme-shop/wifi/\",\"account\":{\"route\":\"other-shop\"}}");
		assertEquals("acme-shop/wifi", client.createProduct("key-123456", "T", null, null, BigDecimal.ZERO).route());
	}

	@Test
	void updateProductUsesAccountRoute() {
		responder = req -> new MockReply(200,
				"{\"id\":\"prod_upd\",\"route\":\"wifi\",\"account\":{\"route\":\"acme-shop\"}}");
		WhopApiClient.WhopProduct product = client.updateProduct("key-123456", "prod_upd",
				new WhopProductRequest("T", null, null, null, BigDecimal.ZERO, List.of()));
		assertEquals("acme-shop/wifi", product.route());
		assertEquals("PATCH", seen.get(0).method());
		assertEquals("/api/v1/products/prod_upd", seen.get(0).path());
	}

	@Test
	void findProductByIdUsesAccountRoute() {
		responder = req -> new MockReply(200,
				"{\"id\":\"prod_1\",\"route\":\"wifi\",\"account\":{\"route\":\"acme-shop\"}}");
		var found = client.findProductById("key-123456", "prod_1");
		assertTrue(found.isPresent());
		assertEquals("acme-shop/wifi", found.get().route());
	}

	@Test
	void findExistingProductByRedirectUrlUsesAccountRoute() {
		responder = req -> new MockReply(200,
				"{\"data\":[{\"id\":\"prod_rec\",\"route\":\"wifi\",\"redirect_purchase_url\":\"https://api.example.com/api/public/deliveries/tok_1\",\"account\":{\"route\":\"acme-shop\"}}]}");
		var found = client.findExistingProductByRedirectUrl(
				"key-123456", "https://api.example.com/api/public/deliveries/tok_1");
		assertTrue(found.isPresent());
		assertEquals("acme-shop/wifi", found.get().route());
	}

	@Test
	void retrievesPaymentById() {
		responder = req -> new MockReply(200, "{\"id\":\"pay_1\",\"amount_after_fees\":{\"amount\":\"0.57\",\"currency\":\"usd\"}}");
		JsonNode payment = client.retrievePayment("key-123456", "pay_1");
		assertEquals("0.57", payment.path("amount_after_fees").path("amount").asText());
		assertEquals("GET", seen.get(0).method());
		assertEquals("/api/v1/payments/pay_1", seen.get(0).path());
		assertEquals("Bearer key-123456", seen.get(0).auth());
	}

	@Test
	void missingKeyIsRejectedBeforeAnyRequest() {
		assertThrows(BusinessRuleException.class, () -> client.getCurrentAccount(" "));
		assertEquals(0, seen.size());
	}
}
