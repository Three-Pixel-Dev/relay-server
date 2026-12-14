package com.expnai.relay.features.promote.worker;

import java.math.BigDecimal;
import java.math.RoundingMode;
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
import com.expnai.relay.features.promote.render.PromoteRenderEngine.RenderProgress;
import com.expnai.relay.features.promote.render.PromoteRenderEngine.RenderRequest;
import com.expnai.relay.features.promote.render.PromoteRenderEngine.RenderResult;
import com.expnai.relay.features.promote.render.FlipThroughRenderEngine;
import com.expnai.relay.features.promote.render.PromoteRenderEngineSelector;
import com.expnai.relay.features.promote.service.PromoteMediaSelector;
import com.expnai.relay.features.promote.service.PromoteMediaSelector.GroundedMedia;

import lombok.RequiredArgsConstructor;

/**
 * Async render worker for one grounded promo Short. First video -> GATE; rest -> DONE.
 * Delegates rendering to {@link PromoteRenderEngineSelector} (Higgsfield or Cinematic/Remotion)
 * while preserving Promote status transitions, spend accounting, thread notes, and SSE updates.
 */
@Service
@RequiredArgsConstructor
public class PromoteVideoWorker {

	private static final Logger log = LoggerFactory.getLogger(PromoteVideoWorker.class);

	private final RelayProductRepository productRepository;
	private final RelayPromoAssetRepository promoAssetRepository;
	private final RelayThreadMessageRepository threadMessageRepository;
	private final PromoteMediaSelector mediaSelector;
	private final PromoteRenderEngineSelector renderEngineSelector;
	private final ProductSseHub productSseHub;
	private final TransactionTemplate transactionTemplate;

	@Async("relayIngestionTaskExecutor")
	public void generateAsync(Long productId, Long userId, Long assetId, boolean firstVideoGate) {
		generateSync(productId, userId, assetId, firstVideoGate);
	}

	/** Synchronous execution path (also used by unit/service tests). */
	public void generateSync(Long productId, Long userId, Long assetId, boolean firstVideoGate) {
		AuditUserContext.setCurrentUserId(userId);
		RelayTrace.step("promote-video start product={} asset={} firstGate={}", productId, assetId, firstVideoGate);
		try {
			RenderContext ctx = loadRenderContext(productId, assetId, firstVideoGate);
			if (ctx == null) {
				return;
			}

			transactionTemplate.executeWithoutResult(status -> promoAssetRepository.findById(assetId).ifPresent(asset -> {
				asset.setSourceMediaJson(ctx.media().sourceMediaJson());
				asset.setErrorMessage(null);
				promoAssetRepository.save(asset);
			}));

			RenderRequest req = new RenderRequest(
					productId, userId, assetId, ctx.clipTitle(), ctx.media(), firstVideoGate);
			RenderResult result = renderEngineSelector.execute(
					req, progress -> updateProviderProgressQuietly(assetId, progress));

			if (!HiggsfieldClient.isPlayableHttpsUrl(result.videoUrl())) {
				throw new BusinessRuleException("Promo render engine completed without a playable HTTPS video URL.");
			}
			completeSuccess(productId, assetId, result, firstVideoGate);
			RelayTrace.step("promote-video done product={} asset={} engine={}", productId, assetId, result.engineId());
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

	private static final int FLIP_MAX_INTERIOR_PAGES = 8;

	private RenderContext loadRenderContext(Long productId, Long assetId, boolean firstVideoGate) {
		return transactionTemplate.execute(status -> {
			RelayProduct product = productRepository.findById(productId).orElse(null);
			RelayPromoAsset asset = promoAssetRepository.findById(assetId).orElse(null);
			if (product == null || asset == null || asset.getStatus() != RelayPromoAssetStatus.RUNNING) {
				return null;
			}
			boolean isFlipThrough = FlipThroughRenderEngine.ENGINE_ID.equals(
					renderEngineSelector.engineIdFor(firstVideoGate));
			GroundedMedia media = isFlipThrough
					? mediaSelector.selectForProduct(productId, FLIP_MAX_INTERIOR_PAGES)
					: mediaSelector.selectForProduct(productId);
			String clipTitle = asset.getTitle() != null && !asset.getTitle().isBlank()
					? asset.getTitle().trim()
					: "Product flip-through";
			return new RenderContext(clipTitle, media);
		});
	}

	private void updateProviderProgressQuietly(Long assetId, RenderProgress progress) {
		if (progress == null) {
			return;
		}
		try {
			transactionTemplate.executeWithoutResult(status -> promoAssetRepository.findById(assetId).ifPresent(asset -> {
				if (progress.providerRequestId() != null && !progress.providerRequestId().isBlank()) {
					asset.setProviderRequestId(progress.providerRequestId());
				}
				if (progress.providerStatus() != null && !progress.providerStatus().isBlank()) {
					asset.setProviderStatus(progress.providerStatus());
				}
				promoAssetRepository.save(asset);
			}));
		}
		catch (RuntimeException ex) {
			log.debug("Could not persist provider progress {} for asset {}", progress.providerStatus(), assetId);
		}
	}

	private void completeSuccess(
			Long productId,
			Long assetId,
			RenderResult result,
			boolean firstVideoGate) {
		transactionTemplate.executeWithoutResult(status -> {
			RelayPromoAsset asset = promoAssetRepository.findById(assetId).orElse(null);
			RelayProduct product = productRepository.findById(productId).orElse(null);
			if (asset == null || product == null) {
				return;
			}
			asset.setUrl(result.videoUrl().trim());
			if (result.providerRequestId() != null && !result.providerRequestId().isBlank()) {
				asset.setProviderRequestId(result.providerRequestId());
			}
			asset.setProviderStatus("completed");
			asset.setErrorMessage(null);
			asset.setStatus(firstVideoGate ? RelayPromoAssetStatus.GATE : RelayPromoAssetStatus.DONE);
			if (asset.getDuration() == null || asset.getDuration().isBlank()) {
				int durSeconds = result.durationSeconds() != null
						? result.durationSeconds()
						: HiggsfieldClient.DEFAULT_DURATION_SECONDS;
				asset.setDuration(formatDuration(durSeconds));
			}
			promoAssetRepository.save(asset);

			BigDecimal charge = result.spendUsd() != null ? result.spendUsd() : BigDecimal.ZERO;
			if (charge.signum() > 0) {
				BigDecimal current = product.getSpend() != null ? product.getSpend() : BigDecimal.ZERO;
				product.setSpend(current.add(charge).setScale(6, RoundingMode.HALF_UP));
				productRepository.save(product);
			}

			String note = result.threadNote() != null && !result.threadNote().isBlank()
					? result.threadNote()
					: (firstVideoGate ? "First promo Short is ready for approval." : "Promo Short ready.");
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

	private record RenderContext(String clipTitle, GroundedMedia media) {
	}

	/** Kick several remaining videos after gate approve. */
	@Async("relayIngestionTaskExecutor")
	public void generateRemainingAsync(Long productId, Long userId, List<Long> assetIds) {
		if (assetIds == null) {
			return;
		}
		for (Long assetId : assetIds) {
			generateSync(productId, userId, assetId, false);
		}
	}
}
