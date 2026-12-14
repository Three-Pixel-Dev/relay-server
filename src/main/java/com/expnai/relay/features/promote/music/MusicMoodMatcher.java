package com.expnai.relay.features.promote.music;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

import org.springframework.stereotype.Component;

/**
 * Matches product text to a music mood via keyword scoring.
 */
@Component
public class MusicMoodMatcher {

	public enum Mood {
		CALM, UPBEAT, INSPIRATIONAL, TECH, PLAYFUL, DEFAULT
	}

	static final List<String> CALM_KEYWORDS = List.of(
			"journal", "journaling", "mindfulness", "meditation", "sleep", "self-care", "selfcare",
			"planner", "gratitude", "wellness", "yoga", "anxiety", "stress", "relax", "calm");

	static final List<String> UPBEAT_KEYWORDS = List.of(
			"business", "marketing", "productivity", "sales", "freelance", "freelancer",
			"entrepreneur", "startup", "side hustle", "money", "finance", "budget",
			"career", "resume", "etsy", "shop", "ecommerce");

	static final List<String> INSPIRATIONAL_KEYWORDS = List.of(
			"motivation", "motivational", "fitness", "workout", "habits", "habit",
			"goals", "mindset", "success", "leadership", "confidence",
			"transformation", "discipline");

	static final List<String> TECH_KEYWORDS = List.of(
			"ai", "artificial intelligence", "agent", "agents", "automation",
			"coding", "code", "programming", "developer", "software", "saas",
			"crypto", "blockchain", "data", "python", "javascript", "chatgpt", "prompt");

	static final List<String> PLAYFUL_KEYWORDS = List.of(
			"kids", "children", "crafts", "craft", "recipe", "recipes", "cooking",
			"baking", "games", "puzzle", "coloring", "party", "pets", "dog", "cat", "garden");

	private static final Map<Mood, List<String>> KEYWORDS = Map.of(
			Mood.CALM, CALM_KEYWORDS,
			Mood.UPBEAT, UPBEAT_KEYWORDS,
			Mood.INSPIRATIONAL, INSPIRATIONAL_KEYWORDS,
			Mood.TECH, TECH_KEYWORDS,
			Mood.PLAYFUL, PLAYFUL_KEYWORDS);

	public Mood match(String productTitle, String productTopic, String clipTitle) {
		String text = buildText(productTitle, productTopic, clipTitle);
		if (text.isBlank()) return Mood.DEFAULT;

		int bestScore = 0;
		Mood bestMood = Mood.DEFAULT;
		for (Mood mood : new Mood[]{Mood.CALM, Mood.UPBEAT, Mood.INSPIRATIONAL, Mood.TECH, Mood.PLAYFUL}) {
			int score = score(text, KEYWORDS.get(mood));
			if (score > bestScore) {
				bestScore = score;
				bestMood = mood;
			}
		}
		return bestScore > 0 ? bestMood : Mood.DEFAULT;
	}

	private int score(String text, List<String> keywords) {
		int hits = 0;
		for (String kw : keywords) {
			if (containsWord(text, kw)) hits++;
		}
		return hits;
	}

	static boolean containsWord(String text, String keyword) {
		if (keyword.contains(" ")) {
			return text.contains(keyword);
		}
		Pattern p = Pattern.compile("\\b" + Pattern.quote(keyword) + "\\b");
		return p.matcher(text).find();
	}

	private String buildText(String... parts) {
		StringBuilder sb = new StringBuilder();
		for (String p : parts) {
			if (p != null && !p.isBlank()) {
				if (!sb.isEmpty()) sb.append(' ');
				sb.append(p.trim().toLowerCase(Locale.ROOT));
			}
		}
		return sb.toString();
	}
}