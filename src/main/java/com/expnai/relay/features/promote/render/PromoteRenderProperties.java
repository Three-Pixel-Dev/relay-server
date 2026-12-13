package com.expnai.relay.features.promote.render;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Feature-flag and local runtime configuration for Promote video render engines
 * (Higgsfield vs in-process Cinematic renderer + per-user ElevenLabs TTS).
 */
@Component
public class PromoteRenderProperties {

	public enum EngineMode {
		HIGGSFIELD,
		CINEMATIC_PILOT,
		CINEMATIC,
		GEMINI_VIDEO,
		FLIPTHROUGH;

		public static EngineMode parse(String raw) {
			if (raw == null || raw.isBlank()) {
				return FLIPTHROUGH;
			}
			String normalized = raw.trim().toLowerCase(Locale.ROOT).replace('-', '_');
			return switch (normalized) {
				case "cinematic_pilot", "pilot" -> CINEMATIC_PILOT;
				case "cinematic", "remotion", "local" -> CINEMATIC;
				case "gemini_video", "gemini", "ai_video" -> GEMINI_VIDEO;
				case "flipthrough", "flip_through", "ffmpeg", "free" -> FLIPTHROUGH;
				case "higgsfield" -> HIGGSFIELD;
				default -> FLIPTHROUGH;
			};
		}
	}

	@Value("${relay.promote.render-engine:higgsfield}")
	private String renderEngine = "higgsfield";

	@Value("${relay.promote.cinematic.fallback-to-higgsfield:false}")
	private boolean fallbackToHiggsfield = false;

	@Value("${relay.promote.cinematic.work-dir:${java.io.tmpdir}/relay-promo-render}")
	private String cinematicWorkDir = System.getProperty("java.io.tmpdir") + "/relay-promo-render";

	@Value("${relay.promote.cinematic.ffmpeg-bin:ffmpeg}")
	private String ffmpegBin = "ffmpeg";

	@Value("${relay.promote.cinematic.timeout-seconds:180}")
	private int cinematicTimeoutSeconds = 180;

	@Value("${relay.promote.cinematic.max-attempts:2}")
	private int cinematicMaxAttempts = 2;

	@Value("${relay.promote.cinematic.max-concurrency:1}")
	private int cinematicMaxConcurrency = 1;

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

	@Value("${relay.promote.gemini.api-key:}")
	private String geminiApiKey = "";

	@Value("${relay.promote.gemini.video-model:gemini-2.0-flash}")
	private String geminiVideoModel = "gemini-2.0-flash";

	@Value("${relay.promote.gemini.image-model:imagen-3.0-generate-002}")
	private String geminiImageModel = "imagen-3.0-generate-002";

	@Value("${relay.promote.gemini.timeout-seconds:60}")
	private int geminiTimeoutSeconds = 60;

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

	public String getCinematicWorkDir() {
		return cinematicWorkDir == null || cinematicWorkDir.isBlank()
				? System.getProperty("java.io.tmpdir") + "/relay-promo-render"
				: cinematicWorkDir.trim();
	}

	public void setCinematicWorkDir(String cinematicWorkDir) {
		this.cinematicWorkDir = cinematicWorkDir;
	}

	public String getFfmpegBin() {
		return ffmpegBin == null || ffmpegBin.isBlank() ? "ffmpeg" : ffmpegBin.trim();
	}

	public void setFfmpegBin(String ffmpegBin) {
		this.ffmpegBin = ffmpegBin;
	}

	public int getCinematicTimeoutSeconds() {
		return Math.max(15, cinematicTimeoutSeconds);
	}

	public void setCinematicTimeoutSeconds(int cinematicTimeoutSeconds) {
		this.cinematicTimeoutSeconds = cinematicTimeoutSeconds;
	}

	public int getCinematicMaxAttempts() {
		return Math.max(1, Math.min(3, cinematicMaxAttempts));
	}

	public void setCinematicMaxAttempts(int cinematicMaxAttempts) {
		this.cinematicMaxAttempts = cinematicMaxAttempts;
	}

	public int getCinematicMaxConcurrency() {
		return Math.max(1, Math.min(4, cinematicMaxConcurrency));
	}

	public void setCinematicMaxConcurrency(int cinematicMaxConcurrency) {
		this.cinematicMaxConcurrency = cinematicMaxConcurrency;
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

	public String getGeminiApiKey() {
		return geminiApiKey == null ? "" : geminiApiKey.trim();
	}

	public void setGeminiApiKey(String geminiApiKey) {
		this.geminiApiKey = geminiApiKey;
	}

	public String getGeminiVideoModel() {
		return geminiVideoModel == null || geminiVideoModel.isBlank() ? "gemini-2.0-flash" : geminiVideoModel.trim();
	}

	public void setGeminiVideoModel(String geminiVideoModel) {
		this.geminiVideoModel = geminiVideoModel;
	}

	public int getGeminiTimeoutSeconds() {
		return Math.max(15, geminiTimeoutSeconds);
	}

	public void setGeminiTimeoutSeconds(int geminiTimeoutSeconds) {
		this.geminiTimeoutSeconds = geminiTimeoutSeconds;
	}

	public String getGeminiImageModel() {
		return geminiImageModel == null || geminiImageModel.isBlank() ? "imagen-3.0-generate-002" : geminiImageModel.trim();
	}

	public void setGeminiImageModel(String geminiImageModel) {
		this.geminiImageModel = geminiImageModel;
	}
}
