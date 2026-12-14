package com.expnai.relay.features.product.ingest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class ColorDescriberTest {

	@Test
	void describesReportedClientPaletteHexCodes() {
		assertTrue(ColorDescriber.describe("#f3f5f2").contains("off-white"));
		assertEquals("near-black", ColorDescriber.describe("#0d1317"));

		String accent = ColorDescriber.describe("#f04e23");
		assertTrue(accent.contains("red-orange") || accent.contains("orange"), "Expected red-orange/orange, got: " + accent);
		assertTrue(accent.contains("vivid"), "Expected vivid prefix, got: " + accent);

		String muted = ColorDescriber.describe("#5a666e");
		assertTrue(muted.contains("grey") || muted.contains("charcoal"), "Expected grey/charcoal, got: " + muted);
	}

	@Test
	void handlesWhiteLightnessSaturationAndHueModifiers() {
		assertEquals("white", ColorDescriber.describe("#ffffff"));
		assertEquals("white", ColorDescriber.describe("#fff"));
		assertEquals("near-black", ColorDescriber.describe("#000"));
		assertEquals("light grey", ColorDescriber.describe("#d8d8d8"));
		assertEquals("grey", ColorDescriber.describe("#808080"));
		assertEquals("pale green", ColorDescriber.describe("#e1e6df"));
		assertEquals("deep blue", ColorDescriber.describe("#1f2a44"));
		assertEquals("vivid blue", ColorDescriber.describe("#0055ff"));
	}

	@Test
	void returnsNeutralForInvalidInputs() {
		assertEquals("neutral", ColorDescriber.describe("bad"));
		assertEquals("neutral", ColorDescriber.describe(null));
		assertEquals("neutral", ColorDescriber.describe(""));
		assertEquals("neutral", ColorDescriber.describe("#12345"));
		assertEquals("neutral", ColorDescriber.describe("#gggggg"));
	}
}
