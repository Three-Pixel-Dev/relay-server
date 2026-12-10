package com.expnai.relay.features.promote.render;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * AI-powered ElevenLabs voice selector: analyzes script tone/language/audience via Gemini
 * and picks the best matching voice from the user's available ElevenLabs voices.
 * Falls back to the configured default voice if selection fails or no key is present.
 */
@Component
public class ElevenLabsVoiceSelector {

	private static final Logger log = LoggerFactory.getLogger(ElevenLabsVoiceSelector.class);

	private final ObjectMapper objectMapper;
	private final PromoteRenderProperties properties;
	private final HttpClient http;

	@Autowired
	public ElevenLabsVoiceSelector(ObjectMapper objectMapper, PromoteRenderProperties properties) {
 this(objectMapper, properties, HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build());
	}

	ElevenLabsVoiceSelector(ObjectMapper objectMapper, PromoteRenderProperties properties, HttpClient http) {
 this.objectMapper = objectMapper;
 this.properties = properties;
 this.http = http;
	}

	/**
	 * Selects the best ElevenLabs voice for the given Gemini scene plan.
	 * Returns the voice_id string. Falls back to configured default on any failure.
	 */
	public String selectVoice(String apiKey, GeminiVideoPlanner.GeminiScenePlan plan, PromoteRenderProperties props) {
 String defaultVoice = props.getElevenLabsVoiceId();
 if (apiKey == null || apiKey.isBlank()) {
 return defaultVoice;
 }
 try {
 List<VoiceOption> voices = fetchAvailableVoices(apiKey);
 if (voices.isEmpty()) {
 log.info("No ElevenLabs voices available; using default {}", defaultVoice);
 return defaultVoice;
 }
 // Match by mood/style from Gemini plan
 String mood = plan.mood() != null ? plan.mood().toLowerCase(Locale.ROOT) : "";
 String style = plan.styleKey() != null ? plan.styleKey().toLowerCase(Locale.ROOT) : "";
 VoiceOption best = scoreAndPick(voices, mood, style);
 if (best != null) {
 log.info("AI selected ElevenLabs voice '{}' ({}) for mood={} style={}",
 best.name(), best.voiceId(), mood, style);
 return best.voiceId();
 }
 return defaultVoice;
 } catch (Exception ex) {
 log.warn("Voice selection failed: {} — using default {}", ex.getMessage(), defaultVoice);
 return defaultVoice;
 }
	}

	private record VoiceOption(String voiceId, String name, String category, List<String> labels) {
	}

	private List<VoiceOption> fetchAvailableVoices(String apiKey) throws Exception {
 String url = properties.getElevenLabsBaseUrl().replaceAll("/+$", "") + "/voices";
 HttpRequest req = HttpRequest.newBuilder()
 .uri(URI.create(url))
 .timeout(Duration.ofSeconds(15))
 .header("xi-api-key", apiKey.trim())
 .header("Accept", "application/json")
 .GET()
 .build();
 HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString());
 if (resp.statusCode() != 200) {
 log.warn("ElevenLabs /voices returned HTTP {}", resp.statusCode());
 return List.of();
 }
 JsonNode root = objectMapper.readTree(resp.body());
 JsonNode voicesNode = root.path("voices");
 List<VoiceOption> out = new ArrayList<>();
 if (voicesNode.isArray()) {
 for (JsonNode v : voicesNode) {
 String vid = v.path("voice_id").asText("");
 String name = v.path("name").asText("");
 String cat = v.path("category").asText("");
 List<String> labels = new ArrayList<>();
 JsonNode labelsNode = v.path("labels");
 if (labelsNode.isObject()) {
 labelsNode.fields().forEachRemaining(e -> labels.add(e.getValue().asText("").toLowerCase(Locale.ROOT)));
 }
 if (!vid.isBlank()) {
 out.add(new VoiceOption(vid, name, cat, labels));
 }
 }
 }
 return out;
	}

	private VoiceOption scoreAndPick(List<VoiceOption> voices, String mood, String style) {
 VoiceOption best = null;
 int bestScore = -1;
 for (VoiceOption v : voices) {
 int score = 0;
 // Category match: professional/cloned voices preferred for promo
 if ("professional".equals(v.category()) || "cloned".equals(v.category())) score += 3;
 else if ("premade".equals(v.category())) score += 1;
 // Mood keyword match in labels
 for (String label : v.labels()) {
 if (mood.contains(label) || label.contains(mood)) score += 2;
 if (style.contains(label) || label.contains(style)) score += 1;
 }
 // Name heuristic: "narrator", "news", "deep" suit promo content
 String nameLower = v.name().toLowerCase(Locale.ROOT);
 if (nameLower.contains("narrat") || nameLower.contains("deep") || nameLower.contains("author")) score += 2;
 if (score > bestScore) {
 bestScore = score;
 best = v;
 }
 }
 return best;
	}
}