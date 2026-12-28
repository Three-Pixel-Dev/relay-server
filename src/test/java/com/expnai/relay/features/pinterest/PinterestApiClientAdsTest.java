package com.expnai.relay.features.pinterest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.expnai.relay.common.exception.BusinessRuleException;
import com.expnai.relay.features.pinterest.PinterestApiClient.CampaignInfo;
import com.expnai.relay.features.pinterest.config.PinterestProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

class PinterestApiClientAdsTest {

	private HttpServer server;
	private PinterestApiClient client;
	private final ObjectMapper mapper = new ObjectMapper();

	@BeforeEach
	void setUp() throws IOException {
		server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		server.start();
		PinterestProperties props = new PinterestProperties();
		props.setApiBaseUrl("http://127.0.0.1:" + server.getAddress().getPort());
		client = new PinterestApiClient(props, mapper);
	}

	@AfterEach
	void tearDown() {
		if (server != null) {
			server.stop(0);
		}
	}

	private static void respond(HttpExchange ex, int status, String json) throws IOException {
		byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
		ex.getResponseHeaders().set("Content-Type", "application/json");
		ex.sendResponseHeaders(status, bytes.length);
		try (OutputStream os = ex.getResponseBody()) {
			os.write(bytes);
		}
	}

	@Test
	void createCappedCampaignSendsNonCboWithLifetimeCapOnly() throws Exception {
		AtomicReference<String> method = new AtomicReference<>();
		AtomicReference<String> body = new AtomicReference<>();
		server.createContext("/ad_accounts/acc-1/campaigns", ex -> {
			method.set(ex.getRequestMethod());
			body.set(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
			respond(ex, 200, "{\"items\":[{\"data\":{\"id\":\"camp-1\"},\"exceptions\":[]}]}");
		});

		String id = client.createCappedCampaign("tok", "acc-1", "RelayGuy paid test 5", 50_000_000L);

		assertEquals("camp-1", id);
		assertEquals("POST", method.get());
		JsonNode item = mapper.readTree(body.get()).get(0);
		assertEquals("acc-1", item.get("ad_account_id").asText());
		assertEquals("RelayGuy paid test 5", item.get("name").asText());
		assertEquals("CONSIDERATION", item.get("objective_type").asText());
		assertEquals("PAUSED", item.get("status").asText());
		assertFalse(item.get("is_campaign_budget_optimization").asBoolean());
		assertFalse(item.get("is_flexible_daily_budgets").asBoolean());
		assertEquals(50_000_000L, item.get("lifetime_spend_cap").asLong());
		assertFalse(item.has("daily_spend_cap"));
	}

	@Test
	void createAdGroupSendsAutomaticBidDailyBudgetAndUsAdultTargeting() throws Exception {
		AtomicReference<String> body = new AtomicReference<>();
		server.createContext("/ad_accounts/acc-1/ad_groups", ex -> {
			body.set(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
			respond(ex, 200, "{\"items\":[{\"data\":{\"id\":\"ag-1\"},\"exceptions\":[]}]}");
		});

		String id = client.createAdGroup("tok", "acc-1", "camp-1", "RelayGuy paid test 5", 5_000_000L);

		assertEquals("ag-1", id);
		JsonNode item = mapper.readTree(body.get()).get(0);
		assertEquals("camp-1", item.get("campaign_id").asText());
		assertEquals("ACTIVE", item.get("status").asText());
		assertEquals("CLICKTHROUGH", item.get("billable_event").asText());
		assertEquals("AUTOMATIC_BID", item.get("bid_strategy_type").asText());
		assertEquals("DAILY", item.get("budget_type").asText());
		assertEquals(5_000_000L, item.get("budget_in_micro_currency").asLong());
		assertEquals("STANDARD", item.get("pacing_delivery_type").asText());
		assertTrue(item.get("auto_targeting_enabled").asBoolean());
		JsonNode targeting = item.get("targeting_spec");
		assertEquals("US", targeting.get("LOCATION").get(0).asText());
		assertEquals("18", targeting.get("MINIMUM_AGE").asText());
		assertEquals("65+", targeting.get("MAXIMUM_AGE").asText());
		assertFalse(targeting.has("GENDER"));
		assertFalse(targeting.has("INTEREST"));
	}

	@Test
	void createAdSendsRegularPinAdPayload() throws Exception {
		AtomicReference<String> body = new AtomicReference<>();
		server.createContext("/ad_accounts/acc-1/ads", ex -> {
			body.set(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
			respond(ex, 200, "{\"items\":[{\"data\":{\"id\":\"ad-1\"},\"exceptions\":[]}]}");
		});

		String url = "https://app.example.com/p/5?src=paid&utm_source=pinterest&utm_medium=paid&utm_campaign=paid-test";
		String id = client.createAd("tok", "acc-1", "ag-1", "pin-1", url);

		assertEquals("ad-1", id);
		JsonNode item = mapper.readTree(body.get()).get(0);
		assertEquals("ag-1", item.get("ad_group_id").asText());
		assertEquals("pin-1", item.get("pin_id").asText());
		assertEquals("REGULAR", item.get("creative_type").asText());
		assertEquals("ACTIVE", item.get("status").asText());
		assertEquals(url, item.get("destination_url").asText());
	}

	@Test
	void batch200ExceptionsThrowWithActionSpecificWording() {
		server.createContext("/ad_accounts/acc-1/campaigns", ex -> {
			if ("POST".equals(ex.getRequestMethod())) {
				respond(ex, 200, "{\"items\":[{\"data\":{},\"exceptions\":[{\"code\":1,\"message\":\"Invalid budget\"}]}]}");
			}
			else {
				respond(ex, 200, "{\"items\":[{\"data\":{},\"exceptions\":[{\"code\":2,\"message\":\"Campaign locked\"}]}]}");
			}
		});

		BusinessRuleException createEx = assertThrows(BusinessRuleException.class,
				() -> client.createCappedCampaign("tok", "acc-1", "Test", 50_000_000L));
		assertTrue(createEx.getMessage().contains("create the campaign"));
		assertTrue(createEx.getMessage().contains("Invalid budget"));

		BusinessRuleException pauseEx = assertThrows(BusinessRuleException.class,
				() -> client.pauseCampaign("tok", "acc-1", "camp-1"));
		assertTrue(pauseEx.getMessage().contains("pause the campaign"));
		assertTrue(pauseEx.getMessage().contains("Campaign locked"));
		assertFalse(pauseEx.getMessage().contains("create the campaign"));

		BusinessRuleException enableEx = assertThrows(BusinessRuleException.class,
				() -> client.enableCampaign("tok", "acc-1", "camp-1"));
		assertTrue(enableEx.getMessage().contains("enable the campaign"));
	}

	@Test
	void exceptionsObjectWithoutDataAlwaysThrowsAndTopLevelIdIsNotAccepted() {
		server.createContext("/ad_accounts/acc-1/campaigns", ex ->
				respond(ex, 200, "{\"items\":[{\"exceptions\":{}}]}"));

		assertThrows(BusinessRuleException.class,
				() -> client.pauseCampaign("tok", "acc-1", "camp-1"));

		server.createContext("/ad_accounts/acc-2/campaigns", ex ->
				respond(ex, 200, "{\"items\":[{\"id\":\"top-level-only\"}]}"));

		assertThrows(BusinessRuleException.class,
				() -> client.createCappedCampaign("tok", "acc-2", "Test", 50_000_000L));
	}

	@Test
	void non2xxErrorsUseAdsPermissionMessageOnlyForAdAccountPaths() {
		server.createContext("/ad_accounts/acc-1/campaigns", ex ->
				respond(ex, 403, "{\"code\":3,\"message\":\"Missing ads:write scope\"}"));
		server.createContext("/boards", ex ->
				respond(ex, 403, "{\"code\":3,\"message\":\"Missing boards:read\"}"));
		server.createContext("/ad_accounts/acc-2/campaigns", ex ->
				respond(ex, 400, "{\"code\":1,\"message\":\"Lifetime cap too small\"}"));

		BusinessRuleException ads403 = assertThrows(BusinessRuleException.class,
				() -> client.createCappedCampaign("tok", "acc-1", "Test", 50_000_000L));
		assertTrue(ads403.getMessage().contains("permission for ads"));
		assertTrue(ads403.getMessage().contains("Missing ads:write scope"));

		BusinessRuleException boards403 = assertThrows(BusinessRuleException.class,
				() -> client.listBoards("tok"));
		assertFalse(boards403.getMessage().contains("permission for ads"));
		assertTrue(boards403.getMessage().contains("boards:write / pins:write"));

		BusinessRuleException ads400 = assertThrows(BusinessRuleException.class,
				() -> client.createCappedCampaign("tok", "acc-2", "Test", 50_000_000L));
		assertTrue(ads400.getMessage().contains("Lifetime cap too small"));
	}

	@Test
	void listCampaignsFollowsBookmarkPagination() {
		AtomicInteger calls = new AtomicInteger();
		server.createContext("/ad_accounts/acc-1/campaigns", ex -> {
			String query = ex.getRequestURI().getQuery();
			if (calls.getAndIncrement() == 0) {
				assertFalse(query.contains("bookmark="));
				respond(ex, 200, "{\"items\":[{\"id\":\"c1\",\"name\":\"First\",\"status\":\"ACTIVE\"}],\"bookmark\":\"page2\"}");
			}
			else {
				assertTrue(query.contains("bookmark=page2"));
				respond(ex, 200, "{\"items\":[{\"id\":\"c2\",\"name\":\"Second\",\"status\":\"PAUSED\"}],\"bookmark\":null}");
			}
		});

		List<CampaignInfo> all = client.listCampaigns("tok", "acc-1");
		assertEquals(2, all.size());
		assertEquals("c1", all.get(0).id());
		assertEquals("c2", all.get(1).id());
	}
}
