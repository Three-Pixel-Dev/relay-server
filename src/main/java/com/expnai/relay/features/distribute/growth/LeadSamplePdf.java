package com.expnai.relay.features.distribute.growth;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDFont;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;

/** The free one-page sample: the opening of the product's first section. */
public final class LeadSamplePdf {

	private static final float MARGIN = 56;
	private static final float WIDTH = PDRectangle.A4.getWidth() - 2 * MARGIN;

	private LeadSamplePdf() {
	}

	public static byte[] render(String title, String author, String heading, String body) {
		try (PDDocument document = new PDDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
			PDPage page = new PDPage(PDRectangle.A4);
			document.addPage(page);
			PDFont regular = new PDType1Font(Standard14Fonts.FontName.HELVETICA);
			PDFont bold = new PDType1Font(Standard14Fonts.FontName.HELVETICA_BOLD);
			try (PDPageContentStream content = new PDPageContentStream(document, page)) {
				float y = PDRectangle.A4.getHeight() - MARGIN;
				y = write(content, bold, 22, printable(title, bold), y, 4);
				y = write(content, regular, 11, printable("Free sample by " + author, regular), y - 4, 2);
				y = write(content, bold, 15, printable(heading, bold), y - 18, 3);
				write(content, regular, 11.5f, printable(body, regular), y - 8, 34);
			}
			document.save(out);
			return out.toByteArray();
		}
		catch (IOException ex) {
			throw new IllegalStateException("Could not build the sample", ex);
		}
	}

	private static float write(PDPageContentStream content, PDFont font, float size, String text, float y,
			int maxLines) throws IOException {
		for (String line : wrap(text, font, size, maxLines)) {
			if (y < MARGIN) {
				break;
			}
			content.beginText();
			content.setFont(font, size);
			content.newLineAtOffset(MARGIN, y);
			content.showText(line);
			content.endText();
			y -= size * 1.5f;
		}
		return y;
	}

	private static List<String> wrap(String text, PDFont font, float size, int maxLines) throws IOException {
		List<String> lines = new ArrayList<>();
		StringBuilder line = new StringBuilder();
		for (String word : text.split(" ")) {
			String next = line.isEmpty() ? word : line + " " + word;
			if (!line.isEmpty() && font.getStringWidth(next) / 1000 * size > WIDTH) {
				lines.add(line.toString());
				if (lines.size() == maxLines) {
					return lines;
				}
				line = new StringBuilder(word);
			}
			else {
				line = new StringBuilder(next);
			}
		}
		if (!line.isEmpty()) {
			lines.add(line.toString());
		}
		return lines;
	}

	/** The built-in PDF fonts cover Latin text only; other characters are left out. */
	private static String printable(String text, PDFont font) {
		StringBuilder out = new StringBuilder();
		(text == null ? "" : text).replaceAll("\\s+", " ").codePoints().forEach(cp -> {
			String ch = new String(Character.toChars(cp));
			try {
				font.encode(ch);
				out.append(ch);
			}
			catch (IOException | IllegalArgumentException ex) {
				out.append(' ');
			}
		});
		return out.toString().trim();
	}
}
