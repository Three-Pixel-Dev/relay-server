package com.expnai.relay.features.promote.render;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Feature-flag and operational configuration for Promote video render engines
 * (Higgsfield vs Cinematic Remotion pilot/full rollout + ElevenLabs TTS).
 */
@Component
public class PromoteRenderProperties {

	public enum EngineMode {
		HIGGSFIELD,
		CINEMATIC_PILOT,
		CINEMATIC;

		public static EngineMode parse(String raw) {
			if (raw == null || raw.isBlank()) {
				return HIGGSFIELD;
			}
			String normalized = raw.trim().toLowerCase(Locale.ROOT).replace('-', '_');
			return switch (normalized) {
				case "cinematic_pilot", "pilot" -> CINEMATIC_PILOT;
				case "cinematic", "remotion" -> CINEMATIC;
				default -> HIGGSFIELD;
			};
		}
	}

	@Value("${relay.promote.render-engine:higgsfield}")
	private String renderEngine = "higgsfield";

	@Value("${relay.promote.cinematic.fallback-to-higgsfield:false}")
	private boolean fallbackToHiggsfield = false;

	@Value("${relay.promote.cinematic.worker-url:}")
	private String cinematicWorkerUrl = "";

	@Value("${relay.promote.cinematic.worker-secret:}")
	private String cinematicWorkerSecret = "";

	@Value("${relay.promote.cinematic.timeout-seconds:180}")
	private int cinematicTimeoutSeconds = 180;

	@Value("${relay.promote.cinematic.max-attempts:2}")
	private int cinematicMaxAttempts = 2;

	@Value("${relay.promote.cinematic.stock-broll-urls:}")
	private String stockBrollUrls = "";

	@Value("${relay.promote.elevenlabs.base-url:https://api.elevenlabs.io/v1}")
	private String elevenLabsBaseUrl = "https://api.elevenlabs.io/v1";

	@Value("${relay.promote.elevenlabs.voice-id:EXAVITQu4vr4xnSDxMaL}")
	private String elevenLabsVoiceId = "EXAVITQu4vr4xnSDxMaL";

	@Value("${relay.promote.elevenlabs.model-id:eleven_multilingual_v2}")
	private String elevenLabsModelId = "eleven_multilingual_v2";

	@Value("${relay.promote.elevenlabs.timeout-seconds:30}")
	private int elevenLabsTimeoutSeconds = 30;

	public EngineMode mode() {
		return EngineMode.parse(renderEngine);
	}

	public void setRenderEngine(String renderEngine) {
		this.renderEngine = renderEngine;
	}

	public boolean isFallbackToHiggsfield() {
		return fallbackToHiggsfield;
	}

	public void setFallbackToHiggsfield(boolean fallbackToHiggsfield) {
		this.fallbackToHiggsfield = fallbackToHiggsfield;
	}

	public String getCinematicWorkerUrl() {
		return cinematicWorkerUrl == null ? "" : cinematicWorkerUrl.trim();
	}

	public void setCinematicWorkerUrl(String cinematicWorkerUrl) {
		this.cinematicWorkerUrl = cinematicWorkerUrl;
	}

	public String getCinematicWorkerSecret() {
		return cinematicWorkerSecret == null ? "" : cinematicWorkerSecret.trim();
	}

	public void setCinematicWorkerSecret(String cinematicWorkerSecret) {
		this.cinematicWorkerSecret = cinematicWorkerSecret;
	}

	public int getCinematicTimeoutSeconds() {
		return Math.max(15, cinematicTimeoutSeconds);
	}

	public int getCinematicMaxAttempts() {
		return Math.max(1, Math.min(3, cinematicMaxAttempts));
	}

	public List<String> getStockBrollUrlList() {
		if (stockBrollUrls == null || stockBrollUrls.isBlank()) {
			return List.of();
		}
		return Arrays.stream(stockBrollUrls.split(","))
				.map(String::trim)
				.filter(u -> u.startsWith("https://"))
				.toList();
	}

	public void setStockBrollUrls(String stockBrollUrls) {
		this.stockBrollUrls = stockBrollUrls;
	}

	public String getElevenLabsBaseUrl() {
		return elevenLabsBaseUrl == null || elevenLabsBaseUrl.isBlank()
				? "https://api.elevenlabs.io/v1"
				: elevenLabsBaseUrl.trim();
	}

	public String getElevenLabsVoiceId() {
		return elevenLabsVoiceId == null || elevenLabsVoiceId.isBlank()
				? "EXAVITQu4vr4xnSDxMaL"
				: elevenLabsVoiceId.trim();
	}

	public String getElevenLabsModelId() {
		return elevenLabsModelId == null || elevenLabsModelId.isBlank()
				? "eleven_multilingual_v2"
				: elevenLabsModelId.trim();
	}

	public int getElevenLabsTimeoutSeconds() {
		return Math.max(5, elevenLabsTimeoutSeconds);
	}

	public boolean isCinematicWorkerConfigured() {
		String url = getCinematicWorkerUrl();
		return url.startsWith("http://") || url.startsWith("https://");
	}
}
