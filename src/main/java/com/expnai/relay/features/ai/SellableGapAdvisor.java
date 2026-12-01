package com.expnai.relay.features.ai;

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
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import com.expnai.relay.domain.entity.RelayPassage;
import com.expnai.relay.domain.entity.RelayProduct;
import com.expnai.relay.domain.entity.RelaySource;
import com.expnai.relay.features.product.ingest.SourceQualityService;
import com.expnai.relay.features.product.ingest.SourceQualityService.SourceMass;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.genai.Client;
import com.google.genai.types.GenerateContentConfig;
import com.google.genai.types.GenerateContentResponse;

import lombok.RequiredArgsConstructor;

/**
 * Generates an English-only, passage-grounded advisory when sources are Instagram-only or too thin,
 * explaining what is already usable versus what is still missing to ship a sellable digital product.
 */
@Service
@RequiredArgsConstructor
public class SellableGapAdvisor {

	private static final Logger log = LoggerFactory.getLogger(SellableGapAdvisor.class);
	private static final String GEMINI_MODEL = "gemini-3.8-flash";
	private static final String OPENAI_MODEL = "gpt-4o-mini";
	private static final int MAX_SAMPLE_PASSAGES = 12;
	private static final int MAX_SAMPLE_CHARS = 8000;

	private final ObjectMapper objectMapper;
	private final AiUsageMeter aiUsageMeter;

	public record GapAdvice(
			String have,
			List<String> need,
			String suggestedSources,
			String advisory
	) {
	}

	public GapAdvice advise(
			String apiKey,
			RelayProduct product,
			List<RelaySource> sources,
			List<RelayPassage> passages,
			SourceMass mass,
			boolean thin,
			boolean instagramOnly,
			int videosRead,
			int docsRead,
			int postsRead,
			String fallbackAdvisory) {
		String safeFallback = (fallbackAdvisory != null && !fallbackAdvisory.isBlank())
				? fallbackAdvisory.trim()
				: (instagramOnly ? SourceQualityService.INSTAGRAM_ONLY_FALLBACK : SourceQualityService.CLIENT_QUALITY_WARNING);

		if (apiKey == null || apiKey.isBlank()) {
			return fallback(safeFallback);
		}
		try {
			Long productId = product != null ? product.getId() : null;
			String prompt = buildPrompt(product, sources, passages, mass, thin, instagramOnly, videosRead, docsRead, postsRead);
			String rawJson = apiKey.trim().startsWith("sk-")
					? callOpenAiCompatible(apiKey.trim(), prompt, productId)
					: callGemini(apiKey.trim(), prompt, productId);
			return parseResponse(rawJson, safeFallback);
		}
		catch (Exception ex) {
			log.warn("SellableGapAdvisor failed (falling back to static advisory): {}", ex.getMessage());
			return fallback(safeFallback);
		}
	}

	private String buildPrompt(
			RelayProduct product,
			List<RelaySource> sources,
			List<RelayPassage> passages,
			SourceMass mass,
			boolean thin,
			boolean instagramOnly,
			int videosRead,
			int docsRead,
			int postsRead) {
		StringBuilder sb = new StringBuilder();
		sb.append("""
				You are a digital product strategist. Analyze ONLY the indexed source passages below and explain what is already usable versus what is still missing to ship a sellable digital product.

				RULES:
				1. Write strictly in clear, direct English. Never switch to another language even if the sources are in another language.
				2. Say what is already usable from these passages (typically voice, audience, positioning, recurring topics).
				3. Say what is missing to ship a sellable digital product (repeatable method, step-by-step sequence, worked examples, exercises, proof, or enough depth to write cited sections).
				4. Recommend concrete next sources tied specifically to the niche in these passages (e.g. a teaching PDF, a 20+ minute video/sermon/talk, a course outline, or a transcript) — not a generic laundry list.
				5. Never invent methods, frameworks, or credentials that are not in the passages.
				""");
		if (instagramOnly) {
			sb.append("6. IMPORTANT: All sources are Instagram-only. Be explicit that public Instagram captions and bio are usually enough for voice and audience, not for a full manuscript.\n");
		}
		sb.append("""

				Return ONLY valid JSON matching this exact schema:
				{
				  "have": "One concise sentence on what is already usable from these sources",
				  "need": ["missing piece 1", "missing piece 2"],
				  "suggestedSources": "One concrete sentence on what specific sources to add next",
				  "advisory": "A 2-4 sentence user-facing English paragraph combining what you have, what is missing for a sellable product, and what concrete source to add next"
				}
				""");

		String kinds = sources == null ? "none"
				: sources.stream()
						.filter(s -> s != null && s.getKind() != null)
						.map(s -> s.getKind().name())
						.distinct()
						.collect(Collectors.joining(", "));
		int minutes = mass != null ? (int) Math.round(mass.mediaSeconds() / 60.0) : 0;
		int words = mass != null ? mass.wordCount() : 0;
		sb.append("\nSource composition: kinds=[").append(kinds).append("]")
				.append(", videos=").append(videosRead)
				.append(", docs=").append(docsRead)
				.append(", posts=").append(postsRead)
				.append(", mediaMinutes=").append(minutes)
				.append(", indexedWords=").append(words)
				.append(", thin=").append(thin)
				.append(", instagramOnly=").append(instagramOnly)
				.append("\n");

		if (product != null && product.getName() != null && !product.getName().isBlank()) {
			sb.append("Product name: ").append(product.getName().trim()).append("\n");
		}
		if (product != null && product.getInput() != null && !product.getInput().isBlank()) {
			sb.append("User's stated subject / input: ").append(product.getInput().trim()).append("\n");
		}

		sb.append("\nSampled Indexed Passages:\n");
		if (passages != null) {
			int usedChars = 0;
			int count = 0;
			for (RelayPassage p : passages) {
				if (p == null || p.getText() == null || p.getText().isBlank()) {
					continue;
				}
				if (count >= MAX_SAMPLE_PASSAGES || usedChars >= MAX_SAMPLE_CHARS) {
					break;
				}
				String text = p.getText().trim();
				int remaining = MAX_SAMPLE_CHARS - usedChars;
				if (text.length() > remaining) {
					text = text.substring(0, remaining) + "…";
				}
				sb.append("--- Passage ").append(++count);
				if (p.getLocator() != null && !p.getLocator().isBlank()) {
					sb.append(" (").append(p.getLocator()).append(")");
				}
				sb.append(" ---\n").append(text).append("\n\n");
				usedChars += text.length();
			}
		}
		return sb.toString();
	}

	private String callGemini(String apiKey, String prompt, Long productId) {
		Client client = Client.builder().apiKey(apiKey).build();
		GenerateContentConfig config = GenerateContentConfig.builder()
				.responseMimeType("application/json")
				.candidateCount(1)
				.build();
		GenerateContentResponse response = client.models.generateContent(GEMINI_MODEL, prompt, config);
		String text = response.text();
		if (aiUsageMeter != null) {
			aiUsageMeter.recordGeminiChat(productId, 0, GEMINI_MODEL, response, prompt, text, "gap_advisory");
		}
		return text != null ? stripMarkdownFences(text) : "";
	}

	private String callOpenAiCompatible(String apiKey, String prompt, Long productId) throws Exception {
		HttpClient httpClient = HttpClient.newBuilder()
				.connectTimeout(Duration.ofSeconds(20))
				.build();
		Map<String, Object> payload = new LinkedHashMap<>();
		payload.put("model", OPENAI_MODEL);
		payload.put("response_format", Map.of("type", "json_object"));
		payload.put("messages", List.of(
				Map.of("role", "system", "content", "You are a digital product strategist. Respond only with valid JSON in English."),
				Map.of("role", "user", "content", prompt)));

		HttpRequest request = HttpRequest.newBuilder()
				.uri(URI.create("https://api.openai.com/v1/chat/completions"))
				.timeout(Duration.ofSeconds(45))
				.header("Authorization", "Bearer " + apiKey)
				.header("Content-Type", "application/json")
				.POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(payload), StandardCharsets.UTF_8))
				.build();

		HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
		if (response.statusCode() >= 400) {
			throw new IllegalStateException("OpenAI gap advisor returned HTTP " + response.statusCode());
		}
		JsonNode root = objectMapper.readTree(response.body());
		String content = root.path("choices").path(0).path("message").path("content").asText("");
		if (aiUsageMeter != null) {
			aiUsageMeter.recordOpenAiChat(productId, 0, OPENAI_MODEL, root, prompt, content, "gap_advisory");
		}
		return stripMarkdownFences(content);
	}

	GapAdvice parseResponse(String rawJson, String fallbackAdvisory) {
		if (rawJson == null || rawJson.isBlank()) {
			return fallback(fallbackAdvisory);
		}
		try {
			JsonNode node = objectMapper.readTree(stripMarkdownFences(rawJson));
			String have = node.path("have").asText("").trim();
			String suggestedSources = node.path("suggestedSources").asText("").trim();
			List<String> need = new ArrayList<>();
			JsonNode needNode = node.path("need");
			if (needNode.isArray()) {
				for (JsonNode item : needNode) {
					String val = item.asText("").trim();
					if (!val.isEmpty()) {
						need.add(val);
					}
				}
			}
			String advisory = node.path("advisory").asText("").trim();
			if (advisory.isEmpty()) {
				return fallback(fallbackAdvisory);
			}
			return new GapAdvice(have, need, suggestedSources, advisory);
		}
		catch (Exception ex) {
			log.debug("Could not parse SellableGapAdvisor JSON: {}", ex.getMessage());
			return fallback(fallbackAdvisory);
		}
	}

	private static GapAdvice fallback(String fallbackAdvisory) {
		return new GapAdvice("", List.of(), "", fallbackAdvisory);
	}

	private static String stripMarkdownFences(String text) {
		String trimmed = text.trim();
		if (trimmed.startsWith("```")) {
			int firstNewline = trimmed.indexOf('\n');
			if (firstNewline > 0) {
				trimmed = trimmed.substring(firstNewline + 1);
			}
			if (trimmed.endsWith("```")) {
				trimmed = trimmed.substring(0, trimmed.length() - 3);
			}
		}
		return trimmed.trim();
	}
}

