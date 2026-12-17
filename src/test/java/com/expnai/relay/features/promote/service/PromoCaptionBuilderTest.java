package com.expnai.relay.features.promote.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashSet;
import java.util.Set;

import org.junit.jupiter.api.Test;

class PromoCaptionBuilderTest {

	@Test
	void titlesAreAlwaysAtMost90CharsAcrossAllTenTemplates() {
		String shortTitle = "Calm Walk Guide";
		String veryLongTitle = "The Complete Field Guide to Calm, Loose-Leash Neighborhood Walks for Reactive Rescue Dogs and Busy Owners";

		Set<String> shortVariants = new HashSet<>();
		for (int i = 0; i < 10; i++) {
			String t1 = PromoCaptionBuilder.title(shortTitle, i);
			assertFalse(t1.isBlank());
			assertTrue(t1.length() <= 90, "Variant " + i + " exceeded 90 chars: " + t1);
			assertTrue(t1.contains(shortTitle), "Variant " + i + " missing book title: " + t1);
			shortVariants.add(t1);

			String t2 = PromoCaptionBuilder.title(veryLongTitle, i);
			assertFalse(t2.isBlank());
			assertTrue(t2.length() <= 90, "Long variant " + i + " exceeded 90 chars (" + t2.length() + "): " + t2);
		}
		assertEquals(10, shortVariants.size(), "All 10 title templates should produce distinct hooks");
	}

	@Test
	void captionIncludesShortsHashtagOnlyForYouTubeAndKeepsTikTokWithin300Chars() {
		String ytLink = PromoLinkBuilder.shortUtmLink("https://whop.com/checkout/plan_123", "youtube", 2);
		String ttLink = PromoLinkBuilder.shortUtmLink("https://whop.com/checkout/plan_123?ref=abc", "tiktok", 2);

		assertEquals(
				"https://whop.com/checkout/plan_123?utm_source=youtube&utm_medium=shorts&utm_campaign=promote&utm_content=short-2",
				ytLink);
		assertEquals(
				"https://whop.com/checkout/plan_123?ref=abc&utm_source=tiktok&utm_medium=shorts&utm_campaign=promote&utm_content=short-2",
				ttLink);

		String ytCaption = PromoCaptionBuilder.caption("See 3 pages from Calm Walk Guide.", ytLink, "youtube");
		assertTrue(ytCaption.contains("See 3 pages from Calm Walk Guide."));
		assertTrue(ytCaption.contains("Get it here: " + ytLink));
		assertTrue(ytCaption.contains("#Shorts #ebook #digitalproduct"));

		String ttCaption = PromoCaptionBuilder.caption("See 3 pages from Calm Walk Guide.", ttLink, "tiktok");
		assertTrue(ttCaption.contains("See 3 pages from Calm Walk Guide."));
		assertTrue(ttCaption.contains("Get it here: " + ttLink));
		assertTrue(ttCaption.contains("#ebook #digitalproduct"));
		assertFalse(ttCaption.contains("#Shorts"), "TikTok caption must not contain #Shorts");
		assertTrue(ttCaption.length() <= 300);

		// Very long hook + link still stays <= 300 chars on TikTok
		String longHook = "A".repeat(320);
		String trimmedTt = PromoCaptionBuilder.caption(longHook, ttLink, "tiktok");
		assertTrue(trimmedTt.length() <= 300, "TikTok caption exceeded 300 chars: " + trimmedTt.length());
		assertTrue(trimmedTt.contains("Get it here: " + ttLink));
		assertTrue(trimmedTt.contains("#ebook #digitalproduct"));
	}

	@Test
	void captionOmitsLinkLineWhenNoCheckoutUrl() {
		assertNull(PromoLinkBuilder.shortUtmLink(null, "youtube", 1));
		assertNull(PromoLinkBuilder.shortUtmLink("   ", "tiktok", 1));

		String ytNoLink = PromoCaptionBuilder.caption("Quick look inside.", null, "youtube");
		assertFalse(ytNoLink.contains("Get it here:"));
		assertTrue(ytNoLink.contains("#Shorts #ebook #digitalproduct"));

		String ttNoLink = PromoCaptionBuilder.caption("Quick look inside.", "", "tiktok");
		assertFalse(ttNoLink.contains("Get it here:"));
		assertTrue(ttNoLink.contains("#ebook #digitalproduct"));
		assertFalse(ttNoLink.contains("#Shorts"));
	}
}
