package com.expnai.relay.features.distribute.affiliate;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A creator's page as the seller typed it.
 *
 * @param url null when no link was given
 * @param handle like the creator search writes it, "@name"; empty when the link does not name a creator
 */
record CreatorLink(String platform, String url, String handle) {

	private static final Pattern INSTAGRAM = Pattern.compile(
			"(?i)instagram\\.com/(?!(?:p|reel|reels|stories|explore|tv)(?:[/?#]|$))@?([\\w.]+)");
	private static final Pattern YOUTUBE = Pattern.compile(
			"(?i)youtube\\.com/(?:@|channel/|c/|user/)([^/?#\\s]+)");

	static CreatorLink of(String text) {
		String link = text == null ? "" : text.trim();
		if (link.isEmpty()) {
			return new CreatorLink("own", null, "");
		}
		String url = "https://" + link.replaceFirst("(?i)^https?://", "").replaceFirst("^/+", "");
		boolean instagram = link.toLowerCase(Locale.ROOT).contains("instagram.com");
		boolean youtube = !instagram && link.toLowerCase(Locale.ROOT).contains("youtu");
		Matcher name = (instagram ? INSTAGRAM : YOUTUBE).matcher(link);
		return new CreatorLink(instagram ? "instagram" : youtube ? "youtube" : "own", url,
				name.find() ? "@" + name.group(1) : "");
	}
}
