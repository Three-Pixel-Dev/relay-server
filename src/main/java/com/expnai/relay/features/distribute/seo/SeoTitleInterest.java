package com.expnai.relay.features.distribute.seo;

import java.util.List;
import java.util.Map;

/** Which Marketplace search titles get a Google Trends score, and where it is kept. */
public final class SeoTitleInterest {

	/** Settings key: variant id to {title, score, direction, keyword, at, attemptAt, error}. */
	public static final String KEY = "titleInterest";

	private SeoTitleInterest() {
	}

	/** The variant's title once it has been live on the listing, otherwise null. */
	public static String liveTitle(Map<String, Object> settings, String id) {
		if (!(settings.get("titleVariants") instanceof List<?> variants)) {
			return null;
		}
		for (Object item : variants) {
			if (!(item instanceof Map<?, ?> variant) || !id.equalsIgnoreCase(String.valueOf(variant.get("id")))) {
				continue;
			}
			String title = variant.get("title") instanceof String text ? text.trim() : "";
			return !title.isEmpty() && hasGoneLive(settings, id, variant) ? title : null;
		}
		return null;
	}

	/** The stored entry for a variant, ignored when it was looked up for an earlier title. */
	public static Map<?, ?> stored(Map<String, Object> settings, String id, String title) {
		if (settings.get(KEY) instanceof Map<?, ?> all && all.get(id) instanceof Map<?, ?> entry
				&& title.equals(entry.get("title"))) {
			return entry;
		}
		return Map.of();
	}

	private static boolean hasGoneLive(Map<String, Object> settings, String id, Map<?, ?> variant) {
		if ("A".equals(id) || Boolean.parseBoolean(String.valueOf(variant.get("active")))) {
			return true;
		}
		Object phase = settings.get("abTest") instanceof Map<?, ?> ab ? ab.get("phase") : null;
		return "B".equals(phase) || "done".equals(phase);
	}
}
