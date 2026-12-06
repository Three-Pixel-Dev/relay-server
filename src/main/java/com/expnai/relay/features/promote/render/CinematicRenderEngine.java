package com.expnai.relay.features.promote.render;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import com.expnai.relay.features.promote.render.CinematicRenderClient.WorkerRenderResponse;
import com.expnai.relay.features.promote.render.CinematicScenePlanner.PromoScene;
import com.expnai.relay.features.promote.render.CinematicScenePlanner.StoryboardPlan;
import com.expnai.relay.features.promote.render.ElevenLabsTtsClient.SynthesizedVoice;

import lombok.RequiredArgsConstructor;

/**
 * Cinematic promo render engine: builds a 5-beat story arc (hook -> pain -> proof -> payoff -> CTA)
 * from grounded product media + optional licensed B-roll, synthesizes optional per-user ElevenLabs
 * voice-over (continuing without voice-over if ElevenLabs is unconfigured or fails), and renders
 * via the Remotion sidecar worker.
 */
@Component
@RequiredArgsConstructor
public class CinematicRenderEngine implements PromoteRenderEngine {

	public static final String ENGINE_ID = "cinematic";
	private static final Logger log = LoggerFactory.getLogger(CinematicRenderEngine.class);

	private final PromoteRenderProperties properties;
	private final RelayElevenLabsCredentialService elevenLabsCredentialService;
	private final ElevenLabsTtsClient elevenLabsTtsClient;
	private final CinematicRenderClient cinematicRenderClient;

	@Override
	public String engineId() {
		return ENGINE_ID;
	}

	@Override
	public RenderResult render(RenderRequest request, Consumer<RenderProgress> onProgress) {
		if (onProgress != null) {
			onProgress.accept(new RenderProgress(null, "planning"));
		}
		StoryboardPlan initial = CinematicScenePlanner.buildInitialPlan(
				request.media(), request.clipTitle(), properties.getStockBrollUrlList());

		VoiceOverlayResult voiced = attachOptionalVoiceOver(request, initial, onProgress);

		if (onProgress != null) {
			onProgress.accept(new RenderProgress(null, "rendering"));
		}
		WorkerRenderResponse rendered = cinematicRenderClient.renderComposition(
				request.productId(),
				request.assetId(),
				request.media().productTitle(),
				request.clipTitle(),
				voiced.storyboard(),
				voiced.voiceStatus());

		if (onProgress != null) {
			onProgress.accept(new RenderProgress(rendered.jobId(), "completed"));
		}

		String voiceNote = switch (voiced.voiceStatus()) {
			case "attached" -> " with ElevenLabs voice-over";
			case "fallback_no_voice" -> " (rendered without voice-over: " + voiced.voiceWarning() + ")";
			default -> " (no ElevenLabs key connected; rendered with captions only)";
		};
		String note = request.firstVideoGate()
				? "First cinematic promo Short is ready for approval (grounded in " + request.media().summary() + ")" + voiceNote + "."
				: "Cinematic promo Short ready: " + (request.clipTitle() != null ? request.clipTitle() : "video") + voiceNote + ".";

		// Self-hosted Remotion render has zero Higgsfield spend; ElevenLabs bills directly on the user's own account.
		return new RenderResult(ENGINE_ID, rendered.jobId(), rendered.videoUrl(), BigDecimal.ZERO, note);
	}

	private VoiceOverlayResult attachOptionalVoiceOver(
			RenderRequest request,
			StoryboardPlan initial,
			Consumer<RenderProgress> onProgress) {
		Optional<String> apiKeyOpt = elevenLabsCredentialService.findApiKey(request.userId());
		if (apiKeyOpt.isEmpty()) {
			return new VoiceOverlayResult(initial, "skipped_missing_key", null);
		}
		if (onProgress != null) {
			onProgress.accept(new RenderProgress(null, "synthesizing_voice"));
		}

		String apiKey = apiKeyOpt.get();
		List<PromoScene> voicedScenes = new ArrayList<>(initial.scenes().size());
		for (PromoScene scene : initial.scenes()) {
			try {
				SynthesizedVoice voice = elevenLabsTtsClient.synthesize(apiKey, scene.narration());
				String b64 = Base64.getEncoder().encodeToString(voice.mp3Bytes());
				voicedScenes.add(scene.withTimingAndAudio(scene.startSec(), voice.durationSeconds(), b64));
			}
			catch (RuntimeException ex) {
				// Per confirmed decision: continue rendering without voice-over if ElevenLabs fails,
				// surfacing a clear warning rather than failing silently.
				log.warn("ElevenLabs TTS failed for product={} asset={} beat={}: {} — continuing without voice-over",
						request.productId(), request.assetId(), scene.beat(), ex.getMessage());
				return new VoiceOverlayResult(initial, "fallback_no_voice", ex.getMessage());
			}
		}
		StoryboardPlan reflowed = CinematicScenePlanner.reflowTimingsAndCaptions(voicedScenes);
		return new VoiceOverlayResult(reflowed, "attached", null);
	}

	private record VoiceOverlayResult(StoryboardPlan storyboard, String voiceStatus, String voiceWarning) {
	}
}
