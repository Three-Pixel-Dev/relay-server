package com.expnai.relay.features.product.export;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

import com.expnai.relay.features.product.export.ManuscriptMarkdown.MdBlock;
import com.expnai.relay.features.product.export.ManuscriptMarkdown.ParagraphBlock;

class ManuscriptMarkdownSanitizeTest {

	private final ManuscriptMarkdown markdown = new ManuscriptMarkdown();

	@Test
	void stripsDollarBeforeUnderscoresAndNormalizesBoldLabel() {
		String raw = "Goal: $________\n**Step 1:**Write down your main habit.";
		String clean = ManuscriptMarkdown.sanitize(raw);
		assertFalse(clean.contains("$________"));
		assertTrue(clean.contains("Goal: ________"));
		assertTrue(clean.contains("**Step 1:** Write down your main habit."));
	}

	@Test
	void standaloneDollarBlankLineStaysParagraphNotHorizontalRule() {
		List<MdBlock> blocks = markdown.toPdfBlocks("$________");
		assertEquals(1, blocks.size());
		ParagraphBlock p = assertInstanceOf(ParagraphBlock.class, blocks.get(0));
		assertEquals("________", p.runs().get(0).text());
	}

	@Test
	void unwrapsBoxDrawingAndAsciiPlusDashDiagrams() {
		String boxFence = "```\n┌──────┐\n│ Step │\n└──────┘\n```";
		String cleanBox = ManuscriptMarkdown.sanitize(boxFence);
		assertFalse(cleanBox.contains("```"));
		assertFalse(cleanBox.contains("┌"));
		assertTrue(cleanBox.contains("Step"));

		String indentedAscii = "    +-------+\n    | Flow  |\n    +-------+";
		List<MdBlock> blocks = markdown.toPdfBlocks(indentedAscii);
		assertTrue(blocks.stream().noneMatch(b -> b instanceof ManuscriptMarkdown.CodeBlock));
		assertTrue(blocks.stream().anyMatch(b -> b instanceof ParagraphBlock));
	}

	@Test
	void stripInlineMarkdownRemovesFormattingForTitlesAndThumbnails() {
		assertEquals("Quick Start Guide", ManuscriptMarkdown.stripInlineMarkdown("## **Quick Start Guide**"));
		assertEquals("Goal: ________", ManuscriptMarkdown.stripInlineMarkdown("> Goal: $________"));
	}
}

