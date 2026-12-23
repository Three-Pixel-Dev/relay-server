package com.expnai.relay.features.promote.service;

import java.util.Arrays;
import java.util.Locale;
import java.util.Set;

import org.springframework.stereotype.Component;

import com.expnai.relay.domain.entity.RelayListing;
import com.expnai.relay.domain.entity.RelayProduct;
import com.expnai.relay.domain.repository.RelayListingRepository;

@Component
public class PromoPromiseResolver {

	private static final Set<String> UNAMBIGUOUS_VERBS = Set.of(
			"turn", "build", "create", "get", "make", "write", "launch", "grow", "learn", "save", "earn",
			"sell", "find", "fix", "reduce", "boost", "increase", "improve", "organize", "organise",
			"automate", "achieve", "deliver", "publish", "attract", "convert", "hire", "quit", "escape",
			"unlock", "discover", "become", "beat", "crush", "eliminate", "streamline", "simplify",
			"protect", "restore", "rebuild", "relaunch", "rebrand", "rethink", "rework", "upgrade",
			"outperform", "outpace", "dominate", "accelerate", "maximize", "maximise", "minimize",
			"minimise", "optimize", "optimise", "personalize", "personalise", "customize", "customise",
			"prioritize", "prioritise", "delegate", "outsource", "monetize", "monetise", "diversify",
			"expand", "extend", "shorten", "lengthen", "deepen", "broaden", "sharpen", "polish",
			"refine", "elevate", "amplify", "multiply", "prepare", "recover", "train", "teach",
			"manage", "develop", "gain", "lose", "overcome", "understand", "avoid", "keep", "stay",
			"feel", "replace", "transform", "handle");

	private static final Set<String> AMBIGUOUS_VERBS = Set.of(
			"book", "plan", "master", "close", "scale", "perfect", "narrow", "tailor", "double",
			"triple", "cut", "win", "reach", "start", "stop", "finish", "design", "market", "run");

	private static final Set<String> DETERMINERS = Set.of(
			"a", "an", "the", "their", "your", "my", "more", "better", "every", "this");

	private static final Set<String> STOP_WORDS = Set.of(
			"without", "by", "so", "who", "that", "while", "when", "or");

	private final RelayListingRepository listingRepository;

	public PromoPromiseResolver(RelayListingRepository listingRepository) {
		this.listingRepository = listingRepository;
	}

	public String resolve(RelayProduct product, String bookTitle) {
		if (product == null) {
			return null;
		}
		String listingHeadline = null;
		if (listingRepository != null && product.getId() != null) {
			listingHeadline = listingRepository
					.findFirstByProductIdAndPlatformIgnoreCase(product.getId(), "whop")
					.map(RelayListing::getHeadline).orElse(null);
		}
		String pocketHeadline = null;
		if (product.getChosenPocket() != null) {
			pocketHeadline = product.getChosenPocket().getHeadline();
		}
		return derive(listingHeadline, pocketHeadline, bookTitle);
	}

	public static String derive(String listingHeadline, String pocketHeadline, String bookTitle) {
		boolean rawTruncatedCopy = isRawPrefix(listingHeadline, pocketHeadline);
		String fromPocket = fromHeadline(pocketHeadline, false);
		String fromListing = rawTruncatedCopy ? null : fromHeadline(listingHeadline, true);
		if (fromListing != null && !isTruncatedCopy(fromListing, fromPocket)) {
			return fromListing;
		}
		if (fromPocket != null) {
			return fromPocket;
		}
		if (bookTitle != null) {
			int idx = bookTitle.indexOf(": ");
			if (idx >= 0) {
				String tail = bookTitle.substring(idx + 2).trim();
				if (tail.startsWith("How to") || startsWithOutcomeVerb(tail)) {
					return clean(tail);
				}
			}
		}
		return null;
	}

	private static String fromHeadline(String headline, boolean listing) {
		if (headline == null || headline.isBlank()) {
			return null;
		}
		String trimmed = headline.trim();
		if (listing && (trimmed.endsWith("…") || trimmed.endsWith("..."))) {
			return null;
		}
		String lower = trimmed.toLowerCase(Locale.ROOT);
		String prefix = lower.startsWith("we help") ? "we help" : lower.startsWith("i help") ? "i help" : null;
		if (prefix != null && trimmed.length() > prefix.length()
				&& Character.isWhitespace(trimmed.charAt(prefix.length()))) {
			return pocketRule(trimmed);
		}
		return clean(trimmed);
	}

	private static boolean isRawPrefix(String listing, String pocket) {
		if (listing == null || pocket == null || listing.isBlank() || pocket.isBlank()) {
			return false;
		}
		String normalizedListing = listing.trim().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
		String normalizedPocket = pocket.trim().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
		return normalizedListing.length() < normalizedPocket.length()
				&& normalizedPocket.startsWith(normalizedListing);
	}

	private static boolean isTruncatedCopy(String listing, String pocket) {
		if (listing == null || pocket == null || listing.length() >= pocket.length()) {
			return false;
		}
		if (!pocket.toLowerCase(Locale.ROOT).startsWith(listing.toLowerCase(Locale.ROOT))) {
			return false;
		}
		String remainder = pocket.substring(listing.length());
		if (!remainder.startsWith(" ")) {
			return true;
		}
		String lastWord = listing.substring(listing.lastIndexOf(' ') + 1).toLowerCase(Locale.ROOT);
		return Set.of("of", "into", "to", "and", "the", "a", "an", "for", "with", "without",
				"from", "by", "on", "in", "at", "as", "or", "but", "your", "my", "their", "this", "that")
				.contains(lastWord);
	}

	private static String pocketRule(String headline) {
		String[] words = headline.trim().split("\\s+");
		for (int i = 2; i < words.length; i++) {
			String lower = stripPunct(words[i]).toLowerCase(Locale.ROOT);
			if (STOP_WORDS.contains(lower)) {
				break;
			}
			if (i > 2 && isVerbAt(words, i)
					&& !"and".equals(stripPunct(words[i - 1]).toLowerCase(Locale.ROOT))) {
				String tail = String.join(" ", Arrays.copyOfRange(words, i, words.length));
				return clean(rewritePronouns(tail));
			}
		}
		String rest = headline.trim().replaceFirst("(?i)^(I|We)\\s+help\\s+", "");
		return rest.isBlank() ? null : clean("Helping " + rest);
	}

	private static boolean isVerbAt(String[] words, int i) {
		String lower = stripPunct(words[i]).toLowerCase(Locale.ROOT);
		if (UNAMBIGUOUS_VERBS.contains(lower)) {
			return true;
		}
		if (AMBIGUOUS_VERBS.contains(lower)) {
			if (i + 1 >= words.length) {
				return false;
			}
			String next = stripPunct(words[i + 1]).toLowerCase(Locale.ROOT);
			return DETERMINERS.contains(next) || next.matches("\\d+.*");
		}
		return false;
	}

	private static String rewritePronouns(String text) {
		String[] words = text.split("\\s+");
		for (int i = 0; i < words.length; i++) {
			String w = words[i];
			String lower = stripPunct(w).toLowerCase(Locale.ROOT);
			String repl = switch (lower) {
				case "their" -> "your";
				case "theirs" -> "yours";
				case "they" -> "you";
				case "them" -> "you";
				case "themselves" -> "yourself";
				case "they're" -> "you're";
				case "they've" -> "you've";
				case "they'll" -> "you'll";
				case "they'd" -> "you'd";
				default -> null;
			};
			if (repl != null) {
				String suffix = "";
				int end = w.length();
				while (end > 0 && ".,!?;:)\"'".indexOf(w.charAt(end - 1)) >= 0) {
					suffix = w.charAt(end - 1) + suffix;
					end--;
				}
				words[i] = repl + suffix;
			}
		}
		return String.join(" ", words);
	}

	static boolean startsWithOutcomeVerb(String text) {
		if (text == null || text.isBlank()) {
			return false;
		}
		String[] words = text.trim().split("\\s+");
		return isVerbAt(words, 0);
	}

	public static boolean startsWithKnownVerb(String promise) {
		return startsWithOutcomeVerb(promise);
	}

	private static String stripPunct(String w) {
		return w.replaceAll("^[^A-Za-z']+|[^A-Za-z']+$", "");
	}

	static String clean(String value) {
		if (value == null) {
			return null;
		}
		String s = value.trim().replaceAll("\\s+", " ");
		if (s.length() >= 2 && ((s.startsWith("“") && s.endsWith("”"))
				|| (s.startsWith("\"") && s.endsWith("\""))
				|| (s.startsWith("'") && s.endsWith("'")))) {
			s = s.substring(1, s.length() - 1).trim();
		}
		while (s.endsWith(".")) {
			s = s.substring(0, s.length() - 1).trim();
		}
		if (s.isBlank()) {
			return null;
		}
		if (s.length() > 70) {
			int idx = s.toLowerCase(Locale.ROOT).indexOf(" without ");
			if (idx > 0) {
				String dropped = s.substring(0, idx).trim();
				if (!dropped.isBlank() && dropped.length() <= 70) {
					s = dropped;
				}
			}
		}
		if (s.length() > 70) {
			int cut = s.lastIndexOf(' ', 69);
			if (cut <= 0) {
				cut = 69;
			}
			s = s.substring(0, cut).trim() + "…";
		}
		if (!s.isEmpty()) {
			s = Character.toUpperCase(s.charAt(0)) + s.substring(1);
		}
		return s.isBlank() ? null : s;
	}
}

