package com.expnai.relay.features.promote.worker;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import com.expnai.relay.common.persistence.AuditUserContext;
import com.expnai.relay.domain.entity.RelayBrand;
import com.expnai.relay.domain.entity.RelayProduct;
import com.expnai.relay.domain.entity.RelayPromoAsset;
import com.expnai.relay.domain.entity.RelayServiceConnection;
import com.expnai.relay.domain.entity.RelayThreadMessage;
import com.expnai.relay.domain.entity.RelayWhopProduct;
import com.expnai.relay.domain.enums.RelayPromoAssetStatus;
import com.expnai.relay.domain.enums.RelayPromoAssetType;
import com.expnai.relay.domain.enums.RelayServiceStatus;
import com.expnai.relay.domain.enums.RelayThreadWho;
import com.expnai.relay.domain.repository.RelayBrandRepository;
import com.expnai.relay.domain.repository.RelayPromoAssetRepository;
import com.expnai.relay.domain.repository.RelayServiceConnectionRepository;
import com.expnai.relay.domain.repository.RelayThreadMessageRepository;
import com.expnai.relay.domain.repository.RelayWhopProductRepository;
import com.expnai.relay.features.promote.higgsfield.HiggsfieldClient;
import com.expnai.relay.features.promote.render.runtime.FlipThroughTextLayout;
import com.expnai.relay.features.promote.service.PromoCaptionBuilder;
import com.expnai.relay.features.promote.service.PromoLinkBuilder;
import com.expnai.relay.features.promote.service.PromoPostResults;
import com.expnai.relay.features.promote.service.PromoPostResults.PlatformPostResult;
import com.expnai.relay.features.promote.service.PromoPromiseResolver;
import com.expnai.relay.features.reach.ReachAuthException;
import com.expnai.relay.features.reach.ReachPublishClient;
import com.expnai.relay.features.reach.ReachPublishClient.ReachPublishResult;
import com.expnai.relay.features.reach.ReachTokenStore;
import com.expnai.relay.features.reach.ReachTokenStore.Tokens;
import com.expnai.relay.features.subscription.service.SubscriptionAccessService;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Posts at most one due scheduled Short per tick to each selected YouTube / TikTok platform.
 * <p>
 * Invariants:
 * - Nothing posts until {@code promote/schedule} sets {@code status=SCHEDULED} and {@code scheduledFor}.
 * - Only YouTube and TikTok are scheduled/posted (never Instagram).
 * - Per-platform results are stored as structured JSON objects in {@code postResultsJson} (while still
 *   reading legacy string values). Already-succeeded platforms are never posted twice.
 * - Transient failures retry up to 3 attempts; auth errors (401/403, token refresh failure, disconnected)
 *   mark {@code reconnect} immediately without retrying.
 * - Once every target platform has succeeded or permanently failed, {@code postedAt} is set so the asset
 *   leaves the due queue and {@code errorMessage} summarizes any failures (null if all succeeded).
 */
@Service
public class PromoteScheduleWorker {

	private static final Logger log = LoggerFactory.getLogger(PromoteScheduleWorker.class);

	private final RelayPromoAssetRepository promoAssetRepository;
	private final RelayServiceConnectionRepository connectionRepository;
	private final RelayBrandRepository brandRepository;
	private final RelayWhopProductRepository whopProductRepository;
	private final RelayThreadMessageRepository threadMessageRepository;
	private final ReachTokenStore tokenStore;
	private final ReachPublishClient publishClient;
	private final ObjectMapper objectMapper;
	private final TransactionTemplate transactionTemplate;
	private final PromoPromiseResolver promiseResolver;
	private final SubscriptionAccessService subscriptionAccess;

	@Autowired
	public PromoteScheduleWorker(
			RelayPromoAssetRepository promoAssetRepository,
			RelayServiceConnectionRepository connectionRepository,
			RelayBrandRepository brandRepository,
			RelayWhopProductRepository whopProductRepository,
			RelayThreadMessageRepository threadMessageRepository,
			ReachTokenStore tokenStore,
			ReachPublishClient publishClient,
			ObjectMapper objectMapper,
			TransactionTemplate transactionTemplate,
			PromoPromiseResolver promiseResolver,
			SubscriptionAccessService subscriptionAccess) {
		this.promoAssetRepository = promoAssetRepository;
		this.connectionRepository = connectionRepository;
		this.brandRepository = brandRepository;
		this.whopProductRepository = whopProductRepository;
		this.threadMessageRepository = threadMessageRepository;
		this.tokenStore = tokenStore;
		this.publishClient = publishClient;
		this.objectMapper = objectMapper;
		this.transactionTemplate = transactionTemplate;
		this.promiseResolver = promiseResolver;
		this.subscriptionAccess = subscriptionAccess;
	}

	public void tick() {
		List<RelayPromoAsset> due = promoAssetRepository.findDueScheduledPosts(
				RelayPromoAssetStatus.SCHEDULED, Instant.now());
		for (RelayPromoAsset asset : due) {
			try {
				PauseOutcome outcome = pauseIfNoPlan(asset);
				if (outcome != PauseOutcome.POST) {
					continue;
				}
				// One Short per tick keeps the one/day cadence honest even if the poller is late.
				transactionTemplate.executeWithoutResult(status -> postAsset(asset.getId()));
				return;
			}
			catch (RuntimeException ex) {
				log.warn("Promo asset {} could not be handled: {}", asset.getId(), ex.toString());
			}
		}
	}

	/** Skips an item whose re-read row is no longer due, or pauses the product's series when the owner has no plan. */
	private enum PauseOutcome { POST, SKIP, PAUSED }

	private PauseOutcome pauseIfNoPlan(RelayPromoAsset asset) {
		if (asset.getId() == null) {
			return PauseOutcome.POST;
		}
		return transactionTemplate.execute(status -> {
			RelayPromoAsset fresh = promoAssetRepository.findById(asset.getId()).orElse(null);
			if (fresh == null || fresh.getStatus() != RelayPromoAssetStatus.SCHEDULED
					|| fresh.getScheduledFor() == null || fresh.getPostedAt() != null
					|| fresh.getScheduledFor().isAfter(Instant.now())) {
				return PauseOutcome.SKIP;
			}
			RelayProduct product = fresh.getProduct();
			if (product == null || product.getUser() == null || product.getUser().getId() == null) {
				return PauseOutcome.POST;
			}
			if (subscriptionAccess.hasActivePlan(product.getUser().getId())) {
				return PauseOutcome.POST;
			}
			List<RelayPromoAsset> scheduled = promoAssetRepository.findScheduledForProduct(
					product.getId(), RelayPromoAssetStatus.SCHEDULED);
			Duration shift = shiftFor(scheduled);
			if (shift == null) {
				return PauseOutcome.PAUSED;
			}
			for (RelayPromoAsset item : scheduled) {
				if (item.getScheduledFor() != null) {
					item.setScheduledFor(item.getScheduledFor().plus(shift));
					promoAssetRepository.save(item);
				}
			}
			return PauseOutcome.PAUSED;
		});
	}

	/**
	 * Smallest whole-day shift that puts the first scheduled asset in the future, or null when
	 * nothing is due. One day when the first asset is less than a day late.
	 */
	private static Duration shiftFor(List<RelayPromoAsset> scheduled) {
		Instant first = null;
		for (RelayPromoAsset item : scheduled) {
			if (item.getScheduledFor() != null && (first == null || item.getScheduledFor().isBefore(first))) {
				first = item.getScheduledFor();
			}
		}
		if (first == null || !first.isBefore(Instant.now())) {
			return null;
		}
		long days = Duration.between(first, Instant.now()).toDays() + 1;
		return Duration.ofDays(Math.max(1, days));
	}

	void postAsset(Long assetId) {
		RelayPromoAsset asset = promoAssetRepository.findById(assetId).orElse(null);
		if (asset == null
				|| asset.getStatus() != RelayPromoAssetStatus.SCHEDULED
				|| asset.getScheduledFor() == null
				|| asset.getPostedAt() != null
				|| asset.getUrl() == null) {
			return;
		}
		if (!HiggsfieldClient.isPlayableHttpsUrl(asset.getUrl())) {
			log.warn("Promo asset {} has no playable https video URL yet; skipping post", assetId);
			return;
		}
		RelayProduct product = asset.getProduct();
		Long userId = product != null && product.getUser() != null
				? product.getUser().getId()
				: null;
		if (userId == null) {
			return;
		}

		AuditUserContext.setCurrentUserId(userId);
		try {
			List<String> targetPlatforms = resolveTargetPlatforms(asset, userId);
			if (targetPlatforms.isEmpty()) {
				return;
			}

			int variantIndex = resolveVariantIndex(product.getId(), assetId);
			int shortNumber = variantIndex + 1;
			String checkoutUrl = resolveCheckoutUrl(product.getId());
			String bookTitle = resolveBookTitle(product);
			String promise = promiseResolver != null ? promiseResolver.resolve(product, bookTitle) : null;
			String title = (asset.getTitle() != null && !asset.getTitle().isBlank())
					? asset.getTitle().trim()
					: PromoCaptionBuilder.title(bookTitle, promise, variantIndex);
			if (promise != null && !promise.isBlank()
					&& (FlipThroughTextLayout.isGenericLegacyTitle(title)
							|| PromoCaptionBuilder.isAutoTitle(bookTitle, title))) {
				title = PromoCaptionBuilder.title(bookTitle, promise, variantIndex);
			}
			String baseCaption;
			if (asset.getCaption() != null && !asset.getCaption().isBlank()
					&& !(promise != null && !promise.isBlank() && PromoCaptionBuilder.isAutoCaption(bookTitle, asset.getCaption()))) {
				baseCaption = asset.getCaption().trim();
			}
			else if (asset.getCaption() == null || asset.getCaption().isBlank()) {
				baseCaption = title;
			}
			else {
				baseCaption = PromoCaptionBuilder.baseCaption(bookTitle, promise, variantIndex);
			}

			Map<String, PlatformPostResult> results = PromoPostResults.read(objectMapper, asset.getPostResultsJson());

			for (String platform : targetPlatforms) {
				PlatformPostResult existing = results.get(platform);
				if (existing != null && existing.isTerminal(PromoPostResults.MAX_ATTEMPTS)) {
					continue;
				}
				int attempt = (existing != null ? existing.attempts() : 0) + 1;

				var connOpt = connectionRepository
						.findFirstByUserIdAndServiceIdIgnoreCaseAndStatusOrderByCreatedAtDesc(
								userId, platform, RelayServiceStatus.CONNECTED);
				if (connOpt.isEmpty()) {
					String reconnectMsg = reconnectMessage(platform);
					results.put(platform, PlatformPostResult.reconnect(reconnectMsg, attempt));
					saveThread(product, failureThreadMessage(shortNumber, platform, reconnectMsg));
					log.warn("Promo asset {} platform {} not connected; marked reconnect", assetId, platform);
					continue;
				}

				RelayServiceConnection conn = connOpt.get();
				String link = PromoLinkBuilder.shortUtmLink(checkoutUrl, platform, shortNumber);
				String platformCaption = PromoCaptionBuilder.caption(baseCaption, link, platform);
				Consumer<Tokens> onTokenRefreshed = refreshed -> tokenStore.store(conn, refreshed);

				try {
					Tokens tokens = tokenStore.require(conn);
					if ("youtube".equals(platform)) {
						String externalId = publishClient.publishYouTube(
								tokens, title, platformCaption, asset.getUrl(), onTokenRefreshed);
						String finalId = externalId != null && !externalId.isBlank() ? externalId.trim() : "ok";
						results.put("youtube", PlatformPostResult.posted(finalId));
						String shortsUrl = PromoPostResults.youtubeShortsUrl(finalId);
						saveThread(product, shortsUrl != null
								? "Posted Short " + shortNumber + " to YouTube: " + shortsUrl
								: "Posted Short " + shortNumber + " to YouTube.");
						log.info("Posted promo asset {} to youtube as {}", assetId, finalId);
					}
					else if ("tiktok".equals(platform)) {
						ReachPublishResult res = publishClient.publishTikTokWithStatus(
								tokens, platformCaption, asset.getUrl(), onTokenRefreshed);
						String finalId = res != null && res.id() != null && !res.id().isBlank()
								? res.id().trim()
								: "ok";
						String status = res != null && PromoPostResults.STATUS_PROCESSING.equalsIgnoreCase(res.status())
								? PromoPostResults.STATUS_PROCESSING
								: PromoPostResults.STATUS_POSTED;
						String privacy = res != null ? res.privacyLevel() : null;
						String postId = res != null ? res.postId() : null;
						String username = res != null ? res.username() : null;
						PlatformPostResult entry = PromoPostResults.STATUS_PROCESSING.equals(status)
								? PlatformPostResult.processing(finalId, privacy, username)
								: PlatformPostResult.posted(finalId, privacy, postId, username);
						results.put("tiktok", entry);
						saveThread(product, tiktokSuccessThreadMessage(shortNumber, status, privacy));
						log.info("Posted promo asset {} to tiktok as {} (status={})", assetId, finalId, status);
					}
				}
				catch (Exception ex) {
					if (isAuthError(ex)) {
						String reconnectMsg = reconnectMessage(platform);
						results.put(platform, PlatformPostResult.reconnect(reconnectMsg, attempt));
						saveThread(product, failureThreadMessage(shortNumber, platform, reconnectMsg));
						log.warn("Post promo asset {} to {} needs reconnect ({})",
								assetId, platform, ex.getClass().getSimpleName());
					}
					else {
						String reason = friendlyError(ex.getMessage());
						results.put(platform, PlatformPostResult.failed(reason, attempt));
						if (attempt >= PromoPostResults.MAX_ATTEMPTS) {
							saveThread(product, failureThreadMessage(shortNumber, platform, reason));
							log.warn("Post promo asset {} to {} permanently failed after {} attempts: {}",
									assetId, platform, attempt, reason);
						}
						else {
							log.warn("Post promo asset {} to {} failed (attempt {}/{}): {}",
									assetId, platform, attempt, PromoPostResults.MAX_ATTEMPTS, reason);
						}
					}
				}
			}

			asset.setPostResultsJson(PromoPostResults.write(objectMapper, results));

			boolean allTerminal = targetPlatforms.stream().allMatch(p -> {
				PlatformPostResult r = results.get(p);
				return r != null && r.isTerminal(PromoPostResults.MAX_ATTEMPTS);
			});
			if (allTerminal) {
				asset.setPostedAt(Instant.now());
				List<String> failureSummaries = new ArrayList<>();
				for (String p : targetPlatforms) {
					PlatformPostResult r = results.get(p);
					if (r != null && !r.isSuccess() && !PromoPostResults.STATUS_CANCELLED.equals(r.status())) {
						String detail = r.error() != null && !r.error().isBlank() ? r.error() : "Posting failed";
						failureSummaries.add(PromoPostResults.platformDisplayName(p) + ": " + detail);
					}
				}
				asset.setErrorMessage(failureSummaries.isEmpty() ? null : String.join("; ", failureSummaries));
			}

			promoAssetRepository.save(asset);
		}
		finally {
			AuditUserContext.clear();
		}
	}

	private List<String> resolveTargetPlatforms(RelayPromoAsset asset, Long userId) {
		List<String> scheduled = PromoPostResults.parsePlatforms(asset.getSchedulePlatforms());
		if (!scheduled.isEmpty()) {
			return scheduled;
		}
		// Fallback for legacy scheduled rows: connected YouTube / TikTok only (never Instagram).
		List<String> connected = new ArrayList<>();
		for (String p : PromoPostResults.SUPPORTED_PLATFORMS) {
			if (connectionRepository
					.findFirstByUserIdAndServiceIdIgnoreCaseAndStatusOrderByCreatedAtDesc(
							userId, p, RelayServiceStatus.CONNECTED)
					.isPresent()) {
				connected.add(p);
			}
		}
		return connected;
	}

	private int resolveVariantIndex(Long productId, Long assetId) {
		if (productId == null || assetId == null) {
			return 0;
		}
		List<RelayPromoAsset> videos = promoAssetRepository
				.findByProductIdAndAssetTypeOrderByIdAsc(productId, RelayPromoAssetType.VIDEO);
		if (videos == null || videos.isEmpty()) {
			return 0;
		}
		for (int i = 0; i < videos.size(); i++) {
			RelayPromoAsset candidate = videos.get(i);
			if (candidate != null && assetId.equals(candidate.getId())) {
				return i;
			}
		}
		return 0;
	}

	private String resolveBookTitle(RelayProduct product) {
		if (product == null) {
			return null;
		}
		if (brandRepository != null && product.getId() != null) {
			String brandTitle = brandRepository.findByProductId(product.getId())
					.map(RelayBrand::getTitle)
					.filter(t -> t != null && !t.isBlank())
					.orElse(null);
			if (brandTitle != null) {
				return brandTitle.trim();
			}
		}
		return product.getName();
	}

	private String resolveCheckoutUrl(Long productId) {
		if (whopProductRepository == null || productId == null) {
			return null;
		}
		return whopProductRepository.findByProductId(productId)
				.map(RelayWhopProduct::getCheckoutUrl)
				.filter(u -> u != null && !u.isBlank())
				.map(String::trim)
				.orElse(null);
	}

	private void saveThread(RelayProduct product, String text) {
		if (threadMessageRepository == null || product == null || text == null || text.isBlank()) {
			return;
		}
		RelayThreadMessage msg = new RelayThreadMessage();
		msg.setProduct(product);
		msg.setWho(RelayThreadWho.RELAY);
		msg.setText(text);
		threadMessageRepository.save(msg);
	}

	static boolean isAuthError(Throwable ex) {
		if (ex == null) {
			return false;
		}
		if (ex instanceof ReachAuthException) {
			return true;
		}
		String msg = ex.getMessage();
		if (msg == null || msg.isBlank()) {
			return false;
		}
		String lower = msg.toLowerCase(Locale.ROOT);
		return lower.contains("http 401")
				|| lower.contains("http 403")
				|| lower.contains("401 unauthorized")
				|| lower.contains("403 forbidden")
				|| lower.contains("reconnect ")
				|| lower.contains("authorization expired")
				|| lower.contains("invalid_grant")
				|| lower.contains("access_token_invalid")
				|| lower.contains("token refresh");
	}

	private static String reconnectMessage(String platform) {
		return "Reconnect " + PromoPostResults.platformDisplayName(platform) + " in Connections.";
	}

	private static String tiktokSuccessThreadMessage(int shortNumber, String status, String privacy) {
		boolean isPrivate = "SELF_ONLY".equalsIgnoreCase(privacy);
		boolean isProcessing = PromoPostResults.STATUS_PROCESSING.equals(status);
		if (isPrivate && isProcessing) {
			return "Sent Short " + shortNumber + " to TikTok (private — only visible to you; still processing).";
		}
		if (isPrivate) {
			return "Sent Short " + shortNumber + " to TikTok (private — only visible to you).";
		}
		if (isProcessing) {
			return "Sent Short " + shortNumber + " to TikTok (still processing).";
		}
		return "Sent Short " + shortNumber + " to TikTok.";
	}

	private static String failureThreadMessage(int shortNumber, String platform, String reason) {
		String clean = reason != null ? reason.trim() : "Posting failed";
		while (clean.endsWith(".")) {
			clean = clean.substring(0, clean.length() - 1).trim();
		}
		return "Couldn't post Short " + shortNumber + " to "
				+ PromoPostResults.platformDisplayName(platform)
				+ ": " + clean + ". Retry from Promote.";
	}

	private static String friendlyError(String raw) {
		if (raw == null || raw.isBlank()) {
			return "Posting failed.";
		}
		String trimmed = raw.trim();
		return trimmed.length() <= 180 ? trimmed : trimmed.substring(0, 180) + "…";
	}
}
