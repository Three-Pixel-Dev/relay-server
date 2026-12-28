package com.expnai.relay.features.distribute.growth;

import java.io.IOException;
import java.nio.file.Files;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.expnai.relay.common.exception.BusinessRuleException;
import com.expnai.relay.domain.entity.RelayChannel;
import com.expnai.relay.domain.entity.RelayProduct;
import com.expnai.relay.domain.entity.RelayServiceConnection;
import com.expnai.relay.domain.enums.RelayServiceStatus;
import com.expnai.relay.domain.repository.RelayChannelRepository;
import com.expnai.relay.domain.repository.RelayProductRepository;
import com.expnai.relay.domain.repository.RelayServiceConnectionRepository;
import com.expnai.relay.features.pinterest.PinterestApiClient;
import com.expnai.relay.features.pinterest.PinterestApiClient.AdAccount;
import com.expnai.relay.features.pinterest.PinterestApiClient.AdReview;
import com.expnai.relay.features.pinterest.PinterestApiClient.CampaignInfo;
import com.expnai.relay.features.pinterest.PinterestTokenService;
import com.expnai.relay.features.pinterest.config.PinterestProperties;
import com.expnai.relay.features.product.storage.FileStorageService;
import com.expnai.relay.features.subscription.service.SubscriptionAccessService;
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
	static final Duration STARTING_STALE_AFTER = Duration.ofMinutes(15);
	static final Duration LATE_SPEND_WINDOW = Duration.ofDays(3);
	static final long CAP_MARGIN_MICROS = 500_000L;

	private final RelayChannelRepository channels;
	private final RelayProductRepository products;
	private final RelayServiceConnectionRepository connections;
	private final PinterestTokenService tokens;
	private final PinterestApiClient pinterest;
	private final PinterestProperties properties;
	private final PinScheduleService pins;
	private final DistributeProductReader reader;
	private final DistributeLinks links;
	private final FileStorageService storage;
	private final SubscriptionAccessService subscriptionAccess;
	private final PlatformTransactionManager transactionManager;
	private final ObjectMapper objectMapper;

	private record StartSnapshot(
			Long channelId,
			Long productId,
			Long userId,
			String title,
			String imageStorageKey,
			List<String> boardIds,
			String adAccountId,
			String campaignId,
			String adPinId,
			String adGroupId,
			String adId,
			boolean pausePending,
			String earlyNote) {
	}

	private record CheckSnapshot(
			Long channelId,
			Long productId,
			Long userId,
			boolean enabled,
			boolean hasActivePlan,
			String adAccountId,
			String campaignId,
			String adId,
			String campaignStatus,
			boolean pausePending,
			boolean hardStopped,
			String activatedAt,
			String pausedAt,
			String startingAt,
			long spentMicros,
			boolean mayBeRunning) {
	}

	private TransactionTemplate tx() {
		return new TransactionTemplate(transactionManager);
	}

	/** Single rule for whether money may currently be running on Pinterest. */
	public static boolean mayBeRunning(Map<String, Object> settings) {
		if (settings == null || text(settings.get("campaignId")) == null) {
			return false;
		}
		if (Boolean.TRUE.equals(settings.get("pausePending"))) {
			return true;
		}
		String status = text(settings.get("campaignStatus"));
		return "ACTIVE".equals(status) || "STARTING".equals(status);
	}

	/** True when an approval start mark is still fresh (within the 15-minute window). */
	public static boolean isStartingRecently(Object startingAt, Instant now) {
		String raw = text(startingAt);
		if (raw == null) {
			return false;
		}
		try {
			return Instant.parse(raw).isAfter(now.minus(STARTING_STALE_AFTER));
		}
		catch (Exception ignored) {
			return false;
		}
	}

	/**
	 * Builds whatever is missing and switches the campaign on. Runs Pinterest calls outside any DB
	 * transaction; each created id is committed in its own short transaction. Returns the note for
	 * the batch, or null if the channel could not be read.
	 */
	public String activate(Long channelId) {
		StartSnapshot snap;
		try {
			snap = loadStartSnapshot(channelId);
		}
		catch (Exception ex) {
			log.warn("Could not read paid channel state channelId={}: {}", channelId, ex.getMessage());
			return null;
		}
		if (snap == null) {
			return null;
		}
		if (snap.earlyNote() != null) {
			return snap.earlyNote();
		}

		String access = null;
		String account = snap.adAccountId();
		String campaign = snap.campaignId();
		String pin = snap.adPinId();
		String group = snap.adGroupId();
		String adId = snap.adId();
		boolean enableAttempted = false;

		try {
			if (!links.isPublic()) {
				throw new IllegalStateException("The public web address is not configured");
			}
			access = token(snap.userId());
			if (account == null) {
				AdAccount chosen = chooseAccount(pinterest, access);
				account = chosen.id();
				String finalAccount = account;
				String accountName = chosen.name();
				updateSettings(channelId, s -> {
					s.put("adAccountId", finalAccount);
					if (accountName != null) {
						s.put("adAccountName", accountName);
					}
				});
			}
			requireBilling(access, account);
			String name = campaignName(snap.productId());
			if (campaign == null) {
				campaign = findExistingCampaign(access, account, name);
				if (campaign == null) {
					campaign = pinterest.createCappedCampaign(access, account, name,
							properties.getPaidLifetimeBudgetMicros());
				}
				String finalCampaign = campaign;
				updateSettings(channelId, s -> s.put("campaignId", finalCampaign));
			}
			String destination = links.paidProductPage(snap.productId());
			if (pin == null) {
				pin = createAdPin(access, snap.title(), snap.imageStorageKey(), snap.boardIds(), destination);
				String finalPin = pin;
				updateSettings(channelId, s -> s.put("adPinId", finalPin));
			}
			if (group == null) {
				group = pinterest.createAdGroup(access, account, campaign, name,
						properties.getPaidDailyBudgetMicros());
				String finalGroup = group;
				updateSettings(channelId, s -> s.put("adGroupId", finalGroup));
			}
			if (adId == null) {
				adId = pinterest.createAd(access, account, group, pin, destination);
				String finalAdId = adId;
				updateSettings(channelId, s -> s.put("adId", finalAdId));
			}

			String preEnableStop = prepareEnable(channelId, snap.productId(), snap.userId());
			if (preEnableStop != null) {
				return handleStopBeforeEnable(channelId, access, account, campaign, preEnableStop);
			}

			enableAttempted = true;
			pinterest.enableCampaign(access, account, campaign);

			boolean stillOn = finalizeIfStillOn(channelId, snap.productId());
			if (stillOn) {
				return "The ad was sent to Pinterest for review. Nothing is spent until it is approved.";
			}
			return pauseAfterTurnOff(channelId, access, account, campaign);
		}
		catch (Exception ex) {
			log.warn("Paid test not started channelId={}: {}", channelId, ex.getMessage());
			if (enableAttempted && access != null && account != null && campaign != null) {
				return handleEnableFailure(channelId, access, account, campaign, ex);
			}
			String note = failureNote(ex.getMessage());
			updateSettings(channelId, s -> {
				if (!mayBeRunning(s)) {
					s.put("campaignStatus", "FAILED");
				}
				s.remove("startingAt");
				s.put("note", note);
			});
			return note;
		}
	}

	private StartSnapshot loadStartSnapshot(Long channelId) {
		return tx().execute(status -> {
			Long productId = channels.findProductIdById(channelId).orElse(null);
			if (productId == null) {
				return null;
			}
			RelayProduct product = products.findByIdForUpdate(productId).orElse(null);
			if (product == null) {
				return null;
			}
			RelayChannel fresh = channels.findById(channelId).orElse(null);
			if (fresh == null) {
				return null;
			}
			Map<String, Object> settings = readSettings(fresh);
			if (!fresh.isEnabled()) {
				settings.remove("startingAt");
				String note = text(settings.get("note"));
				if (note == null) {
					note = "The ad is paused. Turn the channel on to run it again.";
					settings.put("note", note);
				}
				writeChannelSettings(fresh, settings);
				return new StartSnapshot(channelId, productId, null, null, null, List.of(),
						null, null, null, null, null, false, note);
			}
			if (Boolean.TRUE.equals(settings.get("hardStopped"))) {
				String note = "The $50 test is finished. It will not spend again.";
				settings.remove("startingAt");
				settings.put("note", note);
				writeChannelSettings(fresh, settings);
				return new StartSnapshot(channelId, productId, null, null, null, List.of(),
						null, null, null, null, null, false, note);
			}
			if ("REJECTED".equals(text(settings.get("campaignStatus")))
					|| "REJECTED".equalsIgnoreCase(text(settings.get("adReview")))) {
				settings.remove("adId");
				settings.remove("adPinId");
				settings.remove("adReview");
				writeChannelSettings(fresh, settings);
			}
			Long userId = product.getUser().getId();
			String title = reader.title(product);
			List<PinScheduleService.Image> images = pins.images(product);
			String imageKey = images.isEmpty() ? null : images.get(0).storageKey();
			RelayChannel pinterestChannel = reader.channel(productId, "pinterest");
			List<String> boards = pinterestChannel != null ? List.copyOf(pins.boardIds(pinterestChannel)) : List.of();
			return new StartSnapshot(
					channelId,
					productId,
					userId,
					title,
					imageKey,
					boards,
					text(settings.get("adAccountId")),
					text(settings.get("campaignId")),
					text(settings.get("adPinId")),
					text(settings.get("adGroupId")),
					text(settings.get("adId")),
					Boolean.TRUE.equals(settings.get("pausePending")),
					null);
		});
	}

	/**
	 * Checks channel and plan right before enableCampaign; marks STARTING if ready, or returns
	 * "OFF" / "PLAN_ENDED" if we must not enable.
	 */
	private String prepareEnable(Long channelId, Long productId, Long userId) {
		return tx().execute(status -> {
			if (products.findByIdForUpdate(productId).isEmpty()) {
				return "OFF";
			}
			RelayChannel fresh = channels.findById(channelId).orElse(null);
			if (fresh == null || !fresh.isEnabled()) {
				return "OFF";
			}
			if (!subscriptionAccess.hasActivePlan(userId)) {
				return "PLAN_ENDED";
			}
			Map<String, Object> settings = readSettings(fresh);
			settings.put("campaignStatus", "STARTING");
			writeChannelSettings(fresh, settings);
			return null;
		});
	}

	private String handleStopBeforeEnable(Long channelId, String access, String account, String campaign, String reason) {
		String note = "PLAN_ENDED".equals(reason)
				? "Paused because your plan ended. Choose a plan, then approve again."
				: "The ad is paused. Turn the channel on to run it again.";
		try {
			pinterest.pauseCampaign(access, account, campaign);
			updateSettings(channelId, s -> {
				s.put("campaignStatus", "PAUSED");
				s.put("pausePending", false);
				s.put("pausedAt", Instant.now().toString());
				s.remove("startingAt");
				s.put("note", note);
			});
			return note;
		}
		catch (Exception ex) {
			String failNote = "Could not pause the ad. Pause it in Pinterest Ads now.";
			updateSettings(channelId, s -> {
				s.put("pausePending", true);
				s.remove("startingAt");
				s.put("note", failNote);
			});
			return failNote;
		}
	}

	/** If channel is still on after enableCampaign, records ACTIVE and returns true. */
	private boolean finalizeIfStillOn(Long channelId, Long productId) {
		return Boolean.TRUE.equals(tx().execute(status -> {
			if (products.findByIdForUpdate(productId).isEmpty()) {
				return false;
			}
			RelayChannel fresh = channels.findById(channelId).orElse(null);
			if (fresh == null || !fresh.isEnabled()) {
				return false;
			}
			Map<String, Object> settings = readSettings(fresh);
			settings.put("campaignStatus", "ACTIVE");
			settings.put("pausePending", false);
			settings.remove("startingAt");
			settings.remove("pausedAt");
			settings.putIfAbsent("activatedAt", Instant.now().toString());
			settings.put("note", "The ad was sent to Pinterest for review. Nothing is spent until it is approved.");
			writeChannelSettings(fresh, settings);
			return true;
		}));
	}

	private String pauseAfterTurnOff(Long channelId, String access, String account, String campaign) {
		try {
			pinterest.pauseCampaign(access, account, campaign);
			String note = "The ad is paused. Turn the channel on to run it again.";
			updateSettings(channelId, s -> {
				s.put("campaignStatus", "PAUSED");
				s.put("pausePending", false);
				s.put("pausedAt", Instant.now().toString());
				s.remove("startingAt");
				s.put("note", note);
			});
			return note;
		}
		catch (Exception ex) {
			log.warn("Could not pause campaign after turn-off channelId={}: {}", channelId, ex.getMessage());
			String note = "Could not pause the ad. Pause it in Pinterest Ads now.";
			updateSettings(channelId, s -> {
				s.put("pausePending", true);
				s.remove("startingAt");
				s.put("note", note);
			});
			return note;
		}
	}

	private String handleEnableFailure(Long channelId, String access, String account, String campaign, Exception ex) {
		try {
			pinterest.pauseCampaign(access, account, campaign);
			String note = failureNote(ex.getMessage());
			updateSettings(channelId, s -> {
				s.put("campaignStatus", "FAILED");
				s.put("pausePending", false);
				s.remove("startingAt");
				s.put("note", note);
			});
			return note;
		}
		catch (Exception pauseEx) {
			log.warn("Could not confirm pause after enable failure channelId={}: {}", channelId, pauseEx.getMessage());
			String note = "Could not confirm the ad stopped. Pause it in Pinterest Ads, then approve again.";
			updateSettings(channelId, s -> {
				s.put("pausePending", true);
				s.remove("startingAt");
				s.put("note", note);
			});
			return note;
		}
	}

	/** The account to use: USD, with a role that can run ads. Prefers OWNER. */
	public static AdAccount chooseAccount(PinterestApiClient pinterest, String access) {
		List<AdAccount> accounts = pinterest.listAdAccounts(access);
		if (accounts.isEmpty()) {
			throw new BusinessRuleException("Create a Pinterest ad account and add a payment method first");
		}
		List<AdAccount> usable = new ArrayList<>();
		boolean anyUsd = false;
		for (AdAccount account : accounts) {
			if (account.id() == null) {
				continue;
			}
			if (account.currency() == null || account.currency().isBlank()
					|| "USD".equalsIgnoreCase(account.currency())) {
				anyUsd = true;
				if (hasAdsRole(account)) {
					usable.add(account);
				}
			}
		}
		if (usable.isEmpty()) {
			if (!anyUsd) {
				throw new BusinessRuleException(
						"Add a US dollar ad account. Budgets are in the account's own currency.");
			}
			throw new BusinessRuleException("Create a Pinterest ad account and add a payment method first");
		}
		return usable.stream()
				.sorted((a, b) -> Boolean.compare(!hasOwner(a), !hasOwner(b)))
				.findFirst()
				.orElse(usable.get(0));
	}

	private static boolean hasAdsRole(AdAccount account) {
		if (account.permissions() == null || account.permissions().isEmpty()) {
			return true;
		}
		return account.permissions().stream()
				.anyMatch(p -> "OWNER".equalsIgnoreCase(p) || "ADMIN".equalsIgnoreCase(p)
						|| "CAMPAIGN_MANAGER".equalsIgnoreCase(p));
	}

	private static boolean hasOwner(AdAccount account) {
		return account.permissions() != null
				&& account.permissions().stream().anyMatch(p -> "OWNER".equalsIgnoreCase(p));
	}

	private void requireBilling(String access, String account) {
		List<Map<String, Object>> profiles;
		try {
			profiles = pinterest.billingProfiles(access, account);
		}
		catch (Exception ex) {
			return;
		}
		boolean valid = profiles.stream().anyMatch(p -> "VALID".equalsIgnoreCase(text(p.get("status"))));
		if (!valid) {
			throw new BusinessRuleException("Add a payment method in Pinterest Ads billing, then approve again");
		}
	}

	static String campaignName(Long productId) {
		return "RelayGuy paid test " + productId;
	}

	private String findExistingCampaign(String access, String account, String name) {
		List<CampaignInfo> existing;
		try {
			existing = pinterest.listCampaigns(access, account);
		}
		catch (Exception ex) {
			throw new BusinessRuleException("Could not check Pinterest for an earlier campaign");
		}
		for (CampaignInfo info : existing) {
			if (name.equals(info.name()) && !"ARCHIVED".equalsIgnoreCase(info.status())) {
				return info.id();
			}
		}
		return null;
	}

	private String createAdPin(String access, String title, String imageStorageKey,
			List<String> boards, String destination) throws IOException {
		if (imageStorageKey == null) {
			throw new IllegalStateException("Make the pin graphics or a cover first");
		}
		String board = !boards.isEmpty() ? boards.get(0)
				: pinterest.listBoards(access).stream()
						.filter(b -> "Product pages".equalsIgnoreCase(b.name()))
						.map(PinterestApiClient.Board::id)
						.findFirst()
						.orElseGet(() -> pinterest.createBoard(access, "Product pages", "RelayGuy").id());
		return pinterest.createImagePin(access, board, title, title, destination,
				Files.readAllBytes(storage.resolvePath(imageStorageKey)),
				imageStorageKey.toLowerCase(Locale.ROOT).endsWith(".png") ? "image/png" : "image/jpeg").id();
	}

	/** Reads spend every half hour and pauses at the cap, or when the channel is off. */
	public void checkSpend() {
		List<Long> ids = tx().execute(status -> channels.findByChannelTypeIgnoreCase("paid").stream()
				.map(RelayChannel::getId)
				.toList());
		if (ids == null) {
			return;
		}
		for (Long channelId : ids) {
			try {
				checkSpend(channelId);
			}
			catch (Exception ex) {
				log.warn("Paid spend check failed channelId={}: {}", channelId, ex.getMessage());
			}
		}
	}

	private void checkSpend(Long channelId) {
		CheckSnapshot snap = loadCheckSnapshot(channelId);
		if (snap == null || snap.adAccountId() == null || snap.campaignId() == null) {
			return;
		}
		if (snap.hardStopped() && !snap.pausePending()) {
			return;
		}
		Instant now = Instant.now();
		if (!snap.enabled() && !snap.mayBeRunning()) {
			if (snap.activatedAt() == null || isPastLateSpendWindow(snap.pausedAt(), now)) {
				return;
			}
		}

		String access;
		try {
			access = token(snap.userId());
		}
		catch (Exception ex) {
			return;
		}

		boolean mayBeRunning = snap.mayBeRunning();
		String currentStatus = snap.campaignStatus();
		boolean hardStopped = snap.hardStopped();
		boolean planEnded = !snap.hasActivePlan();
		boolean staleStarting = "STARTING".equals(currentStatus) && !isStartingRecently(snap.startingAt(), now);

		boolean shouldPause = mayBeRunning && (snap.pausePending() || !snap.enabled() || planEnded
				|| staleStarting || "REJECTED".equals(currentStatus));
		if (shouldPause) {
			try {
				pinterest.pauseCampaign(access, snap.adAccountId(), snap.campaignId());
				mayBeRunning = false;
				if (staleStarting && snap.enabled() && !planEnded && !snap.pausePending()) {
					currentStatus = "FAILED";
					updateSettings(channelId, s -> {
						s.put("campaignStatus", "FAILED");
						s.put("pausePending", false);
						s.remove("startingAt");
						s.put("note", "The ad did not finish starting. Approve again to try once more.");
					});
				}
				else if ("REJECTED".equals(currentStatus)) {
					updateSettings(channelId, s -> {
						s.put("campaignStatus", "REJECTED");
						s.put("pausePending", false);
						s.put("pausedAt", now.toString());
					});
				}
				else {
					currentStatus = "PAUSED";
					String pauseNote = planEnded
							? "Paused because your plan ended. Choose a plan, then approve again."
							: !snap.enabled()
									? "The ad is paused. Turn the channel on to run it again."
									: "The ad is paused. Approve again to run it.";
					updateSettings(channelId, s -> {
						s.put("campaignStatus", "PAUSED");
						s.put("pausePending", false);
						s.put("pausedAt", now.toString());
						s.put("note", pauseNote);
					});
				}
			}
			catch (Exception ex) {
				updateSettings(channelId, s -> {
					s.put("pausePending", true);
					s.put("note", "Could not pause the ad. Pause it in Pinterest Ads now.");
				});
			}
		}

		if (snap.activatedAt() != null) {
			try {
				LocalDate today = LocalDate.now(ZoneOffset.UTC);
				LocalDate from = LocalDate.ofInstant(Instant.parse(snap.activatedAt()), ZoneOffset.UTC);
				if (from.isBefore(today.minusDays(89))) {
					from = today.minusDays(89);
				}
				long spent = pinterest.getCampaignSpendMicros(access, snap.adAccountId(), snap.campaignId(), from, today);
				long effectiveSpent = Math.max(spent, snap.spentMicros());
				long capThreshold = Math.max(0L, properties.getPaidLifetimeBudgetMicros() - CAP_MARGIN_MICROS);
				boolean capReached = effectiveSpent >= capThreshold;
				if (capReached && !hardStopped) {
					if (mayBeRunning) {
						try {
							pinterest.pauseCampaign(access, snap.adAccountId(), snap.campaignId());
							mayBeRunning = false;
							currentStatus = "PAUSED";
							hardStopped = true;
							updateSettings(channelId, s -> {
								mergeSpend(s, effectiveSpent);
								s.put("campaignStatus", "PAUSED");
								s.put("hardStopped", true);
								s.put("pausePending", false);
								s.put("pausedAt", now.toString());
								s.put("note", "Stopped at $50. The paid test is finished.");
							});
						}
						catch (Exception ex) {
							updateSettings(channelId, s -> {
								mergeSpend(s, effectiveSpent);
								s.put("pausePending", true);
								s.put("note", "Could not pause the ad. Pause it in Pinterest Ads now.");
							});
						}
					}
					else {
						hardStopped = true;
						updateSettings(channelId, s -> {
							mergeSpend(s, effectiveSpent);
							s.put("hardStopped", true);
							s.put("note", "Stopped at $50. The paid test is finished.");
						});
					}
				}
				else if (effectiveSpent > snap.spentMicros() || (!snap.enabled() && !mayBeRunning && snap.pausedAt() == null)) {
					boolean recordPausedAt = !snap.enabled() && !mayBeRunning && snap.pausedAt() == null;
					updateSettings(channelId, s -> {
						mergeSpend(s, effectiveSpent);
						if (recordPausedAt && text(s.get("pausedAt")) == null) {
							s.put("pausedAt", now.toString());
						}
					});
				}
			}
			catch (Exception ex) {
				log.warn("Could not read spend channelId={}: {}", channelId, ex.getMessage());
			}
		}

		if (snap.adId() != null && mayBeRunning && "ACTIVE".equals(currentStatus) && !hardStopped) {
			try {
				AdReview review = pinterest.getAdReview(access, snap.adAccountId(), snap.adId());
				if (review.reviewStatus() != null) {
					if ("REJECTED".equalsIgnoreCase(review.reviewStatus())) {
						String rejectedNote = "Pinterest rejected the ad: " + rejectionReason(review);
						try {
							pinterest.pauseCampaign(access, snap.adAccountId(), snap.campaignId());
							updateSettings(channelId, s -> {
								s.put("adReview", review.reviewStatus());
								s.put("campaignStatus", "REJECTED");
								s.put("pausePending", false);
								s.put("pausedAt", now.toString());
								s.put("note", rejectedNote);
							});
						}
						catch (Exception ex) {
							updateSettings(channelId, s -> {
								s.put("adReview", review.reviewStatus());
								s.put("campaignStatus", "REJECTED");
								s.put("pausePending", true);
								s.put("note", rejectedNote);
							});
						}
					}
					else if ("PENDING".equalsIgnoreCase(review.reviewStatus())) {
						updateSettings(channelId, s -> {
							if ("ACTIVE".equals(text(s.get("campaignStatus")))
									&& !Boolean.TRUE.equals(s.get("hardStopped"))
									&& !Boolean.TRUE.equals(s.get("pausePending"))) {
								s.put("adReview", review.reviewStatus());
								s.put("note", "Pinterest is reviewing the ad. This can take up to 24 hours. "
										+ "Nothing is spent until it is approved.");
							}
						});
					}
					else if ("APPROVED".equalsIgnoreCase(review.reviewStatus())) {
						updateSettings(channelId, s -> {
							if ("ACTIVE".equals(text(s.get("campaignStatus")))
									&& !Boolean.TRUE.equals(s.get("hardStopped"))
									&& !Boolean.TRUE.equals(s.get("pausePending"))) {
								s.put("adReview", review.reviewStatus());
								s.put("note", "Ad is running: $5 a day to your product page, stops at $50.");
							}
						});
					}
					else {
						updateSettings(channelId, s -> s.put("adReview", review.reviewStatus()));
					}
				}
			}
			catch (Exception ex) {
				log.warn("Could not read ad review channelId={}: {}", channelId, ex.getMessage());
			}
		}
	}

	private CheckSnapshot loadCheckSnapshot(Long channelId) {
		return tx().execute(status -> {
			RelayChannel channel = channels.findById(channelId).orElse(null);
			if (channel == null || channel.getProduct() == null || channel.getProduct().getUser() == null) {
				return null;
			}
			Map<String, Object> settings = readSettings(channel);
			Long productId = channel.getProduct().getId();
			Long userId = channel.getProduct().getUser().getId();
			long spentMicros = settings.get("spentMicros") instanceof Number n ? n.longValue() : 0L;
			return new CheckSnapshot(
					channelId,
					productId,
					userId,
					channel.isEnabled(),
					subscriptionAccess.hasActivePlan(userId),
					text(settings.get("adAccountId")),
					text(settings.get("campaignId")),
					text(settings.get("adId")),
					text(settings.get("campaignStatus")),
					Boolean.TRUE.equals(settings.get("pausePending")),
					Boolean.TRUE.equals(settings.get("hardStopped")),
					text(settings.get("activatedAt")),
					text(settings.get("pausedAt")),
					text(settings.get("startingAt")),
					spentMicros,
					mayBeRunning(settings));
		});
	}

	private static boolean isPastLateSpendWindow(String pausedAt, Instant now) {
		if (pausedAt == null) {
			return false;
		}
		try {
			return Instant.parse(pausedAt).isBefore(now.minus(LATE_SPEND_WINDOW));
		}
		catch (Exception ignored) {
			return false;
		}
	}

	private static void mergeSpend(Map<String, Object> settings, long spendMicros) {
		long previous = settings.get("spentMicros") instanceof Number n ? n.longValue() : 0L;
		if (spendMicros > previous) {
			settings.put("spentMicros", spendMicros);
		}
	}

	/** Joins a failure reason into a clean sentence without duplicating "approve again". */
	static String failureNote(String rawReason) {
		String reason = rawReason == null ? "" : rawReason.trim();
		if (reason.isEmpty()) {
			return "Ads are not running. Approve again to try once more.";
		}
		char last = reason.charAt(reason.length() - 1);
		String sentence = (last == '.' || last == '!' || last == '?') ? reason : reason + ".";
		if (reason.toLowerCase(Locale.ROOT).contains("approve again")) {
			return "Ads are not running: " + sentence;
		}
		return "Ads are not running: " + sentence + " Approve again to try once more.";
	}

	private static String rejectionReason(AdReview review) {
		if (review.rejectionLabels() != null && !review.rejectionLabels().isEmpty()) {
			return String.join(", ", review.rejectionLabels());
		}
		if (review.rejectedReasons() != null && !review.rejectedReasons().isEmpty()) {
			return String.join(", ", review.rejectedReasons());
		}
		return "check the ad in Pinterest Ads";
	}

	/** Throws on corrupt JSON so we never silently treat an existing campaign as missing. */
	private Map<String, Object> readSettings(RelayChannel channel) {
		if (channel.getSettingsJson() == null || channel.getSettingsJson().isBlank()) {
			return new LinkedHashMap<>();
		}
		try {
			Map<String, Object> parsed = objectMapper.readValue(channel.getSettingsJson(), new TypeReference<>() {
			});
			return parsed != null ? new LinkedHashMap<>(parsed) : new LinkedHashMap<>();
		}
		catch (Exception ex) {
			throw new IllegalStateException("Could not parse paid channel settings", ex);
		}
	}

	/**
	 * The only way PaidAdsService writes settings outside the initial/final start transactions:
	 * locks the product row, re-reads fresh settings, merges changes, and never touches enabled.
	 */
	void updateSettings(Long channelId, Consumer<Map<String, Object>> mutator) {
		tx().executeWithoutResult(status -> {
			Long productId = channels.findProductIdById(channelId).orElse(null);
			if (productId != null) {
				products.findByIdForUpdate(productId);
			}
			RelayChannel fresh = channels.findById(channelId).orElse(null);
			if (fresh == null) {
				return;
			}
			Map<String, Object> settings = readSettings(fresh);
			mutator.accept(settings);
			writeChannelSettings(fresh, settings);
		});
	}

	private void writeChannelSettings(RelayChannel channel, Map<String, Object> settings) {
		try {
			channel.setSettingsJson(objectMapper.writeValueAsString(settings));
			channels.save(channel);
		}
		catch (Exception ex) {
			throw new IllegalStateException("Could not save paid settings channelId=" + channel.getId(), ex);
		}
	}

	private String token(Long userId) {
		RelayServiceConnection conn = connections
				.findFirstByUserIdAndServiceIdIgnoreCaseAndStatusOrderByCreatedAtDesc(
						userId, "pinterest", RelayServiceStatus.CONNECTED)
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
