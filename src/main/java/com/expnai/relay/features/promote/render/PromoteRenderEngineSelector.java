package com.expnai.relay.features.promote.render;

import java.util.function.Consumer;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import com.expnai.relay.features.promote.render.PromoteRenderEngine.RenderProgress;
import com.expnai.relay.features.promote.render.PromoteRenderEngine.RenderRequest;
import com.expnai.relay.features.promote.render.PromoteRenderEngine.RenderResult;
import com.expnai.relay.features.promote.render.PromoteRenderProperties.EngineMode;

import lombok.RequiredArgsConstructor;

/**
 * Selects between Higgsfield, Cinematic (Remotion + ElevenLabs), Gemini, and FlipThrough (free local FFmpeg)
 * render engines according to the configured rollout mode ({@code higgsfield}, {@code cinematic_pilot},
 * {@code cinematic}, {@code gemini_video}, {@code flipthrough}) and optional explicit fallback setting.
 */
@Component
@RequiredArgsConstructor
public class PromoteRenderEngineSelector {

	private static final Logger log = LoggerFactory.getLogger(PromoteRenderEngineSelector.class);

	private final PromoteRenderProperties properties;
	private final HiggsfieldRenderEngine higgsfieldRenderEngine;
	private final CinematicRenderEngine cinematicRenderEngine;
	private final GeminiVideoRenderEngine geminiVideoRenderEngine;
	private final FlipThroughRenderEngine flipThroughRenderEngine;

	public PromoteRenderEngine selectFor(boolean firstVideoGate) {
		EngineMode mode = properties.mode();
		if (mode == EngineMode.FLIPTHROUGH) {
			return flipThroughRenderEngine;
		}
		if (mode == EngineMode.GEMINI_VIDEO) {
			return geminiVideoRenderEngine;
		}
		if (mode == EngineMode.CINEMATIC) {
			return cinematicRenderEngine;
		}
		if (mode == EngineMode.CINEMATIC_PILOT && firstVideoGate) {
			return cinematicRenderEngine;
		}
		return higgsfieldRenderEngine;
	}

	public boolean usesCinematicFor(boolean firstVideoGate) {
		return selectFor(firstVideoGate) == cinematicRenderEngine;
	}

	/**
	 * Returns true if the currently selected engine requires Higgsfield credentials.
	 * FlipThrough, Cinematic, and Gemini engines do not require Higgsfield.
	 */
	public boolean requiresHiggsfieldFor(boolean firstVideoGate) {
		PromoteRenderEngine engine = selectFor(firstVideoGate);
		return engine == higgsfieldRenderEngine;
	}

	/**
	 * Returns the engine ID string for the currently selected engine.
	 */
	public String engineIdFor(boolean firstVideoGate) {
		return selectFor(firstVideoGate).engineId();
	}

	/**
	 * Executes the selected engine. If cinematic fails and {@code fallbackToHiggsfield=true},
	 * explicitly falls back to Higgsfield and notes the fallback in the thread message.
	 */
	public RenderResult execute(RenderRequest request, Consumer<RenderProgress> onProgress) {
		PromoteRenderEngine primary = selectFor(request.firstVideoGate());
		try {
			return primary.render(request, onProgress);
		}
		catch (RuntimeException ex) {
			if (primary == cinematicRenderEngine && properties.isFallbackToHiggsfield()) {
				log.warn("Cinematic render failed for product={} asset={} ({}); falling back to Higgsfield",
						request.productId(), request.assetId(), ex.getMessage());
				RenderResult fallback = higgsfieldRenderEngine.render(request, onProgress);
				String note = fallback.threadNote() + " (Cinematic render unavailable; generated via Higgsfield fallback.)";
				return new RenderResult(
						fallback.engineId(),
						fallback.providerRequestId(),
						fallback.videoUrl(),
						fallback.spendUsd(),
						note);
			}
			throw ex;
		}
	}
}
