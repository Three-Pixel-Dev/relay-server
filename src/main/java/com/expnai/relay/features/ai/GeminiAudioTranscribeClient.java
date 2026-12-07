package com.expnai.relay.features.ai;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import com.google.genai.Client;
import com.google.genai.types.Content;
import com.google.genai.types.GenerateContentConfig;
import com.google.genai.types.GenerateContentResponse;
import com.google.genai.types.Part;

import lombok.RequiredArgsConstructor;

/**
 * Transcribes source audio with {@code gemini-3.8-flash} using the user's Gemini chat key.
 * Usage is metered as {@code source_audio_transcribe}.
 */
@Service
@RequiredArgsConstructor
public class GeminiAudioTranscribeClient {

	private static final Logger log = LoggerFactory.getLogger(GeminiAudioTranscribeClient.class);
	private static final String MODEL_ID = "gemini-3.8-flash";

	private static final String TRANSCRIBE_PROMPT = """
			Transcribe this audio into plain text in the original spoken language.
			Keep natural paragraphs. If speakers change, start a new paragraph.
			Prefix each paragraph with an estimated timestamp like [m:ss] from the start of this clip.
			Do not add a title, summary, translation, or commentary.
			Output ONLY the transcript. If there is no speech, return an empty string.
			""";

	private final AiUsageMeter aiUsageMeter;

	public String transcribeWav(String apiKey, byte[] wavBytes, Long productId, String sourceName) {
		if (apiKey == null || apiKey.isBlank()) {
			throw new IllegalArgumentException(
					"Connect a Google Gemini API key (AIza…) to transcribe audio sources.");
		}
		String trimmedKey = apiKey.trim();
		if (trimmedKey.startsWith("sk-")) {
			throw new IllegalArgumentException(
					"Audio transcription requires a Google Gemini API key (AIza…), not an OpenAI key.");
		}
		if (wavBytes == null || wavBytes.length == 0) {
			return "";
		}

		Client client = Client.builder().apiKey(trimmedKey).build();
		Content content = Content.fromParts(
				Part.fromBytes(wavBytes, "audio/wav"),
				Part.fromText(TRANSCRIBE_PROMPT));
		GenerateContentConfig config = GenerateContentConfig.builder()
				.candidateCount(1)
				.build();

		GenerateContentResponse response;
		String rawText;
		try {
			response = client.models.generateContent(MODEL_ID, content, config);
			rawText = response.text();
		}
		catch (Exception ex) {
			log.warn("Gemini transcription failed for {} (product={}): {}", sourceName, productId, ex.getMessage());
			throw new IllegalArgumentException(toFriendlyTranscribeError(ex), ex);
		}
		aiUsageMeter.recordGeminiChat(
				productId,
				0,
				MODEL_ID,
				response,
				TRANSCRIBE_PROMPT,
				rawText != null ? rawText : "",
				"source_audio_transcribe");

		if (rawText == null || rawText.isBlank()) {
			log.debug("Gemini transcription empty for {} (product={})", sourceName, productId);
			return "";
		}
		return stripOuterCodeFences(rawText);
	}

	public static String toFriendlyTranscribeError(Throwable ex) {
		String raw = ex != null && ex.getMessage() != null ? ex.getMessage() : "";
		String upper = raw.toUpperCase();
		if (upper.contains("SAFETY") || upper.contains("PROHIBITED_CONTENT") || upper.contains("BLOCKLIST")) {
			return "This video or audio couldn't be transcribed because it triggered AI safety filters. Try uploading a text transcript (.txt or .srt) instead.";
		}
		if (upper.contains("RECITATION")) {
			return "This video or audio couldn't be transcribed due to copyright or recitation filters. Try uploading a text transcript (.txt or .srt) instead.";
		}
		if (upper.contains("429") || upper.contains("RESOURCE_EXHAUSTED") || upper.contains("QUOTA")) {
			return "AI transcription is temporarily rate-limited. Wait a minute and try again.";
		}
		return "We couldn't transcribe this audio automatically. Try uploading a text transcript (.txt or .srt) instead.";
	}

	private String stripOuterCodeFences(String text) {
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
