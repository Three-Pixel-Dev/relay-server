package com.expnai.relay.features.product.export;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;

import com.expnai.relay.domain.entity.RelayBrand;
import com.expnai.relay.features.ai.BrandingLlmService.BrandPalette;
import com.fasterxml.jackson.databind.ObjectMapper;

class ReadyExportWorkerTest {

	private static final Pattern HEX_CODE_PATTERN = Pattern.compile("#[0-9a-fA-F]{3,6}");

	private ReadyExportWorker createWorker() {
		return new ReadyExportWorker(
				null, null, null, null, null, null, null, null, null, null, null, null, null, null, null,
				new ObjectMapper());
	}

	@Test
	void buildPaletteHintUsesNaturalColorWordsWithoutHexOrPaletteName() {
		ReadyExportWorker worker = createWorker();
		RelayBrand brand = new RelayBrand();
		brand.setPaletteJson("""
				{"name":"Signal Studio","cols":["#f3f5f2","#0d1317","#f04e23","#e8ecef","#5a666e"],"display":"Playfair Display","body":"Inter"}
				""");

		String hint = worker.buildPaletteHint(brand);
		String lower = hint.toLowerCase(Locale.ROOT);

		assertFalse(HEX_CODE_PATTERN.matcher(hint).find(), "Hint must not contain hex codes: " + hint);
		assertFalse(hint.contains("Signal Studio"), "Hint must not contain palette name: " + hint);
		assertFalse(lower.contains("page "), "Hint must not contain role label 'page': " + hint);
		assertFalse(lower.contains("ink "), "Hint must not contain role label 'ink': " + hint);
		assertFalse(lower.contains("tint "), "Hint must not contain role label 'tint': " + hint);

		assertTrue(hint.contains("off-white"), "Expected off-white in hint: " + hint);
		assertTrue(hint.contains("near-black"), "Expected near-black in hint: " + hint);
		assertTrue(hint.contains("vivid red-orange"), "Expected vivid red-orange in hint: " + hint);
		assertTrue(hint.contains("charcoal"), "Expected charcoal in hint: " + hint);
	}

	@Test
	void buildPaletteHintFallsBackToHousePaletteWithoutHexWhenBrandIsNull() {
		ReadyExportWorker worker = createWorker();

		String hint = worker.buildPaletteHint(null);

		assertFalse(HEX_CODE_PATTERN.matcher(hint).find(), "Hint must not contain hex codes: " + hint);
		assertFalse(hint.contains("Editorial"), "Hint must not contain house palette name: " + hint);
		assertTrue(hint.contains("off-white"), "Expected describer word in house palette hint: " + hint);
		assertTrue(hint.contains("charcoal"), "Expected describer word in house palette hint: " + hint);
	}

	@Test
	void paletteHintForGuardsAgainstNullAndShortColorLists() {
		String nullPaletteHint = ReadyExportWorker.paletteHintFor(null);
		assertFalse(HEX_CODE_PATTERN.matcher(nullPaletteHint).find());
		assertTrue(nullPaletteHint.contains("neutral"));

		BrandPalette shortPalette = new BrandPalette("Short", List.of("#f04e23"), "Inter", "Inter");
		String shortHint = ReadyExportWorker.paletteHintFor(shortPalette);
		assertFalse(HEX_CODE_PATTERN.matcher(shortHint).find());
		assertFalse(shortHint.contains("Short"));
		assertTrue(shortHint.contains("vivid red-orange"));
		assertTrue(shortHint.contains("neutral"));
	}
}
