package com.expnai.relay.features.promote.worker;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import com.expnai.relay.common.persistence.AuditUserContext;
import com.expnai.relay.domain.entity.RelayProduct;
import com.expnai.relay.domain.entity.RelayPromoAsset;
import com.expnai.relay.domain.entity.RelayServiceConnection;
import com.expnai.relay.domain.enums.RelayPromoAssetType;
import com.expnai.relay.domain.enums.RelayServiceStatus;
import com.expnai.relay.domain.repository.RelayPromoAssetRepository;
import com.expnai.relay.domain.repository.RelayServiceConnectionRepository;
import com.expnai.relay.features.promote.service.PromoPostResults;
import com.expnai.relay.features.promote.service.PromoPostResults.PlatformPostResult;
import com.expnai.relay.features.reach.ReachAuthException;
import com.expnai.relay.features.reach.ReachPublishClient;
import com.expnai.relay.features.reach.ReachPublishClient.TikTokPublishStatus;
import com.expnai.relay.features.reach.ReachTokenStore;
import com.expnai.relay.features.reach.ReachTokenStore.Tokens;
import com.fasterxml.jackson.databind.ObjectMapper;

import lombok.RequiredArgsConstructor;

/**
 * Polls TikTok status/fetch for recently posted Shorts to resolve {@code processing} posts
 * and backfill public {@code postId} / {@code username} once TikTok moderation finishes.
 */
@Service
@RequiredArgsConstructor
public class TikTokPostLinkService {

	private static final Logger log = LoggerFactory.getLogger(TikTokPostLinkService.class);

	static final int MAX_CHECKS_PER_RUN = 20;
	static final Duration LOOKBACK = Duration.ofDays(3);

	private final RelayPromoAssetRepository promoAssetRepository;
	private final RelayServiceConnectionRepository connectionRepository;
	private final ReachTokenStore tokenStore;
	private final ReachPublishClient publishClient;
	private final ObjectMapper objectMapper;
	private final TransactionTemplate transactionTemplate;

	public void checkPending() {
		Instant since = Instant.now().minus(LOOKBACK);
		List<RelayPromoAsset> candidates = promoAssetRepository.findRecentlyPostedVideos(
				RelayPromoAssetType.VIDEO, since);
		int checked = 0;
		for (RelayPromoAsset candidate : candidates) {
			if (checked >= MAX_CHECKS_PER_RUN) {
				break;
			}
			if (candidate == null || candidate.getId() == null) {
				continue;
			}
			PlatformPostResult initial = PromoPostResults.read(objectMapper, candidate.getPostResultsJson())
					.get("tiktok");
			if (!needsCheck(initial)) {
				continue;
			}
			try {
				if (checkOne(candidate.getId())) {
					checked++;
				}
			}
			catch (RuntimeException ex) {
				log.warn("TikTok link check failed for asset {}: {}", candidate.getId(), ex.getMessage());
			}
		}
	}

	static boolean needsCheck(PlatformPostResult tiktok) {
		if (tiktok == null) {
			return false;
		}
		String publishId = tiktok.id();
		if (publishId == null || publishId.isBlank() || "ok".equalsIgnoreCase(publishId.trim())) {
			return false;
		}
		if (PromoPostResults.STATUS_PROCESSING.equals(tiktok.status())) {
			return true;
		}
		if (PromoPostResults.STATUS_POSTED.equals(tiktok.status())) {
			boolean isPrivate = ReachPublishClient.TIKTOK_SELF_ONLY.equalsIgnoreCase(tiktok.privacy());
			boolean missingPostId = tiktok.postId() == null || tiktok.postId().isBlank();
			return !isPrivate && missingPostId;
		}
		return false;
	}

	private boolean checkOne(Long assetId) {
		CheckContext ctx = transactionTemplate.execute(status -> loadContext(assetId));
		if (ctx == null) {
			return false;
		}

		AtomicReference<Tokens> currentTokens = new AtomicReference<>(ctx.tokens());
		Consumer<Tokens> onTokenRefreshed = refreshed -> {
			currentTokens.set(refreshed);
			transactionTemplate.executeWithoutResult(status -> {
				AuditUserContext.setCurrentUserId(ctx.userId());
				try {
					RelayServiceConnection conn = ctx.connectionId() != null
							? connectionRepository.findById(ctx.connectionId()).orElse(null)
							: connectionRepository
									.findFirstByUserIdAndServiceIdIgnoreCaseAndStatusOrderByCreatedAtDesc(
											ctx.userId(), "tiktok", RelayServiceStatus.CONNECTED)
									.orElse(null);
					if (conn != null) {
						tokenStore.store(conn, refreshed);
					}
				}
				finally {
					AuditUserContext.clear();
				}
			});
		};

		TikTokPublishStatus remote;
		try {
			remote = publishClient.fetchTikTokPublishStatus(currentTokens.get(), ctx.publishId(), onTokenRefreshed);
		}
		catch (ReachAuthException ex) {
			log.debug("TikTok link check auth error for asset {}; skipping", assetId);
			return true;
		}

		if (remote == null || remote.status() == null || remote.status().isBlank()) {
			return true;
		}

		String remoteStatus = remote.status().trim();
		if ("PUBLISH_COMPLETE".equalsIgnoreCase(remoteStatus)) {
			String postId = hasText(remote.postId()) ? remote.postId().trim() : null;
			boolean wasProcessing = PromoPostResults.STATUS_PROCESSING.equals(ctx.status());
			if (!wasProcessing && postId == null) {
				return true;
			}
			String username = ctx.username();
			boolean isPrivate = ReachPublishClient.TIKTOK_SELF_ONLY.equalsIgnoreCase(ctx.privacy());
			if (!hasText(username) && (!isPrivate || postId != null)) {
				try {
					username = publishClient.fetchTikTokCreatorUsername(currentTokens.get(), onTokenRefreshed);
				}
				catch (ReachAuthException ex) {
					log.debug("TikTok creator info auth error for asset {}; skipping", assetId);
					return true;
				}
			}
			String finalUsername = hasText(username) ? username.trim() : null;
			transactionTemplate.executeWithoutResult(
					status -> saveCompleted(ctx, postId, finalUsername));
		}
		else if ("FAILED".equalsIgnoreCase(remoteStatus)) {
			if (!PromoPostResults.STATUS_PROCESSING.equals(ctx.status())) {
				return true;
			}
			String reason = hasText(remote.failReason())
					? "TikTok publish failed: " + remote.failReason().trim()
					: "TikTok publish failed.";
			transactionTemplate.executeWithoutResult(
					status -> saveFailed(ctx, reason));
		}
		return true;
	}

	private CheckContext loadContext(Long assetId) {
		RelayPromoAsset fresh = promoAssetRepository.findById(assetId).orElse(null);
		if (fresh == null || fresh.getPostedAt() == null) {
			return null;
		}
		PlatformPostResult tt = PromoPostResults.read(objectMapper, fresh.getPostResultsJson()).get("tiktok");
		if (!needsCheck(tt)) {
			return null;
		}
		RelayProduct product = fresh.getProduct();
		Long userId = product != null && product.getUser() != null ? product.getUser().getId() : null;
		if (userId == null) {
			return null;
		}
		var connOpt = connectionRepository
				.findFirstByUserIdAndServiceIdIgnoreCaseAndStatusOrderByCreatedAtDesc(
						userId, "tiktok", RelayServiceStatus.CONNECTED);
		if (connOpt.isEmpty()) {
			log.debug("TikTok link check skipped for asset {}: no connected TikTok account", assetId);
			return null;
		}
		RelayServiceConnection conn = connOpt.get();
		Tokens tokens = tokenStore.readQuiet(conn);
		if (tokens == null || !hasText(tokens.accessToken())) {
			log.debug("TikTok link check skipped for asset {}: missing TikTok tokens", assetId);
			return null;
		}
		return new CheckContext(
				assetId,
				userId,
				conn.getId(),
				tokens,
				tt.id().trim(),
				tt.status(),
				tt.privacy(),
				tt.username());
	}

	private void saveCompleted(CheckContext ctx, String newPostId, String newUsername) {
		AuditUserContext.setCurrentUserId(ctx.userId());
		try {
			RelayPromoAsset fresh = promoAssetRepository.findById(ctx.assetId()).orElse(null);
			if (fresh == null || fresh.getPostedAt() == null) {
				return;
			}
			Map<String, PlatformPostResult> results = PromoPostResults.read(objectMapper, fresh.getPostResultsJson());
			PlatformPostResult current = results.get("tiktok");
			if (current == null || current.id() == null || !ctx.publishId().equals(current.id().trim())) {
				return;
			}
			String mergedPostId = hasText(newPostId) ? newPostId : current.postId();
			String mergedUsername = hasText(newUsername) ? newUsername : current.username();
			results.put("tiktok", PlatformPostResult.posted(
					current.id(), current.privacy(), mergedPostId, mergedUsername));
			fresh.setPostResultsJson(PromoPostResults.write(objectMapper, results));
			promoAssetRepository.save(fresh);
		}
		finally {
			AuditUserContext.clear();
		}
	}

	private void saveFailed(CheckContext ctx, String reason) {
		AuditUserContext.setCurrentUserId(ctx.userId());
		try {
			RelayPromoAsset fresh = promoAssetRepository.findById(ctx.assetId()).orElse(null);
			if (fresh == null || fresh.getPostedAt() == null) {
				return;
			}
			Map<String, PlatformPostResult> results = PromoPostResults.read(objectMapper, fresh.getPostResultsJson());
			PlatformPostResult current = results.get("tiktok");
			if (current == null || current.id() == null || !ctx.publishId().equals(current.id().trim())) {
				return;
			}
			if (!PromoPostResults.STATUS_PROCESSING.equals(current.status())) {
				return;
			}
			results.put("tiktok", PlatformPostResult.failed(reason, PromoPostResults.MAX_ATTEMPTS));
			fresh.setPostResultsJson(PromoPostResults.write(objectMapper, results));
			promoAssetRepository.save(fresh);
		}
		finally {
			AuditUserContext.clear();
		}
	}

	private static boolean hasText(String value) {
		return value != null && !value.isBlank();
	}

	private record CheckContext(
			Long assetId,
			Long userId,
			Long connectionId,
			Tokens tokens,
			String publishId,
			String status,
			String privacy,
			String username) {
	}
}
