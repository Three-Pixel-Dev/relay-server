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

import com.expnai.relay.features.promote.render.CinematicRenderer.RenderOutput;
import com.expnai.relay.features.promote.render.CinematicScenePlanner.PromoScene;
import com.expnai.relay.features.promote.render.CinematicScenePlanner.StoryboardPlan;
import com.expnai.relay.features.promote.render.ElevenLabsTtsClient.SynthesizedVoice;
import com.expnai.relay.features.promote.render.GeminiVideoPlanner.GeminiScenePlan;

import lombok.RequiredArgsConstructor;

/**
 * Gemini-powered promo render engine: uses Gemini to plan scene recipes, copy, and AI-generated
 * visual prompts (replacing stock footage), synthesizes ElevenLabs voice-over with AI-selected
 * voice, and renders via the existing Remotion sidecar (CinematicRenderer).
 */
@Component
@RequiredArgsConstructor
public class GeminiVideoRenderEngine implements PromoteRenderEngine {

	public static final String ENGINE_ID = "gemini_video";
	private static final Logger log = LoggerFactory.getLogger(GeminiVideoRenderEngine.class);

	private final PromoteRenderProperties properties;
	private final RelayElevenLabsCredentialService elevenLabsCredentialService;
	private final ElevenLabsTtsClient elevenLabsTtsClient;
	private final ElevenLabsVoiceSelector voiceSelector;
	private final GeminiVideoPlanner geminiVideoPlanner;
	private final CinematicRenderer cinematicRenderer;

	@Override
	public String engineId() {
		return ENGINE_ID;
	}

	@Override
	public RenderResult render(RenderRequest request, Consumer<RenderProgress> onProgress) {
		if (onProgress != null) {
			onProgress.accept(new RenderProgress(null, "gemini_planning"));
		}
		GeminiScenePlan geminiPlan = geminiVideoPlanner.plan(
				request.media(), request.clipTitle(), properties.getGeminiVideoModel());

		if (onProgress != null) {
			onProgress.accept(new RenderProgress(null, "voice_selection"));
		}
		Optional<String> apiKeyOpt = elevenLabsCredentialService.findApiKey(request.userId());
		String selectedVoiceId = apiKeyOpt.isPresent()
				? voiceSelector.selectVoice(apiKeyOpt.get(), geminiPlan, properties)
				: properties.getElevenLabsVoiceId();

		if (onProgress != null) {
			onProgress.accept(new RenderProgress(null, "synthesizing_voice"));
		}
		List<PromoScene> voicedScenes = synthesizeVoiceOver(request, geminiPlan, apiKeyOpt, selectedVoiceId);
		StoryboardPlan storyboard = CinematicScenePlanner.reflowTimingsAndCaptions(voicedScenes);

		if (onProgress != null) {
			onProgress.accept(new RenderProgress(null, "rendering"));
		}
		RenderOutput rendered = cinematicRenderer.renderComposition(
				request.productId(), request.assetId(), request.media().productTitle(),
				request.clipTitle(), storyboard, apiKeyOpt.isPresent() ? "attached" : "no_key");

		if (onProgress != null) {
			onProgress.accept(new RenderProgress(rendered.jobId(), "completed"));
		}
		String voiceNote = apiKeyOpt.isPresent()
				? " with AI-selected ElevenLabs voice (" + selectedVoiceId.substring(0, Math.min(8, selectedVoiceId.length())) + "…)"
				: " (no ElevenLabs key; captions only)";
		String note = request.firstVideoGate()
				? "First Gemini-planned promo Short ready for approval" + voiceNote + "."
				: "Gemini-planned promo Short ready: " + defaultClipTitle(request.clipTitle()) + voiceNote + ".";
		BigDecimal spendEstimate = geminiPlan.estimatedSpendUsd() != null
				? geminiPlan.estimatedSpendUsd() : BigDecimal.ZERO;
		return new RenderResult(ENGINE_ID, rendered.jobId(), rendered.videoUrl(), spendEstimate, note);
	}

	private List<PromoScene> synthesizeVoiceOver(
			RenderRequest request,
			GeminiScenePlan geminiPlan,
			Optional<String> apiKeyOpt,
			String voiceId) {
		List<PromoScene> scenes = new ArrayList<>(geminiPlan.scenes().size());
		for (int i = 0; i < geminiPlan.scenes().size(); i++) {
			GeminiVideoPlanner.GeminiScene gs = geminiPlan.scenes().get(i);
			String audioBase64 = null;
			double durationSec = gs.durationSec();
			if (apiKeyOpt.isPresent() && gs.narration() != null && !gs.narration().isBlank()) {
				try {
					SynthesizedVoice voice = elevenLabsTtsClient.synthesizeWithVoice(
							apiKeyOpt.get(), gs.narration(), voiceId);
					audioBase64 = Base64.getEncoder().encodeToString(voice.mp3Bytes());
					durationSec = voice.durationSeconds();
				} catch (RuntimeException ex) {
					log.warn("ElevenLabs TTS failed for product={} asset={} scene={}: {} — continuing without voice",
							request.productId(), request.assetId(), i, ex.getMessage());
				}
			}
			scenes.add(new PromoScene(
					gs.beat(), gs.headline(), gs.narration(), gs.visualKind(), gs.visualUrl(),
					gs.motionPreset(), gs.transitionPreset(), 0.0, durationSec, audioBase64));
		}
		return scenes;
	}

	private static String defaultClipTitle(String clipTitle) {
		return clipTitle != null && !clipTitle.isBlank() ? clipTitle : "promo video";
	}
}