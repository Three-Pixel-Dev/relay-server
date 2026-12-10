package com.expnai.relay.features.promote.render;

import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import com.expnai.relay.common.exception.BusinessRuleException;
import com.expnai.relay.features.promote.service.PromoteMediaSelector.GroundedMedia;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Uses Gemini to plan promo video scenes: recipes, copy, visual generation prompts,
 * motion presets, and transitions. Adapted from enterprise-erp-saas hybrid_film pipeline.
 * Gemini never writes rendering code — it produces a structured JSON spec consumed by Remotion.
 */
@Component
public class GeminiVideoPlanner {

	private static final Logger log = LoggerFactory.getLogger(GeminiVideoPlanner.class);
	private static final String DEFAULT_MODEL = "gemini-2.0-flash";
	private static final double MIN_SCENE_SEC = 2.5;
	private static final double MAX_SCENE_SEC = 6.5;

	private final ObjectMapper objectMapper;
	private final PromoteRenderProperties properties;
	private final HttpClient http;
	private final GeminiImageGenerator imageGenerator;

	@Autowired
	public GeminiVideoPlanner(ObjectMapper objectMapper, PromoteRenderProperties properties, GeminiImageGenerator imageGenerator) {
		this(objectMapper, properties, imageGenerator, HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).build());
	}

	GeminiVideoPlanner(ObjectMapper objectMapper, PromoteRenderProperties properties, GeminiImageGenerator imageGenerator, HttpClient http) {
		this.objectMapper = objectMapper;
		this.properties = properties;
		this.imageGenerator = imageGenerator;
		this.http = http;
	}

	public record GeminiScene(
			String beat,
			String headline,
			String narration,
			String visualKind,
			String visualUrl,
			String visualPrompt,
			String motionPreset,
			String transitionPreset,
			double durationSec
	) {
	}

	public record GeminiScenePlan(
			List<GeminiScene> scenes,
			BigDecimal estimatedSpendUsd,
			String styleKey,
			String mood
	) {
	}

	public GeminiScenePlan plan(GroundedMedia media, String clipTitle, String modelOverride) {
		String apiKey = properties.getGeminiApiKey();
		if (apiKey == null || apiKey.isBlank()) {
			log.warn("Gemini API key not configured; falling back to deterministic scene plan");
			return buildFallbackPlan(media, clipTitle);
		}
		String model = (modelOverride != null && !modelOverride.isBlank()) ? modelOverride : DEFAULT_MODEL;
		try {
			String prompt = buildPlanningPrompt(media, clipTitle);
			Map<String, Object> body = new LinkedHashMap<>();
			body.put("contents", List.of(Map.of("role", "user", "parts", List.of(Map.of("text", prompt)))));
			body.put("generationConfig", Map.of(
					"temperature", 0.7,
					"responseMimeType", "application/json",
					"maxOutputTokens", 4096));

			String json = objectMapper.writeValueAsString(body);
			String url = "https://generativelanguage.googleapis.com/v1beta/models/" + model + ":generateContent?key=" + apiKey;
			HttpRequest req = HttpRequest.newBuilder()
					.uri(URI.create(url))
					.timeout(Duration.ofSeconds(properties.getGeminiTimeoutSeconds()))
					.header("Content-Type", "application/json")
					.POST(HttpRequest.BodyPublishers.ofString(json, StandardCharsets.UTF_8))
					.build();
			HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString());
			if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
				log.warn("Gemini planning failed HTTP {}: {}", resp.statusCode(), truncate(resp.body()));
				return buildFallbackPlan(media, clipTitle);
			}
			JsonNode root = objectMapper.readTree(resp.body());
			JsonNode candidates = root.path("candidates");
			if (!candidates.isArray() || candidates.isEmpty()) {
				log.warn("Gemini returned no candidates; using fallback plan");
				return buildFallbackPlan(media, clipTitle);
			}
			String text = candidates.get(0).path("content").path("parts").get(0).path("text").asText("");
			return parseGeminiResponse(text, media, clipTitle);
		} catch (Exception ex) {
			log.warn("Gemini planning error: {} — using fallback", ex.getMessage());
			return buildFallbackPlan(media, clipTitle);
		}
	}

	private GeminiScenePlan parseGeminiResponse(String text, GroundedMedia media, String clipTitle) {
		try {
			JsonNode root = objectMapper.readTree(text);
			List<GeminiScene> rawScenes = new ArrayList<>();
			JsonNode scenesNode = root.path("scenes");
			if (scenesNode.isArray()) {
				for (JsonNode s : scenesNode) {
					rawScenes.add(new GeminiScene(
							text(s, "beat", "scene"),
							text(s, "headline", ""),
							text(s, "narration", ""),
							text(s, "visualKind", "ai_generated"),
							null,
							text(s, "visualPrompt", ""),
							text(s, "motionPreset", "zoom_in"),
							text(s, "transitionPreset", "fade"),
							clampDuration(s.path("durationSec").asDouble(3.5))));
				}
			}
			if (rawScenes.isEmpty()) {
				return buildFallbackPlan(media, clipTitle);
			}
			// Generate AI images for scenes that request them
			List<GeminiScene> scenes = new ArrayList<>(rawScenes.size());
			for (GeminiScene gs : rawScenes) {
				String visualUrl = null;
				if ("ai_generated".equals(gs.visualKind()) && gs.visualPrompt() != null && !gs.visualPrompt().isBlank()) {
					Optional<GeminiImageGenerator.GeneratedImage> img = imageGenerator.generate(gs.visualPrompt(), "9:16");
					if (img.isPresent()) {
						visualUrl = img.get().toDataUri();
					}
				}
				scenes.add(new GeminiScene(
						gs.beat(), gs.headline(), gs.narration(), gs.visualKind(),
						visualUrl, gs.visualPrompt(), gs.motionPreset(),
						gs.transitionPreset(), gs.durationSec()));
			}
			BigDecimal spend = root.has("estimatedSpendUsd")
					? new BigDecimal(root.get("estimatedSpendUsd").asText("0"))
					: estimateSpend(scenes);
			return new GeminiScenePlan(List.copyOf(scenes), spend,
					text(root, "styleKey", "clean"), text(root, "mood", "upbeat"));
		} catch (Exception ex) {
			log.warn("Failed to parse Gemini plan JSON: {}", ex.getMessage());
			return buildFallbackPlan(media, clipTitle);
		}
	}

	private GeminiScenePlan buildFallbackPlan(GroundedMedia media, String clipTitle) {
		String title = clean(media.productTitle(), 64);
		String focus = clean(clipTitle != null && !clipTitle.isBlank() ? clipTitle : title, 56);
		List<GeminiScene> scenes = List.of(
				new GeminiScene("hook", focus,
						"Stop guessing. Here is what is inside " + title + ".",
						"cover", media.coverPublicUrl(), null, "zoom_in", "fade", 3.5),
				new GeminiScene("pain", "Why most people stay stuck",
						"Generic tips leave you improvising when it counts.",
						"page", null, null, "pan_left", "slide", 4.0),
				new GeminiScene("proof", "Inside the pages",
						"Structured checklists and real examples you can use today.",
						"page", null, null, "zoom_pan", "slide", 4.5),
				new GeminiScene("payoff", "Built for real progress",
						"Everything organized into quick-reference pages.",
						"page", null, null, "zoom_out", "zoom", 4.5),
				new GeminiScene("cta", title,
						"Get the complete " + title + " guide now.",
						"cover", media.coverPublicUrl(), null, "zoom_in", "fade", 3.5));
		return new GeminiScenePlan(scenes, BigDecimal.ZERO, "clean", "upbeat");
	}

	private String buildPlanningPrompt(GroundedMedia media, String clipTitle) {
		return """
				You are a promo video director. Plan a 5-beat promotional Short (hook, pain, proof, payoff, cta).
				PRODUCT: %s
				TOPIC: %s
				CLIP TITLE: %s
				Return JSON: {"styleKey":"clean|bold|editorial","mood":"upbeat|energetic|inspiring|calm",
				"estimatedSpendUsd":"0.05","scenes":[{"beat":"hook","headline":"max70","narration":"max120",
				"visualKind":"ai_generated|cover|page","visualPrompt":"prompt if ai_generated",
				"motionPreset":"zoom_in|pan_left|zoom_pan|still","transitionPreset":"fade|slide|zoom",
				"durationSec":3.5}]}
				Rules: narration must be speakable English. Duration 2.5-6.5s per scene. No human faces in prompts.
				""".formatted(
				clean(media.productTitle(), 200),
				clean(media.productTopic(), 200),
				clean(clipTitle, 100));
	}

	private static double clampDuration(double sec) {
		return Math.max(MIN_SCENE_SEC, Math.min(MAX_SCENE_SEC, sec));
	}

	private static BigDecimal estimateSpend(List<GeminiScene> scenes) {
		long aiScenes = scenes.stream().filter(s -> "ai_generated".equals(s.visualKind())).count();
		return new BigDecimal("0.02").multiply(new BigDecimal(aiScenes));
	}

	private static String text(JsonNode node, String field, String fallback) {
		if (node == null) return fallback;
		JsonNode child = node.get(field);
		if (child == null || child.isNull()) return fallback;
		String val = child.asText(fallback);
		return val != null && !val.isBlank() ? val : fallback;
	}

	private static String clean(String raw, int max) {
		if (raw == null || raw.isBlank()) return "";
		String single = raw.replaceAll("\\s+", " ").trim();
		return single.length() <= max ? single : single.substring(0, Math.max(1, max - 1)).trim() + "…";
	}

	private static String truncate(String body) {
		if (body == null) return "";
		return body.length() > 400 ? body.substring(0, 400) + "…" : body;
	}
}