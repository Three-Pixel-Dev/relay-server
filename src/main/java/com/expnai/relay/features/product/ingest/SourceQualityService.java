package com.expnai.relay.features.product.ingest;

import java.nio.file.Files;
import java.nio.file.Path;
import java.text.NumberFormat;
import java.util.List;
import java.util.Locale;

import org.springframework.stereotype.Service;

import com.expnai.relay.domain.entity.RelayPassage;
import com.expnai.relay.domain.entity.RelayProduct;
import com.expnai.relay.domain.entity.RelaySource;
import com.expnai.relay.domain.enums.RelaySourceKind;
import com.expnai.relay.domain.enums.RelaySourceStatus;
import com.expnai.relay.features.ai.ContentTeachabilityClassifier;
import com.expnai.relay.features.ai.ContentTeachabilityClassifier.ClassificationResult;
import com.expnai.relay.features.product.storage.FileStorageService;

import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
public class SourceQualityService {

	public static final double MIN_MEDIA_MINUTES = 20.0;
	public static final double MIN_MEDIA_SECONDS = MIN_MEDIA_MINUTES * 60.0;
	public static final int MIN_WORDS = 3000;
	public static final int WORDS_PER_MINUTE = 150;
	public static final String CLIENT_QUALITY_WARNING =
			"This source is too thin to build a product from. Add more sources or tell us what you know.";
	public static final String NON_TEACHABLE_WARNING_PREFIX =
			"These sources cannot support a paid digital product.";
	public static final String INSTAGRAM_ONLY_FALLBACK =
			"Instagram captions can help identify voice and audience, but usually don't provide enough detail to build a product. Add a document, transcript, or long video.";

	private final ContentTeachabilityClassifier contentTeachabilityClassifier;
	private final FfmpegAudioService ffmpegAudioService;
	private final FileStorageService fileStorageService;

	public record SourceMass(double mediaSeconds, int wordCount) {
		public boolean isThin() {
			return mediaSeconds < MIN_MEDIA_SECONDS && wordCount < MIN_WORDS;
		}
	}

	public record QualityCheckResult(
			boolean thin,
			boolean nonTeachable,
			boolean instagramOnly,
			List<String> reasons,
			String warningMessage
	) {
		public boolean failsGate() {
			return thin || nonTeachable || instagramOnly;
		}
	}

	/**
	 * Returns true when the successfully indexed source content consists only of Instagram material.
	 * Failed or pending non-Instagram sources do not cancel the Instagram-only determination
	 * when at least one source is READY.
	 */
	public static boolean instagramOnly(List<RelaySource> sources) {
		if (sources == null || sources.isEmpty()) {
			return false;
		}
		List<RelaySource> readySources = sources.stream()
				.filter(s -> s != null && s.getStatus() == RelaySourceStatus.READY)
				.toList();
		List<RelaySource> effectiveSources = !readySources.isEmpty()
				? readySources
				: sources.stream()
						.filter(s -> s != null && s.getStatus() != RelaySourceStatus.FAILED)
						.toList();
		if (effectiveSources.isEmpty()) {
			return false;
		}
		for (RelaySource source : effectiveSources) {
			if (source.getKind() != RelaySourceKind.INSTAGRAM) {
				return false;
			}
		}
		return true;
	}

	/**
	 * Ensures the deterministic Instagram-only explanation is always present when indexed content
	 * is Instagram-only; LLM-generated advice may supplement it but never replace it.
	 * When the warning begins with {@link #NON_TEACHABLE_WARNING_PREFIX}, the prefix is preserved
	 * at the start so continuation blocking continues to work.
	 */
	public static String ensureInstagramOnlyGuidance(String warningText, boolean instagramOnly) {
		if (!instagramOnly) {
			return warningText;
		}
		if (warningText == null || warningText.isBlank()) {
			return INSTAGRAM_ONLY_FALLBACK;
		}
		String trimmed = warningText.trim();
		if (trimmed.contains(INSTAGRAM_ONLY_FALLBACK)) {
			return trimmed;
		}
		if (trimmed.startsWith(NON_TEACHABLE_WARNING_PREFIX)) {
			return trimmed + "\n\n" + INSTAGRAM_ONLY_FALLBACK;
		}
		return INSTAGRAM_ONLY_FALLBACK + "\n\n" + trimmed;
	}

	public static String retainAdvisoryOnContinue(String existingWarning, String thinChip) {
		if (existingWarning != null && !existingWarning.isBlank()) {
			return existingWarning.trim();
		}
		return thinChip;
	}

	public SourceMass measureMass(List<RelaySource> sources, List<RelayPassage> passages) {
		double mediaSeconds = 0.0;
		if (sources != null) {
			for (RelaySource source : sources) {
				if (source == null) {
					continue;
				}
				Double recordedDuration = source.getDurationSeconds();
				if (recordedDuration != null && recordedDuration > 0 && !Double.isNaN(recordedDuration)) {
					mediaSeconds += recordedDuration;
					continue;
				}
				if (source.getKind() != RelaySourceKind.FILE
						|| ffmpegAudioService == null
						|| fileStorageService == null) {
					continue;
				}
				String storageKey = source.getStorageKey();
				if (storageKey == null || storageKey.isBlank()
						|| !FfmpegAudioService.isMediaFilename(source.getName())) {
					continue;
				}
				try {
					Path path = fileStorageService.resolvePath(storageKey);
					if (path != null && Files.exists(path)) {
						double probed = ffmpegAudioService.probeDurationSeconds(path);
						if (probed > 0 && !Double.isNaN(probed)) {
							mediaSeconds += probed;
						}
					}
				}
				catch (Exception ignored) {
					// Ignore probe failures per file and rely on indexed words.
				}
			}
		}

		int wordCount = 0;
		if (passages != null) {
			for (RelayPassage passage : passages) {
				if (passage == null || passage.getText() == null) {
					continue;
				}
				String trimmed = passage.getText().trim();
				if (!trimmed.isEmpty()) {
					wordCount += trimmed.split("\\s+").length;
				}
			}
		}

		return new SourceMass(mediaSeconds, wordCount);
	}

	public String formatThinChip(List<RelaySource> sources, List<RelayPassage> passages) {
		SourceMass mass = measureMass(sources, passages);
		int minutes = (int) Math.round(mass.mediaSeconds() / 60.0);
		int words = mass.wordCount();
		if (minutes > 0 && words > 0) {
			return "Built from thin sources (~" + minutes + " min / ~" + formatNumber(words) + " words)";
		}
		if (minutes > 0) {
			return "Built from thin sources (~" + minutes + " min)";
		}
		return "Built from thin sources (~" + formatNumber(words) + " words)";
	}

	public QualityCheckResult evaluate(
			String chatApiKey,
			RelayProduct product,
			List<RelaySource> sources,
			List<RelayPassage> passages) {
		SourceMass mass = measureMass(sources, passages);
		boolean thin = mass.isThin();
		boolean igOnly = instagramOnly(sources);

		// Locked: skip LLM classifier when thin to save cost; explain remaining mass in minutes or words.
		if (thin) {
			int haveMinutes = (int) Math.round(mass.mediaSeconds() / 60.0);
			int haveWords = mass.wordCount();
			String haveSummary;
			if (haveMinutes > 0 && haveWords > 0) {
				haveSummary = "about " + haveMinutes + " " + plural(haveMinutes, "minute")
						+ " of audio/video (~" + formatNumber(haveWords) + " words)";
			}
			else if (haveMinutes > 0) {
				haveSummary = "about " + haveMinutes + " " + plural(haveMinutes, "minute") + " of audio/video";
			}
			else {
				haveSummary = "about " + formatNumber(haveWords) + " " + plural(haveWords, "word") + " of text";
			}

			int remainingWordsRaw = Math.max(1, MIN_WORDS - haveWords);
			int addWords = Math.max(100, ((remainingWordsRaw + 99) / 100) * 100);
			int addMinutes = mass.mediaSeconds() > 0
					? Math.max(1, (int) Math.ceil((MIN_MEDIA_SECONDS - mass.mediaSeconds()) / 60.0))
					: Math.max(1, (int) Math.ceil((double) remainingWordsRaw / WORDS_PER_MINUTE));

			String reason = "You have " + haveSummary + ".";
			String warningMessage = "This source is too thin to build a product from. " + reason
					+ " Add about " + addMinutes + " more " + plural(addMinutes, "minute")
					+ " of audio/video, or about " + formatNumber(addWords)
					+ " more words of text, to skip this warning.";
			if (igOnly) {
				warningMessage = INSTAGRAM_ONLY_FALLBACK + " " + warningMessage;
			}
			return new QualityCheckResult(true, false, igOnly, List.of(reason), warningMessage);
		}

		ClassificationResult classified = contentTeachabilityClassifier.classify(
				chatApiKey,
				product,
				sources,
				passages);

		if (classified.nonTeachable()) {
			String reason = (classified.reason() != null && !classified.reason().isBlank())
					? classified.reason()
					: "Sources were classified as non-content administrative records (" + classified.contentType() + ").";
			String warningMessage = NON_TEACHABLE_WARNING_PREFIX + " " + reason
					+ " Add a real content source (not an invoice, receipt, or CV) to continue.";
			return new QualityCheckResult(false, true, igOnly, List.of(reason), warningMessage);
		}

		if (igOnly) {
			return new QualityCheckResult(
					false,
					false,
					true,
					List.of("All sources are Instagram profiles/posts without a document or long video."),
					INSTAGRAM_ONLY_FALLBACK);
		}

		return new QualityCheckResult(false, false, false, List.of(), null);
	}

	private static String formatNumber(int value) {
		return NumberFormat.getIntegerInstance(Locale.US).format(value);
	}

	private static String plural(int count, String singular) {
		return count == 1 ? singular : singular + "s";
	}
}
