package com.expnai.relay.features.promote.render;

import java.math.BigDecimal;
import java.util.function.Consumer;

import org.springframework.stereotype.Component;

import com.expnai.relay.features.promote.render.PromoteRenderEngine.RenderProgress;
import com.expnai.relay.features.promote.render.PromoteRenderEngine.RenderRequest;
import com.expnai.relay.features.promote.render.PromoteRenderEngine.RenderResult;
import com.expnai.relay.features.promote.render.runtime.LocalFlipThroughRenderer;
import com.expnai.relay.features.promote.render.runtime.LocalFlipThroughRenderer.FlipRenderOutput;

import lombok.RequiredArgsConstructor;

/**
 * Free local flip-through render engine using FFmpeg.
 * Renders cover + page images into a short video without AI or external APIs.
 */
@Component
@RequiredArgsConstructor
public class FlipThroughRenderEngine implements PromoteRenderEngine {

	public static final String ENGINE_ID = "flipthrough";

	private final LocalFlipThroughRenderer renderer;

	@Override
	public String engineId() {
		return ENGINE_ID;
	}

	@Override
	public RenderResult render(RenderRequest request, Consumer<RenderProgress> onProgress) {
		if (onProgress != null) {
			onProgress.accept(new RenderProgress(null, "rendering"));
		}
		LocalFlipThroughRenderer.RenderOptions options = new LocalFlipThroughRenderer.RenderOptions(
				request.brandPalette(),
				request.pdfStorageKey(),
				request.sectionTitles(),
				request.priceDisplay(),
				request.promise());
		FlipRenderOutput output = renderer.render(
				request.productId(), request.assetId(), request.media(), request.clipTitle(), request.variantIndex(),
				options);
		String summary = request.media() != null && request.media().summary() != null
				? request.media().summary()
				: "product pages";
		String note = request.firstVideoGate()
				? "First promo Short is ready for approval (free flip-through of " + summary + ")."
				: "Promo Short ready (free flip-through).";
		return new RenderResult(
				ENGINE_ID, output.jobId(), output.videoUrl(), BigDecimal.ZERO, note,
				output.durationSeconds(), output.coverVariant());
	}
}
