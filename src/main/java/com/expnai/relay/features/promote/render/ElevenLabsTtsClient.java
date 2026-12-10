package com.expnai.relay.features.promote.render;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import com.expnai.relay.common.exception.BusinessRuleException;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Thin ElevenLabs TTS REST client for scene voice-over narration.
 * API keys are sent strictly in the {@code xi-api-key} header and never logged.
 */
@Component
public class ElevenLabsTtsClient {

	private static final Logger log = LoggerFactory.getLogger(ElevenLabsTtsClient.class);

	private final ObjectMapper objectMapper;
	private final PromoteRenderProperties properties;
	private final HttpClient http;

	@Autowired
	public ElevenLabsTtsClient(ObjectMapper objectMapper, PromoteRenderProperties properties) {
		this(objectMapper, properties, HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build());
	}

	ElevenLabsTtsClient(ObjectMapper objectMapper, PromoteRenderProperties properties, HttpClient http) {
		this.objectMapper = objectMapper;
		this.properties = properties;
		this.http = http;
	}

	public record SynthesizedVoice(byte[] mp3Bytes, double durationSeconds) {
	}

	/**
	 * Synthesizes speech with a specific voice_id (used by GeminiVideoRenderEngine for AI-selected voices).
	 */
	public SynthesizedVoice synthesizeWithVoice(String apiKey, String text, String voiceId) {
 if (apiKey == null || apiKey.isBlank()) {
 throw new BusinessRuleException("ElevenLabs API key is missing.");
 }
 if (text == null || text.isBlank()) {
 throw new BusinessRuleException("Narration text is empty.");
 }
 try {
 String base = properties.getElevenLabsBaseUrl();
 if (base.endsWith("/")) {
 base = base.substring(0, base.length() - 1);
 }
 String vid = java.net.URLEncoder.encode(voiceId, java.nio.charset.StandardCharsets.UTF_8);
 String url = base + "/text-to-speech/" + vid;

 Map<String, Object> body = new LinkedHashMap<>();
 body.put("text", text.trim());
 body.put("model_id", properties.getElevenLabsModelId());
 body.put("voice_settings", Map.of("stability", 0.45, "similarity_boost", 0.75));

 HttpRequest req = HttpRequest.newBuilder()
 .uri(URI.create(url))
 .timeout(Duration.ofSeconds(properties.getElevenLabsTimeoutSeconds()))
 .header("xi-api-key", apiKey.trim())
 .header("Content-Type", "application/json")
 .header("Accept", "audio/mpeg")
 .POST(HttpRequest.BodyPublishers.ofString(
 objectMapper.writeValueAsString(body), StandardCharsets.UTF_8))
 .build();

 HttpResponse<byte[]> resp = http.send(req, HttpResponse.BodyHandlers.ofByteArray());
 int status = resp.statusCode();
 if (status < 200 || status >= 300) {
 log.warn("ElevenLabs TTS (custom voice) failed with HTTP {}", status);
 throw new BusinessRuleException(mapTtsError(status));
 }
 byte[] audio = resp.body();
 if (audio == null || audio.length == 0) {
 throw new BusinessRuleException("ElevenLabs returned empty audio.");
 }
 double estimatedSeconds = estimateSpeechDurationSeconds(text);
 return new SynthesizedVoice(audio, estimatedSeconds);
 } catch (BusinessRuleException ex) {
 throw ex;
 } catch (InterruptedException ex) {
 Thread.currentThread().interrupt();
 throw new BusinessRuleException("ElevenLabs voice synthesis was interrupted.");
 } catch (Exception ex) {
 log.warn("ElevenLabs TTS (custom voice) request failed: {}", ex.getClass().getSimpleName());
 throw new BusinessRuleException("Could not reach ElevenLabs voice synthesis service.");
 }
	}

	public SynthesizedVoice synthesize(String apiKey, String text) {
		if (apiKey == null || apiKey.isBlank()) {
			throw new BusinessRuleException("ElevenLabs API key is missing.");
		}
		if (text == null || text.isBlank()) {
			throw new BusinessRuleException("Narration text is empty.");
		}
		try {
			String base = properties.getElevenLabsBaseUrl();
			if (base.endsWith("/")) {
				base = base.substring(0, base.length() - 1);
			}
			String voiceId = URLEncoder.encode(properties.getElevenLabsVoiceId(), StandardCharsets.UTF_8);
			String url = base + "/text-to-speech/" + voiceId;

			Map<String, Object> body = new LinkedHashMap<>();
			body.put("text", text.trim());
			body.put("model_id", properties.getElevenLabsModelId());
			body.put("voice_settings", Map.of("stability", 0.45, "similarity_boost", 0.75));

			HttpRequest req = HttpRequest.newBuilder()
					.uri(URI.create(url))
					.timeout(Duration.ofSeconds(properties.getElevenLabsTimeoutSeconds()))
					.header("xi-api-key", apiKey.trim())
					.header("Content-Type", "application/json")
					.header("Accept", "audio/mpeg")
					.POST(HttpRequest.BodyPublishers.ofString(
							objectMapper.writeValueAsString(body), StandardCharsets.UTF_8))
					.build();

			HttpResponse<byte[]> resp = http.send(req, HttpResponse.BodyHandlers.ofByteArray());
			int status = resp.statusCode();
			if (status < 200 || status >= 300) {
				log.warn("ElevenLabs TTS failed with HTTP {}", status);
				throw new BusinessRuleException(mapTtsError(status));
			}
			byte[] audio = resp.body();
			if (audio == null || audio.length == 0) {
				throw new BusinessRuleException("ElevenLabs returned empty audio.");
			}
			// Estimate spoken duration cleanly from word count (~2.5 words/sec) bounded to [2.5, 6.5]s.
			double estimatedSeconds = estimateSpeechDurationSeconds(text);
			return new SynthesizedVoice(audio, estimatedSeconds);
		}
		catch (BusinessRuleException ex) {
			throw ex;
		}
		catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			throw new BusinessRuleException("ElevenLabs voice synthesis was interrupted.");
		}
		catch (Exception ex) {
			log.warn("ElevenLabs TTS request failed: {}", ex.getClass().getSimpleName());
			throw new BusinessRuleException("Could not reach ElevenLabs voice synthesis service.");
		}
	}

	public static double estimateSpeechDurationSeconds(String text) {
		if (text == null || text.isBlank()) {
			return 3.0;
		}
		int words = text.trim().split("\\s+").length;
		double raw = Math.ceil((words / 2.5) * 10.0) / 10.0;
		return Math.max(2.5, Math.min(6.5, raw));
	}

	private static String mapTtsError(int status) {
		if (status == 401 || status == 403) {
			return "ElevenLabs rejected the API key.";
		}
		if (status == 402 || status == 429) {
			return "ElevenLabs quota or rate limit reached.";
		}
		return "ElevenLabs voice synthesis failed (HTTP " + status + ").";
	}
}
