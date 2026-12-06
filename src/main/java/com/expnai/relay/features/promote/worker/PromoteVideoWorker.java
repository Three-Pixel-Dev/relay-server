package com.expnai.relay.features.promote.worker;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.util.List;
import java.util.Locale;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import com.expnai.relay.common.exception.BusinessRuleException;
import com.expnai.relay.common.logging.RelayTrace;
import com.expnai.relay.common.persistence.AuditUserContext;
import com.expnai.relay.domain.entity.RelayProduct;
import com.expnai.relay.domain.entity.RelayPromoAsset;
import com.expnai.relay.domain.entity.RelayThreadMessage;
import com.expnai.relay.domain.enums.RelayPromoAssetStatus;
import com.expnai.relay.domain.enums.RelayThreadWho;
import com.expnai.relay.domain.repository.RelayProductRepository;
import com.expnai.relay.domain.repository.RelayPromoAssetRepository;
import com.expnai.relay.domain.repository.RelayThreadMessageRepository;
import com.expnai.relay.features.product.sse.ProductSseHub;
import com.expnai.relay.features.promote.higgsfield.HiggsfieldClient;
import com.expnai.relay.features.promote.higgsfield.HiggsfieldClient.Credentials;
import com.expnai.relay.features.promote.higgsfield.HiggsfieldClient.StatusResult;
import com.expnai.relay.features.promote.higgsfield.HiggsfieldClient.SubmitResult;
import com.expnai.relay.features.promote.higgsfield.RelayHiggsfieldCredentialService;
import com.expnai.relay.features.promote.service.PromoteMediaSelector;
import com.expnai.relay.features.promote.service.PromoteMediaSelector.GroundedMedia;

import lombok.RequiredArgsConstructor;

/**
 * Async Higgsfield render for one grounded promo Short. First video -> GATE; rest -> DONE.
 * Spend is charged only on successful completion (estimate x duration).
 */
@Service
@RequiredArgsConstructor
public class PromoteVideoWorker {

	private static final Logger log = LoggerFactory.getLogger(PromoteVideoWorker.class);
	private static final Duration GENERATION_TIMEOUT = Duration.ofMinutes(12);

	private final RelayProductRepository productRepository;
	private final RelayPromoAssetRepository promoAssetRepository;
	private final RelayThreadMessageRepository threadMessageRepository;
	private final RelayHiggsfieldCredentialService credentialService;
	private final HiggsfieldClient higgsfieldClient;
	private final PromoteMediaSelector mediaSelector;
	private final ProductSseHub productSseHub;
	private final TransactionTemplate transactionTemplate;

	@Async("relayIngestionTaskExecutor")
	public void generateAsync(Long productId, Long userId, Long assetId, boolean firstVideoGate) {
		AuditUserContext.setCurrentUserId(userId);
		RelayTrace.step("promote-video start product={} asset={}", productId, assetId);
		try {
			Credentials credentials = credentialService.requireCredentials(userId);
			PromptContext ctx = loadPromptContext(productId, assetId);
			if (ctx == null) {
				return;
			}

			SubmitResult submit = higgsfieldClient.submitGroundedVideo(
					credentials,
					ctx.prompt(),
					HiggsfieldClient.DEFAULT_DURATION_SECONDS,
					ctx.media().coverPublicUrl(),
					ctx.media().pagePublicUrls());

			transactionTemplate.executeWithoutResult(status -> promoAssetRepository.findById(assetId).ifPresent(asset -> {
				asset.setProviderRequestId(submit.requestId());
				asset.setProviderStatus("queued");
				asset.setSourceMediaJson(ctx.media().sourceMediaJson());
				asset.setErrorMessage(null);
				promoAssetRepository.save(asset);
			}));

			StatusResult done = higgsfieldClient.waitForCompletion(
					credentials,
					submit.statusUrl(),
					GENERATION_TIMEOUT,
					providerStatus -> updateProviderStatusQuietly(assetId, providerStatus));

			if (!HiggsfieldClient.isPlayableHttpsUrl(done.videoUrl())) {
				throw new BusinessRuleException("Higgsfield completed without returning a playable HTTPS video URL.");
			}
			completeSuccess(productId, assetId, done.videoUrl(), ctx.media().summary(), firstVideoGate);
			RelayTrace.step("promote-video done product={} asset={}", productId, assetId);
		}
		catch (Exception ex) {
			log.error("Promote video failed product={} asset={}: {}", productId, assetId, ex.getMessage(), ex);
			String msg = ex.getMessage() != null && !ex.getMessage().isBlank()
					? ex.getMessage()
					: "Could not generate the promo video. Try again.";
			failAsset(productId, assetId, inferFailureStatus(msg), msg);
		}
		finally {
			AuditUserContext.clear();
		}
	}

	private PromptContext loadPromptContext(Long productId, Long assetId) {
		return transactionTemplate.execute(status -> {
			RelayProduct product = productRepository.findById(productId).orElse(null);
			RelayPromoAsset asset = promoAssetRepository.findById(assetId).orElse(null);
			if (product == null || asset == null || asset.getStatus() != RelayPromoAssetStatus.RUNNING) {
				return null;
			}
			GroundedMedia media = mediaSelector.selectForProduct(productId);
			String clipTitle = asset.getTitle() != null ? asset.getTitle().trim() : "Product flip-through";
			String prompt = PromoteMediaSelector.buildGroundedPrompt(media, clipTitle);
			return new PromptContext(prompt, media);
		});
	}

	private void updateProviderStatusQuietly(Long assetId, String providerStatus) {
		try {
			transactionTemplate.executeWithoutResult(status -> promoAssetRepository.findById(assetId).ifPresent(asset -> {
				asset.setProviderStatus(providerStatus);
				promoAssetRepository.save(asset);
			}));
		}
		catch (RuntimeException ex) {
			log.debug("Could not persist provider status {} for asset {}", providerStatus, assetId);
		}
	}

	private void completeSuccess(
			Long productId,
			Long assetId,
			String videoUrl,
			String groundingSummary,
			boolean firstVideoGate) {
		transactionTemplate.executeWithoutResult(status -> {
			RelayPromoAsset asset = promoAssetRepository.findById(assetId).orElse(null);
			RelayProduct product = productRepository.findById(productId).orElse(null);
			if (asset == null || product == null) {
				return;
			}
			asset.setUrl(videoUrl.trim());
			asset.setProviderStatus("completed");
			asset.setErrorMessage(null);
			asset.setStatus(firstVideoGate ? RelayPromoAssetStatus.GATE : RelayPromoAssetStatus.DONE);
			if (asset.getDuration() == null || asset.getDuration().isBlank()) {
				asset.setDuration(formatDuration(HiggsfieldClient.DEFAULT_DURATION_SECONDS));
			}
			promoAssetRepository.save(asset);

			BigDecimal charge = HiggsfieldClient.USD_PER_SECOND_480P
					.multiply(BigDecimal.valueOf(HiggsfieldClient.DEFAULT_DURATION_SECONDS))
					.setScale(2, RoundingMode.HALF_UP);
			BigDecimal current = product.getSpend() != null ? product.getSpend() : BigDecimal.ZERO;
			product.setSpend(current.add(charge).setScale(6, RoundingMode.HALF_UP));
			productRepository.save(product);

			String note = firstVideoGate
					? "First promo Short is ready for approval (grounded in " + groundingSummary + ")."
					: "Promo Short ready: " + (asset.getTitle() != null ? asset.getTitle() : "video");
			saveThread(product, note);
		});
		productSseHub.publish(productId, "promote", java.util.Map.of(
				"assetId", String.valueOf(assetId),
				"status", firstVideoGate ? "gate" : "done"), false);
	}

	private void failAsset(Long productId, Long assetId, String providerStatus, String message) {
		transactionTemplate.executeWithoutResult(status -> {
			promoAssetRepository.findById(assetId).ifPresent(asset -> {
				asset.setProviderStatus(providerStatus);
				asset.setErrorMessage(truncate(message, 500));
				asset.setUrl(null);
				asset.delete();
				promoAssetRepository.save(asset);
			});
			productRepository.findById(productId).ifPresent(product -> saveThread(product, message));
		});
		productSseHub.publish(productId, "promote", java.util.Map.of(
				"assetId", String.valueOf(assetId),
				"status", "failed",
				"message", message), false);
	}

	private static String inferFailureStatus(String message) {
		String lower = message == null ? "" : message.toLowerCase(Locale.ROOT);
		if (lower.contains("nsfw") || lower.contains("content safety")) {
			return "nsfw";
		}
		if (lower.contains("canceled") || lower.contains("cancelled")) {
			return "canceled";
		}
		if (lower.contains("timed out") || lower.contains("timeout")) {
			return "timeout";
		}
		return "failed";
	}

	private void saveThread(RelayProduct product, String text) {
		RelayThreadMessage msg = new RelayThreadMessage();
		msg.setProduct(product);
		msg.setWho(RelayThreadWho.RELAY);
		msg.setText(text);
		threadMessageRepository.save(msg);
	}

	private static String formatDuration(int seconds) {
		int m = seconds / 60;
		int s = seconds % 60;
		return String.format(Locale.ROOT, "%d:%02d", m, s);
	}

	private static String truncate(String value, int max) {
		if (value == null) {
			return "";
		}
		return value.length() <= max ? value : value.substring(0, max) + "…";
	}

	private record PromptContext(String prompt, GroundedMedia media) {
	}

	/** Kick several remaining videos after gate approve. */
	@Async("relayIngestionTaskExecutor")
	public void generateRemainingAsync(Long productId, Long userId, List<Long> assetIds) {
		if (assetIds == null) {
			return;
		}
		for (Long assetId : assetIds) {
			generateAsync(productId, userId, assetId, false);
		}
	}
}
