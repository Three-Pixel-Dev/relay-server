package com.expnai.relay.features.distribute.setup;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import org.springframework.beans.factory.annotation.Autowired;
import com.expnai.relay.features.distribute.growth.AffiliateService;
import com.expnai.relay.features.distribute.growth.BuyerSearchTerms;
import com.expnai.relay.common.exception.BusinessRuleException;
import com.expnai.relay.common.security.CredentialEncryptionService;
import com.expnai.relay.domain.entity.RelayBrand;
import com.expnai.relay.domain.entity.RelayChannel;
import com.expnai.relay.domain.entity.RelayListing;
import com.expnai.relay.domain.entity.RelayPocket;
import com.expnai.relay.domain.entity.RelayProduct;
import com.expnai.relay.domain.entity.RelayServiceConnection;
import com.expnai.relay.domain.entity.RelayWhopProduct;
import com.expnai.relay.domain.enums.RelayServiceStatus;
import com.expnai.relay.domain.repository.RelayBrandRepository;
import com.expnai.relay.domain.repository.RelayListingRepository;
import com.expnai.relay.domain.repository.RelayPocketRepository;
import com.expnai.relay.domain.repository.RelayServiceConnectionRepository;
import com.expnai.relay.domain.repository.RelayWhopProductRepository;
import com.expnai.relay.features.ai.ListingLlmService;
import com.expnai.relay.features.beehiiv.BeehiivClient;
import com.expnai.relay.features.distribute.click.MarketplaceClickRedirectService;
import com.expnai.relay.features.distribute.dto.DistributeChannelOnRequest;
import com.expnai.relay.features.distribute.config.DistributeSeoProperties;
import com.expnai.relay.features.pinterest.PinterestApiClient;
import com.expnai.relay.features.pinterest.PinterestApiClient.AdAccount;
import com.expnai.relay.features.pinterest.PinterestApiClient.Board;
import com.expnai.relay.features.pinterest.PinterestTokenService;
import com.expnai.relay.features.pinterest.config.PinterestProperties;
import com.fasterxml.jackson.databind.ObjectMapper;

import lombok.RequiredArgsConstructor;

/**
 * Channel setup: seo/relay/affiliates stay local; pinterest/leads/paid call real APIs when connected.
 */
@Component
@RequiredArgsConstructor
public class DistributeChannelSetupStub {

	private static final Logger log = LoggerFactory.getLogger(DistributeChannelSetupStub.class);
	private static final BigDecimal DEFAULT_AFFILIATE_RATE = BigDecimal.valueOf(30);
	private static final List<String> BOARD_NAMES = List.of(
			"Product pages",
			"Tips & quotes",
			"Before / after",
			"Lead magnet");

	private final RelayBrandRepository brandRepository;
	private final RelayListingRepository listingRepository;
	private final RelayPocketRepository pocketRepository;
	private final RelayWhopProductRepository whopProductRepository;
	private final RelayServiceConnectionRepository connectionRepository;
	private final CredentialEncryptionService credentialEncryptionService;
	private final PinterestTokenService pinterestTokenService;
	private final PinterestApiClient pinterestApiClient;
	private final PinterestProperties pinterestProperties;
	private final BeehiivClient beehiivClient;
	private final DistributeSeoProperties seoProperties;
	private final MarketplaceClickRedirectService marketplaceClickRedirectService;
	private final ObjectMapper objectMapper;

	@Autowired(required = false)
	private AffiliateService affiliates;

	@Autowired(required = false)
	private BuyerSearchTerms searchTerms;

	public void setup(RelayProduct product, RelayChannel channel) {
		setup(product, channel, null);
	}

	public void setup(RelayProduct product, RelayChannel channel, DistributeChannelOnRequest request) {
		String type = channel.getChannelType() != null
				? channel.getChannelType().toLowerCase(Locale.ROOT)
				: "";
		Map<String, Object> settings = new LinkedHashMap<>();
		settings.put("setupAt", Instant.now().toString());
		switch (type) {
			case "seo" -> setupSeo(product, channel, settings, request);
			case "relay" -> setupRelay(product, settings);
			case "affiliates" -> setupAffiliates(product, settings);
			case "pinterest" -> setupPinterest(product, settings);
			case "leads" -> setupLeads(product, settings);
			case "paid" -> setupPaid(product, settings);
			default -> settings.put("note", "Channel enabled; outbound worker not implemented yet.");
		}
		channel.setSettingsJson(writeJson(settings));
		log.info("Distribute setup for product {} channel {}", product.getId(), type);
	}

	/**
	 * Builds a queued week batch payload with UTM on every outbound link.
	 * Nothing is marked posted here — workers may post after approve.
	 */
	public String buildWeekItemsJson(RelayChannel channel, int weekNumber) {
		String type = channel.getChannelType() != null
				? channel.getChannelType().toLowerCase(Locale.ROOT)
				: "unknown";
		String utm = "utm_source=relay&utm_medium=" + type + "&utm_campaign=week-" + weekNumber;
		Map<String, Object> payload = new LinkedHashMap<>();
		payload.put("channel", type);
		payload.put("week", weekNumber);
		payload.put("status", "queued");
		payload.put("posted", false);
		payload.put("utm", utm);
		String seoClickUrl = marketplaceClickRedirectService.publicTrackUrl(channel.getId());
		payload.put("actions", switch (type) {
			case "seo" -> {
				Map<String, Object> seoAction = new LinkedHashMap<>();
				seoAction.put("type", "title_ab_test");
				seoAction.put("status", "queued");
				seoAction.put("note", "Start or continue title A/B for the configured test window");
				if (seoClickUrl != null) {
					seoAction.put("clickUrl", seoClickUrl);
				}
				yield List.of(seoAction);
			}
			case "relay" -> List.of(Map.of(
					"type", "discovery_feature",
					"status", "queued",
					"note", "Assign storefront feature position and compose weekly discovery blast"));
			case "affiliates" -> List.of(Map.of(
					"type", "affiliate_pitch",
					"status", "queued",
					"note", "Keep affiliate programme live; pitch copy ready"));
			case "pinterest" -> buildPinterestWeekActions(channel, weekNumber, utm);
			case "leads" -> List.of(Map.of(
					"type", "lead_sequence",
					"status", "queued",
					"utm", utm,
					"note", "Create/schedule 5-email lead sequence in beehiiv"));
			case "paid" -> List.of(Map.of(
					"type", "paid_budget_check",
					"status", "queued",
					"dailyUsd", 5,
					"hardStopUsd", 50,
					"note", "Activate campaign under $5/day and enforce $50 lifetime hard stop"));
			default -> List.of(Map.of(
					"type", "noop",
					"status", "queued",
					"note", "No outbound worker for this channel yet"));
		});
		payload.put("note", "Approved; posts only via workers with UTM.");
		return writeJson(payload);
	}

	private List<Map<String, Object>> buildPinterestWeekActions(
			RelayChannel channel, int weekNumber, String utm) {
		// 2 pins/day × 7 days = 14 pins per approved week (of the 40-pin plan).
		List<Map<String, Object>> actions = new ArrayList<>();
		for (int i = 0; i < 14; i++) {
			Map<String, Object> action = new LinkedHashMap<>();
			action.put("type", "pin");
			action.put("day", (i / 2) + 1);
			action.put("index", i);
			action.put("status", "queued");
			action.put("utm", utm);
			action.put("week", weekNumber);
			actions.add(action);
		}
		return actions;
	}

	private void setupSeo(
			RelayProduct product,
			RelayChannel channel,
			Map<String, Object> settings,
			DistributeChannelOnRequest request) {
		String[] custom = customSeoTitles(request != null ? request.titleA() : null, request != null ? request.titleB() : null);
		String variantA;
		String variantB;
		if (custom != null) {
			variantA = custom[0];
			variantB = custom[1];
		}
		else {
			RelayBrand brand = brandRepository.findByProductId(product.getId()).orElse(null);
			String storedTitle = brand != null && brand.getTitle() != null && !brand.getTitle().isBlank()
					? brand.getTitle()
					: (product.getName() != null && !product.getName().isBlank() ? product.getName() : "Product");
			String baseTitle = ListingLlmService.stripStartHereSuffix(storedTitle);
			if (baseTitle.isBlank()) {
				baseTitle = "Product";
			}
			if (brand != null && brand.getTitle() != null && !baseTitle.equals(brand.getTitle().trim())) {
				brand.setTitle(baseTitle);
				brandRepository.save(brand);
			}
			RelayPocket pocket = resolvePocket(product);
			String listingHeadline = listingRepository
					.findFirstByProductIdAndPlatformIgnoreCase(product.getId(), "whop")
					.map(RelayListing::getHeadline)
					.orElse(null);
			variantA = baseTitle;
			variantB = firstDistinct(variantA,
					listingHeadline,
					pocket != null ? pocket.getHeadline() : null,
					pocket != null ? pocket.getProblem() : null,
					pocket != null ? pocket.getNiche() : null);
			if (variantB == null) {
				variantB = variantA;
			}
		}
		var window = seoProperties.getTitleTestWindow();
		settings.put("status", "ready");
		settings.put("titleVariants", List.of(
				Map.of("id", "A", "title", variantA, "active", true),
				Map.of("id", "B", "title", variantB, "active", false)));
		settings.put("window", window.toString());
		settings.put("windowDays", Math.max(1, (int) Math.ceil(window.toHours() / 24.0)));
		String clickUrl = marketplaceClickRedirectService.publicTrackUrl(channel.getId());
		if (clickUrl != null) {
			settings.put("clickUrl", clickUrl);
		}
		settings.put("clickPath", MarketplaceClickRedirectService.relativeTrackPath(channel.getId()));
		if (searchTerms != null && custom == null) {
			useBuyerTerms(product, variantA, settings);
		}
		settings.put("note", "Title A/B ready. The " + humanWindow(window) + " test starts now.");
	}

	/** Title B and the suggested tags come from what buyers type about the niche. */
	@SuppressWarnings("unchecked")
	private void useBuyerTerms(RelayProduct product, String titleA, Map<String, Object> settings) {
		RelayPocket pocket = resolvePocket(product);
		String niche = pocket != null && pocket.getNiche() != null ? pocket.getNiche() : titleA;
		List<String> terms = searchTerms.suggest(niche);
		if (terms.isEmpty()) {
			return;
		}
		settings.put("buyerTerms", terms.stream().limit(5).toList());
		settings.put("suggestedTags", terms.stream().limit(5).toList());
		String titleB = titleFromTerm(terms.get(0), titleA);
		settings.put("titleVariants", List.of(
				Map.of("id", "A", "title", titleA, "active", true),
				Map.of("id", "B", "title", titleB, "active", false)));
	}

	/** "Search Term: Product", within the 80 characters a listing allows. */
	static String titleFromTerm(String term, String title) {
		StringBuilder lead = new StringBuilder();
		for (String word : term.trim().split("\\s+")) {
			if (!lead.isEmpty()) {
				lead.append(' ');
			}
			lead.append(Character.toUpperCase(word.charAt(0))).append(word.substring(1));
		}
		String full = lead + ": " + title;
		if (full.length() <= 80) {
			return full;
		}
		int cut = full.lastIndexOf(' ', 80);
		return full.substring(0, cut > 0 ? cut : 80);
	}

	private RelayPocket resolvePocket(RelayProduct product) {
		RelayPocket pocket = product.getChosenPocket();
		if (pocket == null && product.getId() != null) {
			List<RelayPocket> pockets = pocketRepository.findByProductIdOrderByIdAsc(product.getId());
			pocket = pockets.stream().filter(RelayPocket::isRecommended).findFirst()
					.orElse(pockets.isEmpty() ? null : pockets.get(0));
		}
		return pocket;
	}

	static String[] customSeoTitles(String titleA, String titleB) {
		String a = cleanTitle(titleA);
		String b = cleanTitle(titleB);
		if (a.isEmpty() && b.isEmpty()) {
			return null;
		}
		if (a.isEmpty() || b.isEmpty()) {
			throw new BusinessRuleException("Enter both Title A and Title B.");
		}
		if (a.length() > 80 || b.length() > 80) {
			throw new BusinessRuleException("Each title must be 80 characters or fewer.");
		}
		if (normalizeTitle(a).equals(normalizeTitle(b))) {
			throw new BusinessRuleException("Title A and Title B need to be different.");
		}
		return new String[] { a, b };
	}

	private static String cleanTitle(String value) {
		if (value == null) {
			return "";
		}
		return value.trim().replaceAll("\\s+", " ");
	}

	static String firstDistinct(String baseTitle, String... candidates) {
		String base = normalizeTitle(baseTitle);
		if (candidates == null) {
			return null;
		}
		for (String raw : candidates) {
			if (raw == null || raw.isBlank()) {
				continue;
			}
			String trimmed = raw.trim().replaceAll("\\s+", " ");
			String norm = normalizeTitle(trimmed);
			if (norm.isEmpty() || norm.equals(base) || norm.startsWith(base)) {
				continue;
			}
			return trimmed;
		}
		return null;
	}

	private static String normalizeTitle(String value) {
		if (value == null) {
			return "";
		}
		return value.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", " ").trim();
	}

	private static String humanWindow(java.time.Duration window) {
		if (window.toDays() >= 1 && window.toHours() % 24 == 0) {
			long days = window.toDays();
			return days + (days == 1 ? " day" : " days");
		}
		if (window.toHours() >= 1 && window.toMinutes() % 60 == 0) {
			long hours = window.toHours();
			return hours + (hours == 1 ? " hour" : " hours");
		}
		long minutes = Math.max(1, window.toMinutes());
		return minutes + (minutes == 1 ? " minute" : " minutes");
	}

	private void setupRelay(RelayProduct product, Map<String, Object> settings) {
		settings.put("status", "ready");
		settings.put("discovery", true);
		settings.put("discoveryQueuedAt", Instant.now().toString());
		settings.put("productId", product.getId());
		settings.put("note", "Ready for RelayGuy weekly discovery. Approve a week to feature + blast.");
	}

	private void setupAffiliates(RelayProduct product, Map<String, Object> settings) {
		RelayWhopProduct whop = whopProductRepository.findByProductId(product.getId()).orElse(null);
		BigDecimal rate = DEFAULT_AFFILIATE_RATE;
		if (whop != null) {
			if (whop.getAffiliateRate() == null || whop.getAffiliateRate().signum() <= 0) {
				whop.setAffiliateRate(DEFAULT_AFFILIATE_RATE);
				whopProductRepository.save(whop);
			}
			else {
				rate = whop.getAffiliateRate();
			}
		}
		String title = brandRepository.findByProductId(product.getId())
				.map(RelayBrand::getTitle)
				.filter(t -> t != null && !t.isBlank())
				.orElse(product.getName() != null ? product.getName() : "this product");
		String pitch = "I made " + title
				+ " for people who need a clear next step. Affiliates earn "
				+ rate.stripTrailingZeros().toPlainString()
				+ "% on every sale via Whop. Happy to send a one-pager and checkout link.";
		settings.put("status", "ready");
		settings.put("affiliateRate", rate);
		settings.put("pitch", pitch);
		boolean onWhop = affiliates != null && affiliates.enableOnWhop(product, rate);
		settings.put("note", onWhop
				? "Affiliate programme is on in Whop at " + rate.stripTrailingZeros().toPlainString()
						+ "%. Approve a week to find creators."
				: "Pitch ready. Whop did not turn affiliates on; publish to Whop, then turn this off and on.");
	}

	private void setupPinterest(RelayProduct product, Map<String, Object> settings) {
		RelayServiceConnection conn = requireConnection(product.getUser().getId(), "pinterest");
		String access = pinterestTokenService.requireAccessToken(conn);
		List<Board> existing = pinterestApiClient.listBoards(access);
		List<Map<String, String>> boards = new ArrayList<>();
		for (String name : BOARD_NAMES) {
			Optional<Board> match = existing.stream()
					.filter(b -> name.equalsIgnoreCase(b.name()))
					.findFirst();
			Board board = match.orElseGet(() -> pinterestApiClient.createBoard(
					access, name, "RelayGuy distribute boards for " + productLabel(product)));
			boards.add(Map.of("id", board.id() != null ? board.id() : "", "name", board.name() != null ? board.name() : name));
		}
		settings.put("status", "ready");
		settings.put("boards", boards);
		settings.put("pinPlan", Map.of(
				"total", 40,
				"perDay", 2,
				"days", 60));
		settings.put("note", "4 boards ready. Each weekly approve schedules 14 pins, 2 a day.");
	}

	private void setupLeads(RelayProduct product, Map<String, Object> settings) {
		RelayServiceConnection conn = requireConnection(product.getUser().getId(), "beehiiv");
		String apiKey = decryptCredential(conn);
		var pubs = beehiivClient.listPublications(apiKey);
		if (pubs.isEmpty()) {
			throw new BusinessRuleException(
					"No beehiiv publications on this key. Create a publication in beehiiv first.");
		}
		var pub = pubs.get(0);
		if (conn.getExternalAccountId() == null || conn.getExternalAccountId().isBlank()) {
			conn.setExternalAccountId(pub.id());
			connectionRepository.save(conn);
		}
		String pubId = conn.getExternalAccountId() != null ? conn.getExternalAccountId() : pub.id();
		Map<String, Object> summary = beehiivClient.publicationSummary(apiKey, pubId);
		String checkout = whopProductRepository.findByProductId(product.getId())
				.map(RelayWhopProduct::getCheckoutUrl)
				.filter(u -> u != null && !u.isBlank())
				.orElse(null);
		settings.put("status", "ready");
		settings.put("publicationId", pubId);
		settings.put("publication", summary);
		settings.put("leadMagnet", Map.of(
				"offer", "Free sample from " + productLabel(product),
				"sequenceEmails", 5,
				"cta", checkout != null ? checkout : "product checkout",
				"utm", "utm_source=relay&utm_medium=leads&utm_campaign=lead-magnet"));
		settings.put("note",
				"beehiiv publication linked. Approve a week to start the sample page and the 5-email sequence.");
	}

	private void setupPaid(RelayProduct product, Map<String, Object> settings) {
		RelayServiceConnection conn = requireConnection(product.getUser().getId(), "pinterest");
		String access = pinterestTokenService.requireAccessToken(conn);
		long daily = pinterestProperties.getPaidDailyBudgetMicros();
		long lifetime = pinterestProperties.getPaidLifetimeBudgetMicros();
		List<AdAccount> accounts = pinterestApiClient.listAdAccounts(access);
		String adAccountId = accounts.isEmpty() ? null : accounts.get(0).id();
		String campaignId = null;
		if (adAccountId != null) {
			campaignId = pinterestApiClient.createCappedCampaign(
					access,
					adAccountId,
					"RelayGuy paid test — " + productLabel(product),
					daily,
					lifetime);
		}
		settings.put("status", "ready");
		settings.put("dailyUsd", 5);
		settings.put("hardStopUsd", 50);
		settings.put("dailyBudgetMicros", daily);
		settings.put("lifetimeBudgetMicros", lifetime);
		settings.put("adAccountId", adAccountId);
		settings.put("campaignId", campaignId);
		settings.put("campaignStatus", campaignId != null ? "PAUSED" : "LOCAL_ONLY");
		settings.put("spentMicros", 0);
		settings.put("hardStopped", false);
		settings.put("note", campaignId != null
				? "Campaign ready and paused. Approve a week to start the ad: $5 a day, stops at $50."
				: "Add billing to your Pinterest ad account, then approve a week to start the ad.");
	}

	private RelayServiceConnection requireConnection(Long userId, String serviceId) {
		return connectionRepository
				.findFirstByUserIdAndServiceIdIgnoreCaseAndStatusOrderByCreatedAtDesc(
						userId, serviceId, RelayServiceStatus.CONNECTED)
				.orElseThrow(() -> new BusinessRuleException(
						"Connect " + serviceId + " in Connections first."));
	}

	private String decryptCredential(RelayServiceConnection conn) {
		try {
			String key = credentialEncryptionService.decrypt(conn.getEncryptedCredential());
			if (key == null || key.isBlank()) {
				throw new BusinessRuleException("Reconnect beehiiv with a valid API key.");
			}
			return key.trim();
		}
		catch (BusinessRuleException ex) {
			throw ex;
		}
		catch (Exception ex) {
			throw new BusinessRuleException("Reconnect beehiiv with a valid API key.");
		}
	}

	private static String productLabel(RelayProduct product) {
		return product.getName() != null && !product.getName().isBlank() ? product.getName() : "Product";
	}

	private String writeJson(Map<String, Object> map) {
		try {
			return objectMapper.writeValueAsString(map);
		}
		catch (Exception ex) {
			return "{}";
		}
	}
}
