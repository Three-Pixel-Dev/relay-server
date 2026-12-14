package com.expnai.relay.features.product.ingest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;

import com.expnai.relay.domain.entity.RelayPocket;
import com.expnai.relay.domain.entity.RelayProduct;
import com.expnai.relay.features.ai.BrandingLlmService.BrandPalette;
import com.expnai.relay.features.ai.BrandingLlmService.GeneratedBrand;
import com.expnai.relay.features.product.ingest.BrandingGenerationWorker.BrandingContext;

class BrandingGenerationWorkerTest {

	private static final Pattern HEX_CODE_PATTERN = Pattern.compile("#[0-9a-fA-F]{3,6}");

	private BrandingGenerationWorker createWorker() {
		return new BrandingGenerationWorker(
				null, null, null, null, null, null, null, null, null, null, null, null, null, null, null);
	}

	@Test
	void buildCoverPromptOmitsHexCodesPaletteRoleLabelsAndFontNames() {
		BrandingGenerationWorker worker = createWorker();

		RelayProduct product = new RelayProduct();
		product.setName("Field Guide to Focus");

		RelayPocket pocket = new RelayPocket();
		pocket.setNiche("Deep work systems");

		BrandPalette palette = new BrandPalette(
				"Signal Studio",
				List.of("#f3f5f2", "#0d1317", "#f04e23", "#e1e6df", "#5a666e"),
				"Playfair Display",
				"Inter");
		GeneratedBrand generated = new GeneratedBrand(
				"Field Guide to Focus",
				palette,
				List.of("Minimalist asymmetric layout with crisp geometric focal art."),
				0,
				"High contrast editorial pairing.");

		BrandingContext ctx = new BrandingContext(product, pocket, null, List.of());
		String prompt = worker.buildCoverPrompt(ctx, generated, 0);
		String lower = prompt.toLowerCase(Locale.ROOT);

		assertFalse(HEX_CODE_PATTERN.matcher(prompt).find(), "Prompt must not contain hex codes: " + prompt);
		assertFalse(lower.contains("primary ink"), "Prompt must not contain 'primary ink'");
		assertFalse(lower.contains("soft tint"), "Prompt must not contain 'soft tint'");
		assertFalse(lower.contains("muted ink"), "Prompt must not contain 'muted ink'");
		assertFalse(lower.contains("page background"), "Prompt must not contain 'page background'");
		assertFalse(prompt.contains("Playfair Display"), "Prompt must not contain display font family name");
		assertFalse(prompt.contains("Inter"), "Prompt must not contain body font family name");

		assertTrue(prompt.contains("off-white"));
		assertTrue(prompt.contains("near-black"));
		assertTrue(prompt.contains("vivid red-orange"));
		assertTrue(prompt.contains("Never render colour codes, hex values, colour names, colour swatches, palette strips, legends, labels, font names, or any design-spec annotations anywhere on the cover. The only text on the cover is the title."));
	}

	@Test
	void buildCoverPromptMentionsAuthorBylineInNoSpecRuleWhenAuthorPresent() {
		BrandingGenerationWorker worker = createWorker();

		RelayProduct product = new RelayProduct();
		product.setAuthorName("Alex Rivera");

		BrandPalette palette = new BrandPalette(
				"Calm Studio",
				List.of("#f7f6f2", "#1f2a44", "#3b7a6e", "#cfe0d8", "#6b7280"),
				"Merriweather",
				"Open Sans");
		GeneratedBrand generated = new GeneratedBrand(
				"Quiet Systems",
				palette,
				List.of("Clean editorial cover with abstract botanical lines."),
				0,
				"Balanced palette.");

		BrandingContext ctx = new BrandingContext(product, null, null, List.of());
		String prompt = worker.buildCoverPrompt(ctx, generated, 0);

		assertFalse(HEX_CODE_PATTERN.matcher(prompt).find());
		assertFalse(prompt.contains("Merriweather"));
		assertFalse(prompt.contains("Open Sans"));
		assertTrue(prompt.contains("The only text on the cover is the title and author byline."));
	}

	@Test
	void describeFontStyleMapsKnownStylesAndFallsBackToModern() {
		assertEquals("serif", BrandingGenerationWorker.describeFontStyle("Merriweather"));
		assertEquals("serif", BrandingGenerationWorker.describeFontStyle("Playfair Display"));
		assertEquals("sans-serif", BrandingGenerationWorker.describeFontStyle("Open Sans"));
		assertEquals("sans-serif", BrandingGenerationWorker.describeFontStyle("Inter"));
		assertEquals("sans-serif", BrandingGenerationWorker.describeFontStyle("Sora"));
		assertEquals("slab", BrandingGenerationWorker.describeFontStyle("Roboto Slab"));
		assertEquals("monospace", BrandingGenerationWorker.describeFontStyle("JetBrains Mono"));
		assertEquals("script", BrandingGenerationWorker.describeFontStyle("Pacifico Script"));
		assertEquals("modern", BrandingGenerationWorker.describeFontStyle("Unknown Display"));
		assertEquals("modern", BrandingGenerationWorker.describeFontStyle(null));
	}
}
