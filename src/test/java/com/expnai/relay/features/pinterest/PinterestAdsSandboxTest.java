package com.expnai.relay.features.pinterest;

import static org.junit.jupiter.api.Assertions.assertNotNull;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import javax.imageio.ImageIO;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import com.expnai.relay.features.distribute.growth.PaidAdsService;
import com.expnai.relay.features.pinterest.PinterestApiClient.AdAccount;
import com.expnai.relay.features.pinterest.PinterestApiClient.AdReview;
import com.expnai.relay.features.pinterest.PinterestApiClient.Board;
import com.expnai.relay.features.pinterest.PinterestApiClient.PinResult;
import com.expnai.relay.features.pinterest.config.PinterestProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * End-to-end smoke test against Pinterest's sandbox API. Skipped unless PINTEREST_SANDBOX_TOKEN is
 * set; hard-codes the sandbox host so it can never touch production.
 */
@EnabledIfEnvironmentVariable(named = "PINTEREST_SANDBOX_TOKEN", matches = ".+")
class PinterestAdsSandboxTest {

	private static final String SANDBOX_BASE_URL = "https://api-sandbox.pinterest.com/v5";

	@Test
	void fullPaidFlowAgainstPinterestSandbox() throws Exception {
		String token = System.getenv("PINTEREST_SANDBOX_TOKEN").trim();
		ObjectMapper mapper = new ObjectMapper();
		PinterestProperties properties = new PinterestProperties();
		properties.setApiBaseUrl(SANDBOX_BASE_URL);
		PinterestApiClient client = new PinterestApiClient(properties, mapper);

		String adAccountId = resolveOrCreateAdAccount(client, mapper, token);
		assertNotNull(adAccountId);
		System.out.println("sandbox adAccountId=" + adAccountId);

		Board board = client.listBoards(token).stream().findFirst()
				.orElseGet(() -> client.createBoard(token, "RelayGuy Sandbox", "Sandbox test"));
		assertNotNull(board.id());
		System.out.println("sandbox boardId=" + board.id());

		String destination = "https://example.com/p/1?src=paid&utm_source=pinterest&utm_medium=paid&utm_campaign=paid-test";
		PinResult pin = client.createImagePin(token, board.id(), "Sandbox pin", "Sandbox test",
				destination, samplePng(), "image/png");
		assertNotNull(pin.id());
		System.out.println("sandbox pinId=" + pin.id());

		String name = "RelayGuy sandbox test " + System.currentTimeMillis();
		String campaignId = client.createCappedCampaign(token, adAccountId, name, 50_000_000L);
		assertNotNull(campaignId);
		System.out.println("sandbox campaignId=" + campaignId);

		String adGroupId = client.createAdGroup(token, adAccountId, campaignId, name, 5_000_000L);
		assertNotNull(adGroupId);
		System.out.println("sandbox adGroupId=" + adGroupId);

		String adId = client.createAd(token, adAccountId, adGroupId, pin.id(), destination);
		assertNotNull(adId);
		System.out.println("sandbox adId=" + adId);

		client.enableCampaign(token, adAccountId, campaignId);
		System.out.println("sandbox enabled campaignId=" + campaignId);

		AdReview review = client.getAdReview(token, adAccountId, adId);
		System.out.println("sandbox reviewStatus=" + review.reviewStatus());

		LocalDate today = LocalDate.now(ZoneOffset.UTC);
		long spend = client.getCampaignSpendMicros(token, adAccountId, campaignId, today.minusDays(1), today);
		System.out.println("sandbox spendMicros=" + spend);

		client.pauseCampaign(token, adAccountId, campaignId);
		System.out.println("sandbox paused campaignId=" + campaignId);
	}

	private static String resolveOrCreateAdAccount(PinterestApiClient client, ObjectMapper mapper, String token)
			throws Exception {
		List<AdAccount> existing = client.listAdAccounts(token);
		if (!existing.isEmpty()) {
			return PaidAdsService.chooseAccount(client, token).id();
		}
		HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).build();
		HttpRequest userReq = HttpRequest.newBuilder()
				.uri(URI.create(SANDBOX_BASE_URL + "/user_account"))
				.timeout(Duration.ofSeconds(30))
				.header("Authorization", "Bearer " + token)
				.header("Accept", "application/json")
				.GET()
				.build();
		HttpResponse<String> userResp = http.send(userReq, HttpResponse.BodyHandlers.ofString());
		String ownerUserId = mapper.readTree(userResp.body()).path("id").asText(null);

		Map<String, Object> body = new LinkedHashMap<>();
		body.put("name", "RelayGuy Sandbox");
		body.put("country", "US");
		body.put("currency", "USD");
		if (ownerUserId != null && !ownerUserId.isBlank()) {
			body.put("owner_user_id", ownerUserId);
		}
		HttpRequest createReq = HttpRequest.newBuilder()
				.uri(URI.create(SANDBOX_BASE_URL + "/ad_accounts"))
				.timeout(Duration.ofSeconds(30))
				.header("Authorization", "Bearer " + token)
				.header("Content-Type", "application/json")
				.header("Accept", "application/json")
				.POST(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(body)))
				.build();
		HttpResponse<String> createResp = http.send(createReq, HttpResponse.BodyHandlers.ofString());
		JsonNode created = mapper.readTree(createResp.body());
		return created.path("id").asText(null);
	}

	private static byte[] samplePng() throws Exception {
		BufferedImage img = new BufferedImage(600, 900, BufferedImage.TYPE_INT_RGB);
		Graphics2D g = img.createGraphics();
		g.setColor(new Color(240, 244, 248));
		g.fillRect(0, 0, 600, 900);
		g.setColor(new Color(30, 64, 175));
		g.fillRect(60, 120, 480, 240);
		g.dispose();
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		ImageIO.write(img, "png", out);
		return out.toByteArray();
	}
}
