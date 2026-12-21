package com.expnai.relay.features.distribute.growth;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/** Short search phrases taken from a niche that may be a whole sentence, and the title made from one. */
public final class TitleKeywords {

	public static final int MAX_TITLE = 80;
	private static final int MAX_WORDS = 4;
	private static final Set<String> ACRONYMS = Set.of(
			"adhd", "ai", "asd", "diy", "hr", "ocd", "ptsd", "seo", "ui", "ux");

	private static final Pattern LEAD_IN = Pattern.compile(
			"^(i|we)?\\s*(am |are )?(help(s|ing)?|teach(es|ing)?|show(s|ing)?|for)\\s+");
	/** Where the audience ends and what they want begins. */
	private static final Pattern AUDIENCE_END = Pattern.compile(
			"\\b(to|who|that|with|without|so|by|build|create|make|get|find|learn|avoid|stop|start|turn|grow|sell|"
					+ "write|plan|manage|run|keep|use|overcome|improve|launch|organi[sz]e)\\b|[,.;:]");

	private TitleKeywords() {
	}

	/** Best first: who it is for, the last two words of that, then the halves of the title. */
	public static List<String> candidates(String niche, String title) {
		LinkedHashSet<String> out = new LinkedHashSet<>();
		if (niche != null) {
			String text = LEAD_IN.matcher(niche.trim().toLowerCase(Locale.ROOT)).replaceFirst("");
			var end = AUDIENCE_END.matcher(text);
			List<String> words = words(end.find() ? text.substring(0, end.start()) : text);
			if (!words.isEmpty()) {
				out.add(String.join(" ", words.subList(Math.max(0, words.size() - MAX_WORDS), words.size())));
				if (words.size() > 2) {
					out.add(String.join(" ", words.subList(words.size() - 2, words.size())));
				}
			}
		}
		if (title != null) {
			for (String part : title.toLowerCase(Locale.ROOT).split(":")) {
				List<String> words = words(part);
				if (!words.isEmpty() && words.size() <= MAX_WORDS) {
					out.add(String.join(" ", words));
				}
			}
		}
		return new ArrayList<>(out);
	}

	/** True when the suggestions show that people type this phrase. */
	public static boolean isTyped(String phrase, List<String> suggestions) {
		return suggestions.stream().anyMatch(s -> s.startsWith(phrase));
	}

	/** Suggestions about the same audience, for tags. */
	public static List<String> related(String phrase, List<String> suggestions) {
		List<String> words = words(phrase);
		String core = String.join(" ", words.subList(Math.max(0, words.size() - 2), words.size()));
		LinkedHashSet<String> out = new LinkedHashSet<>();
		out.add(phrase);
		suggestions.stream().filter(s -> s.startsWith(core)).forEach(out::add);
		return out.stream().limit(5).toList();
	}

	/** "Search Phrase: Product", within the 80 characters a listing allows. */
	public static String titleB(String phrase, String title) {
		StringBuilder lead = new StringBuilder();
		for (String word : words(phrase)) {
			if (!lead.isEmpty()) {
				lead.append(' ');
			}
			lead.append(ACRONYMS.contains(word)
					? word.toUpperCase(Locale.ROOT)
					: Character.toUpperCase(word.charAt(0)) + word.substring(1));
		}
		int colon = title.indexOf(':');
		String main = colon > 0 ? title.substring(0, colon).trim() : title.trim();
		return clamp(lead + ": " + main);
	}

	/** Cuts at a word boundary. */
	public static String clamp(String text) {
		if (text.length() <= MAX_TITLE) {
			return text;
		}
		int cut = text.lastIndexOf(' ', MAX_TITLE);
		return text.substring(0, cut > 0 ? cut : MAX_TITLE);
	}

	private static List<String> words(String text) {
		return Arrays.stream(text.trim().split("\\s+")).filter(w -> !w.isBlank()).toList();
	}
}
