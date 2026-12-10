package com.expnai.relay.features.promote.render;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Generates images via Gemini Imagen API for promo video scenes.
 * Returns base64-encoded PNG bytes that can be served as data URIs or uploaded to storage.
 * Falls back gracefully — if generation fails, the scene renders with a solid color background instead.
 */
@Component
public class GeminiImageGenerator {

	private static final Logger log = LoggerFactory.getLogger(GeminiImageGenerator.class);
	private static final String DEFAULT_IMAGE_MODEL = "imagen-3.0-generate-002";
	private static final int DEFAULT_WIDTH = 1080;
	private static final int DEFAULT_HEIGHT = 1920;

	private final PromoteRenderProperties properties;
	private final ObjectMapper objectMapper;
	private final HttpClient http;

	@Autowired
	public GeminiImageGenerator(PromoteRenderProperties properties, ObjectMapper objectMapper) {
 this(properties, objectMapper, HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).build());
	}

	GeminiImageGenerator(PromoteRenderProperties properties, ObjectMapper objectMapper, HttpClient http) {
 this.properties = properties;
 this.objectMapper = objectMapper;
 this.http = http;
	}

	public record GeneratedImage(byte[] pngBytes, String mimeType) {
 public String toDataUri() {
 return "data:" + mimeType + ";base64," + Base64.getEncoder().encodeToString(pngBytes);
 }
	}

	/**
 * Generates an image from a text prompt using Gemini Imagen.
 * Returns empty if the API key is not configured or generation fails.
 */
	public Optional<GeneratedImage> generate(String prompt, String aspectRatio) {
 String apiKey = properties.getGeminiApiKey();
 if (apiKey == null || apiKey.isBlank()) {
 log.debug("Gemini API key not configured; skipping image generation");
 return Optional.empty();
 }
 if (prompt == null || prompt.isBlank()) {
 return Optional.empty();
 }

 try {
 String model = properties.getGeminiImageModel();
 Map<String, Object> instance = new LinkedHashMap<>();
 instance.put("prompt", enhancePrompt(prompt));

 Map<String, Object> parameters = new LinkedHashMap<>();
 parameters.put("sampleCount", 1);
 parameters.put("aspectRatio", mapAspectRatio(aspectRatio));
 parameters.put("negativePrompt", "human faces, photorealistic people, text, watermark, logo, blurry");

 Map<String, Object> body = new LinkedHashMap<>();
 body.put("instances", List.of(instance));
 body.put("parameters", parameters);

 String json = objectMapper.writeValueAsString(body);
 String url = "https://generativelanguage.googleapis.com/v1beta/models/" + model + ":predict?key=" + apiKey;

 HttpRequest req = HttpRequest.newBuilder()
 .uri(URI.create(url))
 .timeout(Duration.ofSeconds(properties.getGeminiTimeoutSeconds()))
 .header("Content-Type", "application/json")
 .POST(HttpRequest.BodyPublishers.ofString(json, StandardCharsets.UTF_8))
 .build();

 HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString());
 if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
 log.warn("Gemini Imagen failed HTTP {}: {}", resp.statusCode(), truncate(resp.body()));
 return Optional.empty();
 }

 JsonNode root = objectMapper.readTree(resp.body());
 JsonNode predictions = root.path("predictions");
 if (!predictions.isArray() || predictions.isEmpty()) {
 log.warn("Gemini Imagen returned no predictions");
 return Optional.empty();
 }

 JsonNode first = predictions.get(0);
 String b64 = first.path("bytesBase64Encoded").asText("");
 if (b64.isBlank()) {
 // Try alternative response format
 b64 = first.path("image").path("bytesBase64Encoded").asText("");
 }
 if (b64.isBlank()) {
 log.warn("Gemini Imagen response missing bytesBase64Encoded");
 return Optional.empty();
 }

 byte[] pngBytes = Base64.getDecoder().decode(b64);
 log.info("Gemini Imagen generated image ({} bytes) for prompt: {}", pngBytes.length, truncate(prompt));
 return Optional.of(new GeneratedImage(pngBytes, "image/png"));

 } catch (Exception ex) {
 log.warn("Gemini Imagen error: {} — scene will render without AI-generated visual", ex.getMessage());
 return Optional.empty();
 }
	}

	/**
 * Enhances the raw prompt with style directives for consistent promo video aesthetics.
 */
	private static String enhancePrompt(String raw) {
 return raw + ", cinematic product photography, dramatic lighting, clean composition, "
 + "no human faces, no text overlays, high resolution, professional commercial style";
	}

	private static String mapAspectRatio(String ar) {
 if (ar == null) return "9:16";
 return switch (ar) {
 case "16:9" -> "16:9";
 case "1:1" -> "1:1";
 case "4:5" -> "4:5";
 default -> "9:16";
 };
	}

	private static String truncate(String s) {
 if (s == null) return "";
 return s.length() > 300 ? s.substring(0, 300) + "…" : s;
	}
}