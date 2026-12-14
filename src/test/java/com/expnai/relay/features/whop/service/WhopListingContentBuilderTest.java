package com.expnai.relay.features.whop.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

import com.expnai.relay.common.exception.BusinessRuleException;

class WhopListingContentBuilderTest {

	private static final String DELIVERY_URL =
			"https://api.example.com/api/public/deliveries/0123456789abcdef0123456789abcdef0123456789abcdef";

	@Test
	void withAccessFooterAppendsFooterToDescription() {
		String result = WhopListingContentBuilder.withAccessFooter("Fix your home Wi-Fi fast.", DELIVERY_URL);

		assertTrue(result.startsWith("Fix your home Wi-Fi fast."));
		assertTrue(result.contains(WhopListingContentBuilder.ACCESS_FOOTER_MARKER));
		assertTrue(result.contains("Already bought? Get your files anytime: " + DELIVERY_URL));
		assertTrue(result.contains("(Sign in with the same Whop account you used to buy.)"));
		assertTrue(result.length() <= WhopListingContentBuilder.WHOP_DESCRIPTION_LIMIT);
	}

	@Test
	void withAccessFooterIsIdempotentWhenAppliedTwice() {
		String once = WhopListingContentBuilder.withAccessFooter("A practical Wi-Fi guide.", DELIVERY_URL);
		String twice = WhopListingContentBuilder.withAccessFooter(once, DELIVERY_URL);

		assertEquals(once, twice);
		assertEquals(
				once.indexOf(WhopListingContentBuilder.ACCESS_FOOTER_MARKER),
				twice.lastIndexOf(WhopListingContentBuilder.ACCESS_FOOTER_MARKER));
	}

	@Test
	void withAccessFooterReplacesOldFooterWithNewUrl() {
		String oldUrl = "https://old.example.com/api/public/deliveries/oldtoken";
		String withOld = WhopListingContentBuilder.withAccessFooter("Guide description.", oldUrl);
		String withNew = WhopListingContentBuilder.withAccessFooter(withOld, DELIVERY_URL);

		assertFalse(withNew.contains(oldUrl));
		assertTrue(withNew.contains(DELIVERY_URL));
		assertTrue(withNew.startsWith("Guide description."));
		assertEquals(
				withNew.indexOf(WhopListingContentBuilder.ACCESS_FOOTER_MARKER),
				withNew.lastIndexOf(WhopListingContentBuilder.ACCESS_FOOTER_MARKER));
	}

	@Test
	void withAccessFooterShortensLongBodyAtWordBoundaryWhileKeepingFooterIntact() {
		String longBody = "Practical networking steps for reliable home Wi-Fi coverage. ".repeat(30).trim();
		assertTrue(longBody.length() > WhopListingContentBuilder.WHOP_DESCRIPTION_LIMIT);

		String result = WhopListingContentBuilder.withAccessFooter(longBody, DELIVERY_URL);
		String expectedFooter = WhopListingContentBuilder.accessFooter(DELIVERY_URL);

		assertTrue(result.length() <= WhopListingContentBuilder.WHOP_DESCRIPTION_LIMIT);
		assertTrue(result.endsWith(expectedFooter));
		String bodyPart = result.substring(0, result.length() - expectedFooter.length());
		assertTrue(bodyPart.endsWith("…"));
	}

	@Test
	void withAccessFooterLeavesDescriptionUnchangedWhenUrlBlankOrNull() {
		String raw = "  Keep me exactly as-is.  ";
		assertEquals(raw, WhopListingContentBuilder.withAccessFooter(raw, null));
		assertEquals(raw, WhopListingContentBuilder.withAccessFooter(raw, ""));
		assertEquals(raw, WhopListingContentBuilder.withAccessFooter(raw, "   "));
	}

	@Test
	void validationAndMaxIntroLengthReserveRoomForAccessFooter() {
		List<String> sections = List.of("1. Setup", "2. Tuning");
		int maxWithoutUrl = WhopListingContentBuilder.maxIntroLengthForSections(sections);
		int maxWithUrl = WhopListingContentBuilder.maxIntroLengthForSections(sections, DELIVERY_URL);

		assertTrue(maxWithoutUrl < WhopListingContentBuilder.WHOP_DESCRIPTION_LIMIT - 100);
		assertTrue(maxWithUrl < WhopListingContentBuilder.WHOP_DESCRIPTION_LIMIT - 150);

		String exactBody = "A".repeat(maxWithUrl);
		String built = WhopListingContentBuilder.validateAndBuildWhopDescription(exactBody, sections, DELIVERY_URL);
		String withFooter = WhopListingContentBuilder.withAccessFooter(built, DELIVERY_URL);
		assertTrue(withFooter.length() <= WhopListingContentBuilder.WHOP_DESCRIPTION_LIMIT);
		assertTrue(withFooter.contains(exactBody));

		String tooLong = "A".repeat(maxWithUrl + 1);
		BusinessRuleException ex = assertThrows(
				BusinessRuleException.class,
				() -> WhopListingContentBuilder.validateAndBuildWhopDescription(tooLong, sections, DELIVERY_URL));
		assertTrue(ex.getMessage().contains(String.valueOf(maxWithUrl)));
		assertTrue(ex.getMessage().contains("1500"));
	}
}
