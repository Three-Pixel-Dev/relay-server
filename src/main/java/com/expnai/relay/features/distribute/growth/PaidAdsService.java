package com.expnai.relay.features.distribute.growth;

import java.io.IOException;
import java.nio.file.Files;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.expnai.relay.domain.entity.RelayChannel;
import com.expnai.relay.domain.entity.RelayProduct;
import com.expnai.relay.domain.entity.RelayServiceConnection;
import com.expnai.relay.domain.enums.RelayServiceStatus;
import com.expnai.relay.domain.repository.RelayChannelRepository;
import com.expnai.relay.domain.repository.RelayServiceConnectionRepository;
import com.expnai.relay.features.pinterest.PinterestApiClient;
import com.expnai.relay.features.pinterest.PinterestTokenService;
import com.expnai.relay.features.pinterest.config.PinterestProperties;
import com.expnai.relay.features.product.storage.FileStorageService;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

import lombok.RequiredArgsConstructor;

/**
 * The small paid test: one campaign, one ad group and one ad to the product page, $5 a day, paused
 * at $50. The campaign is switched on only after its ad exists.
 */
@Service
@RequiredArgsConstructor
public class PaidAdsService {

	private static final Logger log = LoggerFactory.getLogger(PaidAdsService.class);

	private final RelayChannelRepository channels;
	private final RelayServiceConnectionRepository connections;
	private final PinterestTokenService tokens;
	private final PinterestApiClient pinterest;
	private final PinterestProperties properties;
	private final PinScheduleService pins;
	private final DistributeProductReader reader;
	private final DistributeLinks links;
	private final FileStorageService storage;
	private final ObjectMapper objectMapper;

	/**
	 * Builds whatever is missing and switches the campaign on. Writes the outcome into
	 * {@code settings}; each created id is kept, so a later attempt continues where this stopped.
	 */
	public void activate(RelayChannel channel, Map<String, Object> settings) {
		if (Boolean.TRUE.equals(settings.get("hardStopped"))) {
			settings.put("note", "The $50 test is finished. It will not spend again.");
			return;
		}
		RelayProduct product = channel.getProduct();
		try {
			if (!links.isPublic()) {
				throw new IllegalStateException("The public web address is not configured");
			}
			String access = token(product);
			String account = text(settings.get("adAccountId"));
			if (account == null) {
				var accounts = pinterest.listAdAccounts(access);
				if (accounts.isEmpty()) {
					throw new IllegalStateException("Create a Pinterest ad account with billing first");
				}
				account = accounts.get(0).id();
				settings.put("adAccountId", account);
			}
			String name = "RelayGuy paid test — " + reader.title(product);
			String campaign = text(settings.get("campaignId"));
			if (campaign == null) {
				campaign = pinterest.createCappedCampaign(access, account, name,
						properties.getPaidDailyBudgetMicros(), properties.getPaidLifetimeBudgetMicros());
				if (campaign == null) {
					throw new IllegalStateException("Pinterest did not create the campaign. Check ad account billing");
				}
				settings.put("campaignId", campaign);
			}
			String destination = links.productPage(product.getId(), "paid");
			String pin = text(settings.get("adPinId"));
			if (pin == null) {
				pin = createAdPin(access, product, destination);
				settings.put("adPinId", pin);
			}
			String group = text(settings.get("adGroupId"));
			if (group == null) {
				group = pinterest.createAdGroup(access, account, campaign, name,
						properties.getPaidDailyBudgetMicros());
				settings.put("adGroupId", group);
			}
			if (text(settings.get("adId")) == null) {
				settings.put("adId", pinterest.createAd(access, account, group, pin, destination));
			}
			pinterest.enableCampaign(access, account, campaign);
			settings.put("campaignStatus", "ACTIVE");
			settings.putIfAbsent("activatedAt", Instant.now().toString());
			settings.put("note", "Ad is running: $5 a day to your product page, stops at $50.");
		}
		catch (Exception ex) {
			log.warn("Paid test not started channelId={}: {}", channel.getId(), ex.getMessage());
			settings.put("note", "Ads are not running: " + ex.getMessage());
		}
	}

	private String createAdPin(String access, RelayProduct product, String destination) throws IOException {
		List<PinScheduleService.Image> images = pins.images(product);
		if (images.isEmpty()) {
			throw new IllegalStateException("Make the pin graphics or a cover first");
		}
		String key = images.get(0).storageKey();
		RelayChannel pinterestChannel = reader.channel(product.getId(), "pinterest");
		List<String> boards = pinterestChannel != null ? pins.boardIds(pinterestChannel) : List.of();
		String board = !boards.isEmpty() ? boards.get(0)
				: pinterest.listBoards(access).stream()
						.filter(b -> "Product pages".equalsIgnoreCase(b.name()))
						.map(PinterestApiClient.Board::id)
						.findFirst()
						.orElseGet(() -> pinterest.createBoard(access, "Product pages", "RelayGuy").id());
		return pinterest.createImagePin(access, board, reader.title(product), reader.title(product), destination,
				Files.readAllBytes(storage.resolvePath(key)),
				key.toLowerCase().endsWith(".png") ? "image/png" : "image/jpeg").id();
	}

	/** Reads spend every half hour and pauses at the cap, or when the channel is off. */
	@Scheduled(fixedDelayString = "${relay.distribute.paid-poll-ms:1800000}",
			initialDelayString = "${relay.distribute.paid-delay-ms:300000}")
	@Transactional
	public void checkSpend() {
		for (RelayChannel channel : channels.findByChannelTypeIgnoreCaseAndEnabledTrue("paid")) {
			try {
				checkSpend(channel);
			}
			catch (Exception ex) {
				log.warn("Paid spend check failed channelId={}: {}", channel.getId(), ex.getMessage());
			}
		}
	}

	private void checkSpend(RelayChannel channel) throws Exception {
		Map<String, Object> settings = channel.getSettingsJson() == null ? new LinkedHashMap<>()
				: objectMapper.readValue(channel.getSettingsJson(), new TypeReference<>() {
				});
		String account = text(settings.get("adAccountId"));
		String campaign = text(settings.get("campaignId"));
		String activated = text(settings.get("activatedAt"));
		if (account == null || campaign == null || activated == null) {
			return;
		}
		String access = token(channel.getProduct());
		LocalDate today = LocalDate.now(ZoneOffset.UTC);
		LocalDate from = LocalDate.ofInstant(Instant.parse(activated), ZoneOffset.UTC);
		if (from.isBefore(today.minusDays(89))) {
			from = today.minusDays(89);
		}
		long spent = pinterest.getCampaignSpendMicros(access, account, campaign, from, today);
		settings.put("spentMicros", spent);
		if (spent >= properties.getPaidLifetimeBudgetMicros() && !Boolean.TRUE.equals(settings.get("hardStopped"))) {
			pinterest.pauseCampaign(access, account, campaign);
			settings.put("campaignStatus", "PAUSED");
			settings.put("hardStopped", true);
			settings.put("note", "Stopped at $50. The paid test is finished.");
		}
		channel.setSettingsJson(objectMapper.writeValueAsString(settings));
		channels.save(channel);
	}

	private String token(RelayProduct product) {
		RelayServiceConnection conn = connections
				.findFirstByUserIdAndServiceIdIgnoreCaseAndStatusOrderByCreatedAtDesc(
						product.getUser().getId(), "pinterest", RelayServiceStatus.CONNECTED)
				.orElseThrow(() -> new IllegalStateException("Pinterest is not connected"));
		return tokens.requireAccessToken(conn);
	}

	private static String text(Object value) {
		if (value == null) {
			return null;
		}
		String s = String.valueOf(value).trim();
		return s.isEmpty() || "null".equals(s) ? null : s;
	}
}
