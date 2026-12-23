package com.expnai.relay.features.promote.render;

import java.math.BigDecimal;
import java.util.List;
import java.util.function.Consumer;

import com.expnai.relay.features.ai.BrandingLlmService.BrandPalette;
import com.expnai.relay.features.promote.service.PromoteMediaSelector.GroundedMedia;

/**
 * Abstraction for promo Short video rendering backends (Higgsfield or Cinematic/Remotion).
 */
public interface PromoteRenderEngine {

	String engineId();

	record RenderRequest(
			Long productId,
			Long userId,
			Long assetId,
			String clipTitle,
			GroundedMedia media,
			boolean firstVideoGate,
			int variantIndex,
			BrandPalette brandPalette,
			String pdfStorageKey,
			List<String> sectionTitles,
			String priceDisplay,
			String promise
	) {
		public RenderRequest(
				Long productId,
				Long userId,
				Long assetId,
				String clipTitle,
				GroundedMedia media,
				boolean firstVideoGate) {
			this(productId, userId, assetId, clipTitle, media, firstVideoGate, 0, null, null, null, null, null);
		}

		public RenderRequest(
				Long productId,
				Long userId,
				Long assetId,
				String clipTitle,
				GroundedMedia media,
				boolean firstVideoGate,
				int variantIndex) {
			this(productId, userId, assetId, clipTitle, media, firstVideoGate, variantIndex, null, null, null, null, null);
		}
	}

	record RenderProgress(
			String providerRequestId,
			String providerStatus
	) {
	}

	record RenderResult(
			String engineId,
			String providerRequestId,
			String videoUrl,
			BigDecimal spendUsd,
			String threadNote,
			Integer durationSeconds,
			Integer coverVariant
	) {
		public RenderResult(String engineId, String providerRequestId, String videoUrl, BigDecimal spendUsd, String threadNote) {
			this(engineId, providerRequestId, videoUrl, spendUsd, threadNote, null, null);
		}

		public RenderResult(String engineId, String providerRequestId, String videoUrl, BigDecimal spendUsd, String threadNote, Integer durationSeconds) {
			this(engineId, providerRequestId, videoUrl, spendUsd, threadNote, durationSeconds, null);
		}
	}

	RenderResult render(RenderRequest request, Consumer<RenderProgress> onProgress);
}
