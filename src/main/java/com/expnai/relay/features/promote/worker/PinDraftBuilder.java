package com.expnai.relay.features.promote.worker;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.expnai.relay.domain.entity.RelaySection;
import com.expnai.relay.features.promote.render.runtime.ProductPdfPageExtractor.ExtractedPage;

/** Builds 40 grounded pin drafts from real sections. No invented words. */
public final class PinDraftBuilder {

	public enum Style { COVER, PAGE, STEPS, IDEA }

	public record Draft(Style style, String label, String title, String sectionTitle,
			String productTitle, String body, List<String> items, String caption,
			String contentKey, int pageIndex, int coverIndex, int repeat) {

		public Draft withRepeat(int newRepeat) {
			return new Draft(style, label, title, sectionTitle, productTitle, body,
					items, caption, contentKey, pageIndex, coverIndex, newRepeat);
		}
	}

	private static final Pattern NUMBERED = Pattern.compile("^\\s*(\\d{1,2})[.)]\\s+(.+)$");
	private static final Pattern BULLET = Pattern.compile("^\\s*(?:[-*+]\\s+|\\[\\s*[ xX]\\]\\s+)(.+)$");
	private static final Pattern HEADING = Pattern.compile("^\\s{0,3}#{1,6}\\s+(.*)$");
	private static final Pattern IMAGE = Pattern.compile("!\\[[^\\]]*\\]\\([^)]*\\)");
	private static final Pattern LINK = Pattern.compile("\\[([^\\]]*)\\]\\([^)]*\\)");
	private static final Pattern TABLE_ROW = Pattern.compile("^\\s*\\|.*\\|\\s*$");
	private static final Pattern TABLE_SEP = Pattern.compile("^\\s*\\|?\\s*:?-{2,}:?\\s*(\\|\\s*:?-{2,}:?\\s*)+\\|?\\s*$");
	private static final Pattern FENCE = Pattern.compile("^\\s*```.*$");
	private static final Pattern SENTENCE_SPLIT = Pattern.compile("(?<=[.!?])\\s+");
	private static final int MAX_SENTENCES_PER_SECTION = 4;
	private static final int MAX_ITEM_LENGTH = 90;
	private static final int MAX_ITEMS_PER_DRAFT = 6;

	private PinDraftBuilder() {
	}

	public static String stripMarkdown(String raw) {
		if (raw == null) {
			return "";
		}
		String text = raw.replace("\r\n", "\n").replace('\r', '\n');
		StringBuilder out = new StringBuilder();
		for (String line : text.split("\n", -1)) {
			String t = line.trim();
			if (t.isEmpty() || FENCE.matcher(line).matches() || TABLE_SEP.matcher(line).matches()
					|| TABLE_ROW.matcher(line).matches()) {
				continue;
			}
			Matcher h = HEADING.matcher(line);
			if (h.matches()) {
				out.append(cleanInline(h.group(1))).append('\n');
				continue;
			}
			String s = cleanInline(line);
			if (!s.isEmpty()) {
				out.append(s).append('\n');
			}
		}
		return out.toString().trim();
	}

	public static String cleanTitle(String raw) {
		if (raw == null) {
			return "";
		}
		return stripMarkdown(raw).replaceAll("\\s+", " ").trim();
	}

	static String cleanInline(String raw) {
		if (raw == null) {
			return "";
		}
		String s = IMAGE.matcher(raw).replaceAll("");
		s = LINK.matcher(s).replaceAll("$1");
		s = s.replaceAll("^\\s*(?:[-*+]\\s+|\\[\\s*[ xX]\\]\\s+|\\d{1,2}[.)]\\s+|\\(\\d{1,2}\\)\\s+|>\\s*)", "");
		s = s.replaceAll("(?s)```.*?```", " ").replaceAll("`([^`]*)`", "$1")
				.replaceAll("\\*\\*([^*]+)\\*\\*", "$1").replaceAll("__([^_]+)__", "$1")
				.replaceAll("\\*([^*]+)\\*", "$1").replaceAll("_([^_]+)_", "$1")
				.replaceAll("~~([^~]+)~~", "$1").replaceAll("\\s+", " ").trim();
		return s;
	}

	public static String firstSentence(String plain) {
		List<String> found = extractSentences(plain);
		return found.isEmpty() ? null : found.get(0);
	}

	static List<String> extractSentences(String plain) {
		List<String> out = new ArrayList<>();
		if (plain == null || plain.isBlank()) {
			return out;
		}
		String t = plain.replaceAll("\\s+", " ").trim();
		for (String part : SENTENCE_SPLIT.split(t)) {
			String s = part.trim();
			if (s.length() < 40 || s.length() > 220) {
				continue;
			}
			char last = s.charAt(s.length() - 1);
			if (last != '.' && last != '!' && last != '?') {
				continue;
			}
			if (s.contains("utm")) {
				continue;
			}
			out.add(s);
		}
		return out;
	}

	/** One paragraph of a section: prose, a numbered list, or a bullet/checklist list. */
	private record Paragraph(String kind, String text, List<String> items, List<Integer> numbers) {
	}

	static List<Paragraph> parseParagraphs(String markdown) {
		List<Paragraph> out = new ArrayList<>();
		if (markdown == null || markdown.isBlank()) {
			return out;
		}
		String normalized = markdown.replace("\r\n", "\n").replace('\r', '\n');
		String[] lines = normalized.split("\n", -1);
		StringBuilder prose = new StringBuilder();
		List<String> numbered = new ArrayList<>();
		List<Integer> numbers = new ArrayList<>();
		List<String> bullets = new ArrayList<>();
		boolean inFence = false;
		for (String rawLine : lines) {
			String line = rawLine.trim();
			if (FENCE.matcher(line).matches()) {
				inFence = !inFence;
				flushParagraphs(out, prose, numbered, numbers, bullets);
				continue;
			}
			if (inFence) {
				continue;
			}
			if (line.isEmpty() || TABLE_SEP.matcher(line).matches() || TABLE_ROW.matcher(line).matches()) {
				flushParagraphs(out, prose, numbered, numbers, bullets);
				continue;
			}
			Matcher num = NUMBERED.matcher(line);
			if (num.matches()) {
				if (!bullets.isEmpty() || prose.length() > 0) {
					flushParagraphs(out, prose, numbered, numbers, bullets);
				}
				int numberValue = Integer.parseInt(num.group(1));
				String item = cleanInline(num.group(2));
				numbered.add(item);
				numbers.add(numberValue);
				continue;
			}
			Matcher bul = BULLET.matcher(line);
			if (bul.matches()) {
				if (!numbered.isEmpty() || prose.length() > 0) {
					flushParagraphs(out, prose, numbered, numbers, bullets);
				}
				String item = cleanInline(bul.group(1));
				if (!item.isEmpty()) {
					bullets.add(item);
				}
				continue;
			}
			if (!numbered.isEmpty() || !bullets.isEmpty()) {
				flushParagraphs(out, prose, numbered, numbers, bullets);
			}
			if (HEADING.matcher(line).matches()) {
				if (prose.length() > 0) {
					flushParagraphs(out, prose, numbered, numbers, bullets);
				}
				continue;
			}
			String plain = cleanInline(line);
			if (!plain.isEmpty()) {
				if (prose.length() > 0) {
					prose.append(' ');
				}
				prose.append(plain);
			}
		}
		flushParagraphs(out, prose, numbered, numbers, bullets);
		return out;
	}

	private static void flushParagraphs(List<Paragraph> out, StringBuilder prose,
			List<String> numbered, List<Integer> numbers, List<String> bullets) {
		if (prose.length() > 0) {
			out.add(new Paragraph("prose", prose.toString().trim(), List.of(), List.of()));
			prose.setLength(0);
		}
		if (!numbered.isEmpty()) {
			out.add(new Paragraph("numbered", "", List.copyOf(numbered), List.copyOf(numbers)));
			numbered.clear();
			numbers.clear();
		}
		if (!bullets.isEmpty()) {
			out.add(new Paragraph("bullets", "", List.copyOf(bullets), List.of()));
			bullets.clear();
		}
	}

	public static List<String> extractListItems(String markdown, boolean numbered) {
		List<String> items = new ArrayList<>();
		for (Paragraph p : parseParagraphs(markdown)) {
			if (numbered && "numbered".equals(p.kind())) {
				items.addAll(p.items());
			}
			if (!numbered && "bullets".equals(p.kind())) {
				items.addAll(p.items());
			}
		}
		return items;
	}

	public static boolean isNumberedList(String markdown) {
		return !extractListItems(markdown, true).isEmpty();
	}

	public static boolean isBulletList(String markdown) {
		return !extractListItems(markdown, false).isEmpty();
	}

	static List<String> numberedRun(Paragraph p) {
		List<String> run = new ArrayList<>();
		int expected = 1;
		for (int i = 0; i < p.items().size(); i++) {
			int num = i < p.numbers().size() ? p.numbers().get(i) : -1;
			String item = p.items().get(i);
			if (num != expected) {
				break;
			}
			if (item.length() < 3 || item.length() > MAX_ITEM_LENGTH) {
				break;
			}
			run.add(item);
			expected++;
		}
		return run;
	}

	static List<String> checklistItems(Paragraph p) {
		List<String> out = new ArrayList<>();
		for (String item : p.items()) {
			if (item.length() >= 3 && item.length() <= MAX_ITEM_LENGTH) {
				out.add(item);
			}
		}
		return out;
	}

	public static List<Draft> build(String productTitle, List<RelaySection> sections,
			List<ExtractedPage> pages, int coverCount, int count, String coverHeadline) {
		String title = cleanTitle(productTitle);
		if (title.isBlank()) {
			title = "Digital Guide";
		}
		List<RelaySection> safe = sections != null ? sections : List.of();
		List<ExtractedPage> safePages = pages != null ? pages : List.of();
		List<Draft> pool = new ArrayList<>();
		for (RelaySection s : safe) {
			if (s == null || s.getText() == null || s.getText().isBlank()) {
				continue;
			}
			String st = cleanTitle(s.getTitle());
			if (st.isBlank()) {
				continue;
			}
			int sectionSentences = 0;
			int listIndex = 0;
			for (Paragraph p : parseParagraphs(s.getText())) {
				if ("numbered".equals(p.kind())) {
					List<String> run = numberedRun(p);
					if (run.size() >= 3) {
						List<String> items = List.copyOf(run.subList(0, Math.min(MAX_ITEMS_PER_DRAFT, run.size())));
						pool.add(new Draft(Style.STEPS, "Step by step", st, st, title, "",
								items, caption(st, items.get(0), title),
								"steps:" + st + ":" + listIndex + "|" + items.get(0), -1, -1, 0));
						listIndex++;
					}
				} else if ("bullets".equals(p.kind())) {
					List<String> items = checklistItems(p);
					if (items.size() >= 3) {
						List<String> trimmed = List.copyOf(items.subList(0, Math.min(MAX_ITEMS_PER_DRAFT, items.size())));
						pool.add(new Draft(Style.STEPS, "Checklist", st, st, title, "",
								trimmed, caption(st, trimmed.get(0), title),
								"checklist:" + st + ":" + listIndex + "|" + trimmed.get(0), -1, -1, 0));
						listIndex++;
					}
				} else if ("prose".equals(p.kind()) && sectionSentences < MAX_SENTENCES_PER_SECTION) {
					List<String> sentences = extractSentences(p.text());
					for (String sentence : sentences) {
						if (sectionSentences >= MAX_SENTENCES_PER_SECTION) {
							break;
						}
						pool.add(new Draft(Style.IDEA, "Key idea", st, st, title, sentence, List.of(),
								caption(st, sentence, title), "idea:" + st + "|" + sentence, -1, -1, 0));
						sectionSentences++;
					}
				}
			}
		}
		for (int idx : spreadPageIndices(safePages.size())) {
			ExtractedPage ep = safePages.get(idx);
			if (ep == null || ep.page() == null) {
				continue;
			}
			String st = cleanTitle(ep.sectionTitle());
			if (st.isBlank()) {
				continue;
			}
			String body = firstSentenceForSection(safe, st);
			pool.add(new Draft(Style.PAGE, "Inside the guide", st, st, title, body, List.of(),
					caption(st, body, title), "page:" + idx + ":" + st, idx, -1, 0));
		}
		if (coverCount > 0) {
			String headline = cleanTitle(coverHeadline);
			String body = !headline.isBlank() ? headline : firstSentenceForSection(safe, null);
			for (int c = 0; c < coverCount; c++) {
				pool.add(new Draft(Style.COVER, "", title, title, title, body, List.of(),
						caption(title, body, title), "cover:" + c + ":" + title, -1, c, 0));
			}
		}
		if (pool.isEmpty()) {
			pool.add(new Draft(Style.IDEA, "Key idea", title, title, title, "", List.of(),
					caption(title, "", title), "idea:fallback", -1, -1, 0));
		}
		List<Draft> ordered = new ArrayList<>();
		Set<String> used = new HashSet<>();
		Map<String, Integer> seenCounts = new HashMap<>();
		Style[] first = { Style.COVER, Style.PAGE, Style.STEPS, Style.IDEA, Style.PAGE, Style.STEPS };
		for (Style want : first) {
			if (ordered.size() >= count) {
				break;
			}
			Draft d = firstUnused(pool, want, used);
			if (d != null) {
				ordered.add(d);
				used.add(d.contentKey());
				seenCounts.put(d.contentKey(), 1);
			}
		}
		Style[] cycle = { Style.PAGE, Style.IDEA, Style.STEPS, Style.COVER };
		int guard = 0;
		while (ordered.size() < count && guard++ < count * 4 + 20) {
			boolean progressed = false;
			for (Style want : cycle) {
				if (ordered.size() >= count) {
					break;
				}
				Draft d = firstUnused(pool, want, used);
				if (d != null) {
					ordered.add(d);
					used.add(d.contentKey());
					seenCounts.put(d.contentKey(), 1);
					progressed = true;
				}
			}
			if (!progressed) {
				break;
			}
		}
		int distinctCount = ordered.size();
		int repeatCursor = 0;
		while (ordered.size() < count) {
			Draft base = distinctCount > 0
					? ordered.get(repeatCursor % distinctCount)
					: pool.get(repeatCursor % pool.size());
			repeatCursor++;
			int rep = seenCounts.getOrDefault(base.contentKey(), 0);
			seenCounts.put(base.contentKey(), rep + 1);
			ordered.add(base.withRepeat(rep));
		}
		return ordered.subList(0, Math.min(count, ordered.size()));
	}

	static List<Integer> spreadPageIndices(int total) {
		List<Integer> out = new ArrayList<>();
		if (total <= 0) {
			return out;
		}
		int take = Math.min(12, total);
		for (int i = 0; i < take; i++) {
			int idx = take == 1 ? 0 : Math.round((float) i * (total - 1) / (take - 1));
			if (!out.contains(idx)) {
				out.add(idx);
			}
		}
		return out;
	}

	static String firstSentenceForSection(List<RelaySection> sections, String sectionTitle) {
		for (RelaySection s : sections) {
			if (s == null || s.getText() == null) {
				continue;
			}
			if (sectionTitle != null && !sectionTitle.isBlank()
					&& !cleanTitle(s.getTitle()).equalsIgnoreCase(sectionTitle)) {
				continue;
			}
			for (Paragraph p : parseParagraphs(s.getText())) {
				if ("prose".equals(p.kind())) {
					List<String> sentences = extractSentences(p.text());
					if (!sentences.isEmpty()) {
						return sentences.get(0);
					}
				}
			}
		}
		return "";
	}

	private static Draft firstUnused(List<Draft> pool, Style want, Set<String> used) {
		for (Draft d : pool) {
			if (d.style() == want && !used.contains(d.contentKey())) {
				return d;
			}
		}
		return null;
	}

	static String caption(String sectionTitle, String excerpt, String productTitle) {
		String ex = excerpt == null ? "" : excerpt.replaceAll("\\s+", " ").trim();
		String from = "From " + productTitle + ".";
		from = from.replaceAll("\\.\\s*\\.+", ".");
		if (!ex.isBlank()) {
			ex = ensureSentenceEnding(ex);
		}
		String c = ex.isBlank() ? from : ex + " " + from;
		c = c.replaceAll("\\s+", " ").trim();
		c = c.replaceAll("\\.\\s*\\.+", ".").replaceAll("\\s+\\.", ".");
		if (c.length() > 340) {
			int budget = 340 - from.length() - 2;
			String head = ex;
			if (head.length() > budget) {
				int cut = head.lastIndexOf(' ', Math.max(0, budget));
				head = (cut > 0 ? head.substring(0, cut) : head.substring(0, Math.max(0, budget))).trim();
				head = head.replaceAll("[,;:\\-]+$", "").trim();
				if (!head.isBlank()) {
					head = ensureSentenceEnding(head);
				}
			}
			c = head.isBlank() ? from : head + " " + from;
			c = c.replaceAll("\\.\\s*\\.+", ".").replaceAll("\\s+\\.", ".");
		}
		return c;
	}

	private static String ensureSentenceEnding(String text) {
		String s = text.trim();
		if (s.isEmpty()) {
			return s;
		}
		char last = s.charAt(s.length() - 1);
		if (last == '.' || last == '!' || last == '?') {
			return s.replaceAll("\\.+$", ".");
		}
		return s + ".";
	}

	public static String clampTitle(String raw, int max) {
		String s = cleanTitle(raw);
		if (s.length() <= max) {
			return s;
		}
		int cut = s.lastIndexOf(' ', max - 1);
		return (cut > 0 ? s.substring(0, cut) : s.substring(0, max - 1)).trim() + "…";
	}
}
