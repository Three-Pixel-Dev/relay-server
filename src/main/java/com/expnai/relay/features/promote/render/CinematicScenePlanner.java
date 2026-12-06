package com.expnai.relay.features.promote.render;

import java.util.ArrayList;
import java.util.List;

import com.expnai.relay.features.promote.service.PromoteMediaSelector.GroundedMedia;
import com.expnai.relay.features.promote.service.PromoteMediaSelector.PageMedia;

/**
 * Deterministically plans a 5-beat promotional story arc (hook -> pain -> proof -> payoff -> CTA)
 * with grounded product visuals, optional licensed stock B-roll, motion presets, and synchronized caption cues.
 */
public final class CinematicScenePlanner {

	private static final double MIN_SCENE_SECONDS = 2.5;
	private static final double MAX_SCENE_SECONDS = 6.5;

	private CinematicScenePlanner() {
	}

	public record PromoScene(
			String beat,
			String headline,
			String narration,
			String visualKind,
			String visualUrl,
			String motionPreset,
			String transitionPreset,
			double startSec,
			double durationSec,
			String audioBase64
	) {
		public PromoScene withTimingAndAudio(double newStartSec, double newDurationSec, String newAudioBase64) {
			return new PromoScene(
					beat, headline, narration, visualKind, visualUrl,
					motionPreset, transitionPreset, newStartSec, newDurationSec, newAudioBase64);
		}
	}

	public record CaptionCue(
			double startSec,
			double endSec,
			String text
	) {
	}

	public record StoryboardPlan(
			List<PromoScene> scenes,
			List<CaptionCue> captions,
			double totalDurationSec
	) {
	}

	public static StoryboardPlan buildInitialPlan(
			GroundedMedia media,
			String clipTitle,
			List<String> licensedBrollUrls) {
		String productTitle = clean(media.productTitle(), 64);
		String focus = clean(clipTitle != null && !clipTitle.isBlank() ? clipTitle : productTitle, 56);
		String topic = clean(media.productTopic(), 90);
		List<PageMedia> pages = media.pages() != null ? media.pages() : List.of();
		PageMedia page1 = pages.size() > 0 ? pages.get(0) : null;
		PageMedia page2 = pages.size() > 1 ? pages.get(1) : page1;
		PageMedia page3 = pages.size() > 2 ? pages.get(2) : page2;

		String brollUrl = (licensedBrollUrls != null && !licensedBrollUrls.isEmpty())
				? licensedBrollUrls.get(0)
				: null;

		List<PromoScene> raw = List.of(
				new PromoScene(
						"hook",
						focus,
						"Stop guessing on " + shortPhrase(topic, 55) + ". Here is what is inside " + productTitle + ".",
						"cover",
						media.coverPublicUrl(),
						"zoom_in",
						"fade",
						0.0,
						3.5,
						null),
				new PromoScene(
						"pain",
						"Why most people stay stuck",
						"Generic tips leave you improvising when it actually counts. You need a clear step-by-step sequence.",
						brollUrl != null ? "stock_broll" : "page",
						brollUrl != null ? brollUrl : pageVisualOrCover(page1, media.coverPublicUrl()),
						"pan_left",
						"slide",
						0.0,
						4.0,
						null),
				new PromoScene(
						"proof",
						page1 != null ? clean(page1.title(), 54) : "Inside the pages",
						page1 != null && page1.excerpt() != null && !page1.excerpt().isBlank()
								? "Start with " + clean(page1.title(), 44) + ": " + clean(page1.excerpt(), 95)
								: "Open straight to structured checklists and real examples you can use today.",
						"page",
						pageVisualOrCover(page1, media.coverPublicUrl()),
						"zoom_pan",
						"slide",
						0.0,
						4.5,
						null),
				new PromoScene(
						"payoff",
						page3 != null ? clean(page3.title(), 54) : "Built for real progress",
						page3 != null && page3.excerpt() != null && !page3.excerpt().isBlank()
								? "Then put " + clean(page3.title(), 44) + " into practice: " + clean(page3.excerpt(), 90)
								: "Everything is organized into quick-reference pages you can finish in one sitting.",
						"page",
						pageVisualOrCover(page3, media.coverPublicUrl()),
						"zoom_out",
						"zoom",
						0.0,
						4.5,
						null),
				new PromoScene(
						"cta",
						productTitle,
						"Get the complete " + productTitle + " guide now — link in the description.",
						"cover",
						media.coverPublicUrl(),
						"zoom_in",
						"fade",
						0.0,
						3.5,
						null));

		return reflowTimingsAndCaptions(raw);
	}

	/**
	 * Recomputes contiguous scene start/end timestamps (clamped to safe bounds) and generates
	 * synchronized caption cues split into readable short phrases per scene.
	 */
	public static StoryboardPlan reflowTimingsAndCaptions(List<PromoScene> scenes) {
		List<PromoScene> timed = new ArrayList<>(scenes.size());
		List<CaptionCue> captions = new ArrayList<>();
		double cursor = 0.0;

		for (PromoScene scene : scenes) {
			double duration = roundTenth(Math.max(MIN_SCENE_SECONDS, Math.min(MAX_SCENE_SECONDS, scene.durationSec())));
			PromoScene updated = scene.withTimingAndAudio(roundTenth(cursor), duration, scene.audioBase64());
			timed.add(updated);

			List<String> chunks = splitCaptionChunks(updated.narration(), 7);
			if (!chunks.isEmpty()) {
				double step = duration / chunks.size();
				for (int i = 0; i < chunks.size(); i++) {
					double cueStart = roundTenth(cursor + i * step);
					double cueEnd = roundTenth(i + 1 == chunks.size() ? cursor + duration : cursor + (i + 1) * step);
					if (cueEnd > cueStart) {
						captions.add(new CaptionCue(cueStart, cueEnd, chunks.get(i)));
					}
				}
			}
			cursor += duration;
		}
		return new StoryboardPlan(List.copyOf(timed), List.copyOf(captions), roundTenth(cursor));
	}

	private static List<String> splitCaptionChunks(String narration, int maxWordsPerChunk) {
		if (narration == null || narration.isBlank()) {
			return List.of();
		}
		String[] words = narration.trim().split("\\s+");
		List<String> chunks = new ArrayList<>();
		StringBuilder current = new StringBuilder();
		int count = 0;
		for (String word : words) {
			if (count > 0) {
				current.append(' ');
			}
			current.append(word);
			count++;
			if (count >= maxWordsPerChunk) {
				chunks.add(current.toString());
				current = new StringBuilder();
				count = 0;
			}
		}
		if (!current.isEmpty()) {
			chunks.add(current.toString());
		}
		return chunks;
	}

	private static String pageVisualOrCover(PageMedia page, String coverUrl) {
		if (page != null && page.graphicPublicUrl() != null && !page.graphicPublicUrl().isBlank()) {
			return page.graphicPublicUrl();
		}
		return coverUrl;
	}

	private static String clean(String raw, int max) {
		if (raw == null || raw.isBlank()) {
			return "";
		}
		String single = raw.replaceAll("\\s+", " ").trim();
		return single.length() <= max ? single : single.substring(0, Math.max(1, max - 1)).trim() + "…";
	}

	private static String shortPhrase(String raw, int max) {
		String cleaned = clean(raw, max);
		return cleaned.isEmpty() ? "this topic" : cleaned;
	}

	private static double roundTenth(double value) {
		return Math.round(value * 10.0) / 10.0;
	}
}
