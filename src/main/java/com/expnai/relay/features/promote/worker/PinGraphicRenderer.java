package com.expnai.relay.features.promote.worker;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.GradientPaint;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.Stroke;
import java.awt.font.GlyphVector;
import java.awt.geom.Rectangle2D;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import javax.imageio.ImageIO;

import com.expnai.relay.features.ai.BrandingLlmService.BrandPalette;
import com.expnai.relay.features.promote.render.runtime.BrandVisualTheme;
import com.expnai.relay.features.promote.worker.PinDraftBuilder.Draft;
import com.expnai.relay.features.promote.worker.PinDraftBuilder.Style;

/** Draws 1000x1500 pin PNGs from brand palette + real page/cover images. */
public final class PinGraphicRenderer {

	public static final int WIDTH = 1000;
	public static final int HEIGHT = 1500;
	static final int LAYOUT_LIGHT = 0;
	static final int LAYOUT_ACCENT = 1;
	static final int LAYOUT_TINT = 2;
	static final int LAYOUT_DARK = 3;

	private static final int MARGIN = 64;
	private static final int CONTENT_W = WIDTH - 2 * MARGIN;
	private static final int FOOTER_LINE_Y = 1404;
	private static final int FOOTER_GAP = 24;
	private static final int CONTENT_BOTTOM = FOOTER_LINE_Y - 40;
	private static final double PAGE_CROP_RATIO = 0.57;

	record LayoutColors(
			int layout,
			Color bg,
			Color text,
			Color mutedText,
			Color accentShape,
			Color headerBg,
			Color headerText,
			Color headerPillBg,
			Color headerPillText,
			Color tagBg,
			Color tagText,
			Color cardBg,
			Color cardText,
			Color cardBorder,
			Color badgeBg,
			Color badgeText
	) {
	}

	record StepsLayout(
			int headerH,
			int titleSize,
			int titleLineH,
			int titleLines,
			int itemFontSize,
			int itemLineH,
			int badgeSize,
			int cardPadY,
			int cardGap,
			int itemsStartY,
			List<Integer> cardHeights,
			int drawnCount,
			int lastCardBottom
	) {
	}

	private PinGraphicRenderer() {
	}

	public static byte[] render(Draft draft, BrandPalette palette, int variant,
			BufferedImage pageImage, BufferedImage coverImage) {
		BrandVisualTheme theme = BrandVisualTheme.fromPalette(palette);
		BufferedImage image = new BufferedImage(WIDTH, HEIGHT, BufferedImage.TYPE_INT_RGB);
		Graphics2D g = image.createGraphics();
		try {
			g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
			g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
			g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
			g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
			int layout = layoutFor(draft);
			LayoutColors colors = colorsFor(theme, layout);
			g.setColor(colors.bg());
			g.fillRect(0, 0, WIDTH, HEIGHT);
			switch (draft.style()) {
				case PAGE -> drawPage(g, draft, theme, pageImage, colors);
				case STEPS -> drawSteps(g, draft, colors);
				case COVER -> drawCover(g, draft, theme, coverImage, pageImage, colors);
				case IDEA -> drawIdea(g, draft, colors);
			}
			drawFooter(g, draft, colors);
		} finally {
			g.dispose();
		}
		try (ByteArrayOutputStream baos = new ByteArrayOutputStream()) {
			ImageIO.write(image, "png", baos);
			return baos.toByteArray();
		} catch (IOException ex) {
			return null;
		}
	}

	static int layoutFor(Draft draft) {
		int variation = Math.max(0, draft.repeat()) + draft.style().ordinal() + 2;
		return variation % 4;
	}

	static LayoutColors colorsFor(BrandVisualTheme theme, int layout) {
		int norm = Math.floorMod(layout, 4);
		Color bg = switch (norm) {
			case LAYOUT_ACCENT -> theme.accent();
			case LAYOUT_TINT -> theme.tint();
			case LAYOUT_DARK -> theme.ink();
			default -> theme.paperBg();
		};
		Color text = switch (norm) {
			case LAYOUT_ACCENT, LAYOUT_DARK -> readableOn(bg, theme.paperBg(), Color.WHITE, theme.ink(), Color.BLACK);
			default -> readableOn(bg, theme.ink(), Color.BLACK, theme.paperBg(), Color.WHITE);
		};
		Color mutedText = readableOn(bg, theme.muted(), blend(text, bg, 0.24), text);
		Color accentShape = norm == LAYOUT_ACCENT
				? distinctFrom(theme.paperBg(), bg, 1.6)
				: distinctFrom(theme.accent(), bg, 1.6);
		Color headerBg = norm == LAYOUT_ACCENT
				? distinctFrom(darkenOrLighten(bg, 0.24), bg, 1.35)
				: distinctFrom(theme.accent(), bg, 1.6);
		Color headerText = readableOn(headerBg, theme.paperBg(), Color.WHITE, theme.ink(), Color.BLACK);
		Color headerPillBg = distinctFrom(theme.paperBg(), headerBg, 1.6);
		Color headerPillText = readableOn(headerPillBg, theme.ink(), Color.BLACK, theme.paperBg(), Color.WHITE);
		Color tagBg = norm == LAYOUT_ACCENT
				? distinctFrom(theme.paperBg(), bg, 1.6)
				: distinctFrom(theme.accent(), bg, 1.6);
		Color tagText = readableOn(tagBg, Color.WHITE, theme.paperBg(), theme.ink(), Color.BLACK);
		Color cardBg = switch (norm) {
			case LAYOUT_LIGHT -> BrandVisualTheme.relativeLuminance(bg) < 0.96
					? Color.WHITE
					: distinctFrom(blend(bg, theme.tint(), 0.55), bg, 1.12);
			case LAYOUT_ACCENT -> distinctFrom(theme.paperBg(), bg, 1.6);
			case LAYOUT_TINT -> distinctFrom(theme.paperBg(), bg, 1.25);
			default -> distinctFrom(blend(bg, Color.WHITE, 0.11), bg, 1.22);
		};
		Color cardText = readableOn(cardBg, theme.ink(), Color.BLACK, theme.paperBg(), Color.WHITE);
		Color cardBorder = blend(cardBg, cardText, 0.14);
		Color badgeBg = distinctFrom(theme.accent(), cardBg, 1.8);
		Color badgeText = readableOn(badgeBg, Color.WHITE, theme.paperBg(), theme.ink(), Color.BLACK);
		return new LayoutColors(
				norm, bg, text, mutedText, accentShape,
				headerBg, headerText, headerPillBg, headerPillText,
				tagBg, tagText, cardBg, cardText, cardBorder,
				badgeBg, badgeText);
	}

	static Color readableTextColor(BrandVisualTheme theme, Color bgA, Color bgB) {
		return readableOnGradient(bgA, bgB, theme.textColor(), Color.WHITE, Color.BLACK, theme.ink(), theme.paperBg());
	}

	static Color readableOnGradient(Color bgTop, Color bgBottom, Color... candidates) {
		for (Color c : candidates) {
			if (c != null
					&& BrandVisualTheme.contrastRatio(c, bgTop) >= 4.5
					&& BrandVisualTheme.contrastRatio(c, bgBottom) >= 4.5) {
				return c;
			}
		}
		double whiteMin = Math.min(
				BrandVisualTheme.contrastRatio(Color.WHITE, bgTop),
				BrandVisualTheme.contrastRatio(Color.WHITE, bgBottom));
		double blackMin = Math.min(
				BrandVisualTheme.contrastRatio(Color.BLACK, bgTop),
				BrandVisualTheme.contrastRatio(Color.BLACK, bgBottom));
		return whiteMin >= blackMin ? Color.WHITE : Color.BLACK;
	}

	static Color readableOn(Color bg, Color preferred, Color fallback) {
		return readableOn(bg, new Color[] { preferred, fallback });
	}

	static Color readableOn(Color bg, Color... candidates) {
		for (Color c : candidates) {
			if (c != null && BrandVisualTheme.contrastRatio(c, bg) >= 4.5) {
				return c;
			}
		}
		return BrandVisualTheme.contrastRatio(Color.WHITE, bg) >= BrandVisualTheme.contrastRatio(Color.BLACK, bg)
				? Color.WHITE : Color.BLACK;
	}

	static Color distinctFrom(Color candidate, Color bg, double minRatio) {
		Color base = candidate != null ? candidate : Color.GRAY;
		if (BrandVisualTheme.contrastRatio(base, bg) >= minRatio) {
			return base;
		}
		Color target = BrandVisualTheme.relativeLuminance(bg) > 0.35 ? Color.BLACK : Color.WHITE;
		for (int step = 1; step <= 12; step++) {
			Color mixed = blend(base, target, step * 0.08);
			if (BrandVisualTheme.contrastRatio(mixed, bg) >= minRatio) {
				return mixed;
			}
		}
		return target;
	}

	private static Color darkenOrLighten(Color c, double amount) {
		Color target = BrandVisualTheme.relativeLuminance(c) > 0.25 ? Color.BLACK : Color.WHITE;
		return blend(c, target, amount);
	}

	private static void paintTopAccentBar(Graphics2D g, LayoutColors colors) {
		if (colors.layout() == LAYOUT_TINT || colors.layout() == LAYOUT_DARK) {
			g.setColor(colors.accentShape());
			g.fillRect(0, 0, WIDTH, 14);
		}
	}

	private static void drawPill(Graphics2D g, String text, int x, int y, int height,
			Font font, Color bg, Color fg) {
		if (text == null || text.isBlank()) {
			return;
		}
		g.setFont(font);
		FontMetrics fm = g.getFontMetrics();
		int padX = 24;
		int w = Math.min(CONTENT_W, fm.stringWidth(text) + padX * 2);
		g.setColor(bg);
		g.fillRoundRect(x, y, w, height, height, height);
		g.setColor(fg);
		int baseline = y + (height + fm.getAscent() - fm.getDescent()) / 2;
		g.drawString(text, x + padX, baseline);
	}

	private static void drawSoftShadow(Graphics2D g, int x, int y, int w, int h, int radius, boolean darkBg) {
		int a1 = darkBg ? 48 : 16;
		int a2 = darkBg ? 28 : 10;
		g.setColor(new Color(0, 0, 0, a2));
		g.fillRoundRect(x, y + 11, w, h, radius, radius);
		g.setColor(new Color(0, 0, 0, a1));
		g.fillRoundRect(x, y + 5, w, h, radius, radius);
	}

	private static void drawPage(Graphics2D g, Draft d, BrandVisualTheme theme,
			BufferedImage page, LayoutColors colors) {
		if (colors.layout() == LAYOUT_LIGHT) {
			g.setColor(colors.accentShape());
			g.fillRect(0, 0, WIDTH, 420);
		} else {
			paintTopAccentBar(g, colors);
		}
		int x = 52;
		int w = WIDTH - 104;
		int inset = 16;
		int maxDh = 780;
		int dw = w - 2 * inset;
		int srcW = page != null ? page.getWidth() : dw;
		int srcH = page != null ? Math.max(1, (int) Math.floor(page.getHeight() * PAGE_CROP_RATIO)) : 600;
		int dh = page != null ? (int) Math.round(dw * (double) srcH / srcW) : 600;
		if (page != null && dh > maxDh) {
			srcH = Math.max(1, (int) Math.floor(srcH * ((double) maxDh / dh)));
			dh = maxDh;
		}
		int cardH = dh + 2 * inset;
		int topBound = 62;
		int pillGap = 44;
		int pillH = 44;
		int titleGap = 24;
		int maxTitleH = Math.max(140, CONTENT_BOTTOM - topBound - cardH - pillGap - pillH - titleGap);
		int titleSize = fitFontSize(g, d.sectionTitle(), Font.SERIF, Font.BOLD, 72, 56, w, 3, 0, maxTitleH);
		Font titleFont = new Font(Font.SERIF, Font.BOLD, titleSize);
		int titleLineH = (int) Math.round(titleSize * 1.18);
		List<String> titleWrapped = wrapLines(g.getFontMetrics(titleFont), d.sectionTitle(), w);
		int maxTitleLines = 3;
		if (titleWrapped.size() > 3 || titleWrapped.size() * titleLineH > maxTitleH) {
			titleSize = fitFontSize(g, d.sectionTitle(), Font.SERIF, Font.BOLD, 54, 38, w, 4, 0, maxTitleH);
			titleFont = new Font(Font.SERIF, Font.BOLD, titleSize);
			titleLineH = (int) Math.round(titleSize * 1.18);
			titleWrapped = wrapLines(g.getFontMetrics(titleFont), d.sectionTitle(), w);
			maxTitleLines = 4;
		}
		int titleLines = Math.min(maxTitleLines, Math.max(1, titleWrapped.size()));
		int titleH = titleLines * titleLineH;

		boolean hasBody = d.body() != null && !d.body().isBlank();
		Font bodyFont = new Font(Font.SANS_SERIF, Font.PLAIN, 30);
		int bodyGap = 22;
		int bodyLineH = 42;
		int bodyH = 0;
		int remainingForBody = CONTENT_BOTTOM - topBound - (cardH + pillGap + pillH + titleGap + titleH);
		if (hasBody && remainingForBody >= bodyGap + bodyLineH + 16) {
			int bodyLines = Math.min(3, Math.max(1, wrapLines(g.getFontMetrics(bodyFont), d.body(), w).size()));
			if (bodyGap + bodyLines * bodyLineH <= remainingForBody) {
				bodyH = bodyGap + bodyLines * bodyLineH;
			}
		}

		int totalH = cardH + pillGap + pillH + titleGap + titleH + bodyH;
		int availH = CONTENT_BOTTOM - topBound;
		int y = topBound + Math.max(0, (int) Math.round((availH - totalH) * 0.24));

		drawSoftShadow(g, x, y, w, cardH, 24, colors.layout() == LAYOUT_DARK);
		g.setColor(theme.paperBg());
		g.fillRoundRect(x, y, w, cardH, 24, 24);
		g.setColor(blend(theme.paperBg(), theme.ink(), 0.14));
		Stroke oldStroke = g.getStroke();
		g.setStroke(new BasicStroke(1.5f));
		g.drawRoundRect(x, y, w, cardH, 24, 24);
		g.setStroke(oldStroke);
		if (page != null) {
			drawCroppedPageWithFade(g, page, x + inset, y + inset, dw, dh, srcW, srcH, theme.paperBg(), 14);
		}

		int pillY = y + cardH + pillGap;
		String pillLabel = (d.label() != null && !d.label().isBlank() ? d.label() : "Inside the guide")
				.toUpperCase(Locale.ROOT);
		drawPill(g, pillLabel, x, pillY, pillH, new Font(Font.SANS_SERIF, Font.BOLD, 20),
				colors.tagBg(), colors.tagText());

		g.setColor(colors.text());
		g.setFont(titleFont);
		FontMetrics titleFm = g.getFontMetrics();
		int titleTopY = pillY + pillH + titleGap;
		drawWrapped(g, d.sectionTitle(), x, titleTopY + titleFm.getAscent(),
				w, titleLineH, maxTitleLines, CONTENT_BOTTOM);

		if (bodyH > 0) {
			g.setColor(colors.mutedText());
			g.setFont(bodyFont);
			FontMetrics bodyFm = g.getFontMetrics();
			int bodyTopY = titleTopY + titleH + bodyGap;
			drawWrapped(g, d.body(), x, bodyTopY + bodyFm.getAscent(),
					w, bodyLineH, 3, CONTENT_BOTTOM);
		}
	}

	private static void drawCroppedPageWithFade(Graphics2D g, BufferedImage page,
			int dx, int dy, int dw, int dh, int srcW, int srcH, Color paperBg, int cornerRadius) {
		Graphics2D cg = (Graphics2D) g.create();
		try {
			cg.setClip(new RoundRectangle2D.Float(dx, dy, dw, dh, cornerRadius, cornerRadius));
			cg.drawImage(page, dx, dy, dx + dw, dy + dh, 0, 0, srcW, srcH, null);
			int fadeH = Math.min(180, Math.max(70, (int) Math.round(dh * 0.30)));
			Color transparent = new Color(paperBg.getRed(), paperBg.getGreen(), paperBg.getBlue(), 0);
			cg.setPaint(new GradientPaint(dx, dy + dh - fadeH, transparent, dx, dy + dh, paperBg));
			cg.fillRect(dx, dy + dh - fadeH, dw, fadeH + 2);
		} finally {
			cg.dispose();
		}
	}

	static StepsLayout computeStepsLayout(Graphics2D g, Draft d) {
		List<String> items = d.items() != null ? d.items() : List.of();
		int count = items.size();
		int headerPadTop = 48;
		int pillH = 44;
		int pillToTitleGap = 20;
		int headerPadBottom = 38;
		int maxTitleH = count >= 6 ? 190 : 240;
		int titleSize = fitFontSize(g, d.sectionTitle(), Font.SERIF, Font.BOLD, 82, 60, CONTENT_W, 2, 0, maxTitleH);
		Font titleFont = new Font(Font.SERIF, Font.BOLD, titleSize);
		int titleLineH = (int) Math.round(titleSize * 1.15);
		List<String> titleWrapped = wrapLines(g.getFontMetrics(titleFont), d.sectionTitle(), CONTENT_W);
		int maxTitleLines = 2;
		if (titleWrapped.size() > 2 || titleWrapped.size() * titleLineH > maxTitleH) {
			titleSize = fitFontSize(g, d.sectionTitle(), Font.SERIF, Font.BOLD, 64, 44, CONTENT_W, 3, 0, maxTitleH);
			titleFont = new Font(Font.SERIF, Font.BOLD, titleSize);
			titleLineH = (int) Math.round(titleSize * 1.15);
			titleWrapped = wrapLines(g.getFontMetrics(titleFont), d.sectionTitle(), CONTENT_W);
			maxTitleLines = 3;
		}
		int titleLines = Math.min(maxTitleLines, Math.max(1, titleWrapped.size()));
		int titleH = titleLines * titleLineH;
		int headerH = headerPadTop + pillH + pillToTitleGap + titleH + headerPadBottom;

		int itemsTop = headerH + 34;
		int itemsAvailH = Math.max(200, CONTENT_BOTTOM - itemsTop);
		int badgeSize = switch (count) {
			case 0, 1, 2, 3 -> 94;
			case 4 -> 86;
			case 5 -> 78;
			default -> 72;
		};
		int startFontSize = switch (count) {
			case 0, 1, 2, 3 -> 50;
			case 4 -> 46;
			case 5 -> 42;
			default -> 38;
		};
		int padX = 28;
		int badgeGap = 26;
		int textMaxW = CONTENT_W - padX * 2 - badgeSize - badgeGap;
		int chosenFontSize = 26;
		int chosenLineH = 32;
		int chosenPadY = count >= 6 ? 14 : 20;
		int chosenGap = count >= 6 ? 14 : 20;
		List<Integer> chosenHeights = new ArrayList<>();
		boolean fitted = false;
		for (int fs = startFontSize; fs >= 26; fs -= 2) {
			int lineH = (int) Math.round(fs * 1.24);
			int minPadY = fs >= 36 ? (count >= 6 ? 14 : 20) : 12;
			int minGap = fs >= 36 ? (count >= 6 ? 14 : 20) : 12;
			Font itemFont = new Font(Font.SANS_SERIF, Font.PLAIN, fs);
			FontMetrics itemFm = g.getFontMetrics(itemFont);
			List<Integer> heights = measureCardHeights(itemFm, items, textMaxW, lineH, badgeSize, minPadY);
			int total = totalStackHeight(heights, minGap);
			chosenFontSize = fs;
			chosenLineH = lineH;
			chosenPadY = minPadY;
			chosenGap = minGap;
			chosenHeights = heights;
			if (total <= itemsAvailH) {
				fitted = true;
				break;
			}
		}
		if (!fitted && count > 0) {
			chosenPadY = 8;
			chosenGap = 10;
			badgeSize = Math.min(badgeSize, 64);
			textMaxW = CONTENT_W - padX * 2 - badgeSize - badgeGap;
			Font itemFont = new Font(Font.SANS_SERIF, Font.PLAIN, chosenFontSize);
			FontMetrics itemFm = g.getFontMetrics(itemFont);
			chosenHeights = measureCardHeights(itemFm, items, textMaxW, chosenLineH, badgeSize, chosenPadY);
		}

		// Expand card padding and gaps cleanly so 3..6 items fill 80-90% of the vertical space
		int totalH = totalStackHeight(chosenHeights, chosenGap);
		if (count > 0 && totalH < itemsAvailH) {
			int slack = itemsAvailH - totalH;
			int gapSlots = Math.max(0, count - 1);
			if (gapSlots > 0) {
				int maxGap = count <= 3 ? 38 : (count == 4 ? 32 : 24);
				int addPerGap = Math.min(maxGap - chosenGap, (int) Math.round((slack * 0.25) / gapSlots));
				if (addPerGap > 0) {
					chosenGap += addPerGap;
					slack -= addPerGap * gapSlots;
				}
			}
			int maxExtraPerCard = count <= 3 ? 110 : (count == 4 ? 72 : 44);
			int extraPerCard = Math.min(maxExtraPerCard, (int) Math.round((slack * 0.85) / count));
			if (extraPerCard > 0) {
				chosenPadY += extraPerCard / 2;
				List<Integer> expanded = new ArrayList<>(chosenHeights.size());
				for (int h : chosenHeights) {
					expanded.add(h + extraPerCard);
				}
				chosenHeights = expanded;
			}
			totalH = totalStackHeight(chosenHeights, chosenGap);
		}

		int itemsStartY = itemsTop + Math.max(0, (itemsAvailH - totalH) / 2);
		int curY = itemsStartY;
		int drawnCount = 0;
		int lastCardBottom = itemsStartY;
		for (int i = 0; i < chosenHeights.size(); i++) {
			int cardH = chosenHeights.get(i);
			if (curY + cardH > CONTENT_BOTTOM + 6 && drawnCount > 0) {
				break;
			}
			drawnCount++;
			lastCardBottom = curY + cardH;
			curY += cardH + chosenGap;
		}
		return new StepsLayout(
				headerH, titleSize, titleLineH, titleLines,
				chosenFontSize, chosenLineH, badgeSize, chosenPadY, chosenGap,
				itemsStartY, chosenHeights, drawnCount, lastCardBottom);
	}

	private static List<Integer> measureCardHeights(FontMetrics fm, List<String> items,
			int textMaxW, int lineH, int badgeSize, int padY) {
		List<Integer> out = new ArrayList<>(items.size());
		for (String item : items) {
			List<String> lines = wrapLines(fm, item, textMaxW);
			int lineCount = Math.min(4, Math.max(1, lines.size()));
			int textH = lineCount * lineH;
			int innerH = Math.max(badgeSize, textH);
			out.add(innerH + padY * 2);
		}
		return out;
	}

	private static int totalStackHeight(List<Integer> heights, int gap) {
		if (heights.isEmpty()) {
			return 0;
		}
		int sum = 0;
		for (int i = 0; i < heights.size(); i++) {
			sum += heights.get(i);
			if (i < heights.size() - 1) {
				sum += gap;
			}
		}
		return sum;
	}

	private static void drawSteps(Graphics2D g, Draft d, LayoutColors colors) {
		StepsLayout sl = computeStepsLayout(g, d);

		// Header band
		g.setColor(colors.headerBg());
		g.fillRect(0, 0, WIDTH, sl.headerH());
		String labelText = (d.label() != null && !d.label().isBlank() ? d.label() : "Step by step")
				.toUpperCase(Locale.ROOT);
		drawPill(g, labelText, MARGIN, 48, 44, new Font(Font.SANS_SERIF, Font.BOLD, 20),
				colors.headerPillBg(), colors.headerPillText());

		Font titleFont = new Font(Font.SERIF, Font.BOLD, sl.titleSize());
		g.setFont(titleFont);
		g.setColor(colors.headerText());
		FontMetrics titleFm = g.getFontMetrics();
		int titleTopY = 48 + 44 + 20;
		drawWrapped(g, d.sectionTitle(), MARGIN, titleTopY + titleFm.getAscent(),
				CONTENT_W, sl.titleLineH(), sl.titleLines(), sl.headerH() - 16);

		List<String> items = d.items() != null ? d.items() : List.of();
		int count = Math.min(items.size(), sl.drawnCount());
		if (count == 0) {
			return;
		}

		boolean checklist = "Checklist".equalsIgnoreCase(d.label());
		int padX = 28;
		int badgeGap = 26;
		int badgeX = MARGIN + padX;
		int textX = badgeX + sl.badgeSize() + badgeGap;
		int textMaxW = CONTENT_W - padX * 2 - sl.badgeSize() - badgeGap;

		int[] cardYs = new int[count];
		int[] badgeCenterYs = new int[count];
		int curY = sl.itemsStartY();
		for (int i = 0; i < count; i++) {
			int cardH = sl.cardHeights().get(i);
			cardYs[i] = curY;
			badgeCenterYs[i] = curY + cardH / 2;
			curY += cardH + sl.cardGap();
		}

		// Draw item cards
		Stroke oldStroke = g.getStroke();
		for (int i = 0; i < count; i++) {
			int cardY = cardYs[i];
			int cardH = sl.cardHeights().get(i);
			drawSoftShadow(g, MARGIN, cardY, CONTENT_W, cardH, 24, colors.layout() == LAYOUT_DARK);
			g.setColor(colors.cardBg());
			g.fillRoundRect(MARGIN, cardY, CONTENT_W, cardH, 24, 24);
			g.setColor(colors.cardBorder());
			g.setStroke(new BasicStroke(1.5f));
			g.drawRoundRect(MARGIN, cardY, CONTENT_W, cardH, 24, 24);
		}
		g.setStroke(oldStroke);

		// Connecting line behind numbered circles
		if (!checklist && count >= 2) {
			int lineX = badgeX + sl.badgeSize() / 2;
			Stroke prev = g.getStroke();
			try {
				g.setColor(blend(colors.badgeBg(), colors.bg(), 0.35));
				g.setStroke(new BasicStroke(5f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
				g.drawLine(lineX, badgeCenterYs[0], lineX, badgeCenterYs[count - 1]);
			} finally {
				g.setStroke(prev);
			}
		}

		// Draw badges and text
		Font itemFont = new Font(Font.SANS_SERIF, Font.PLAIN, sl.itemFontSize());
		FontMetrics itemFm = g.getFontMetrics(itemFont);
		Font numFont = new Font(Font.SANS_SERIF, Font.BOLD, Math.max(28, (int) Math.round(sl.badgeSize() * 0.46)));
		for (int i = 0; i < count; i++) {
			int cardY = cardYs[i];
			int cardH = sl.cardHeights().get(i);
			int badgeY = badgeCenterYs[i] - sl.badgeSize() / 2;
			if (checklist) {
				drawCheckboxBadge(g, badgeX, badgeY, sl.badgeSize(), colors.badgeBg(), colors.badgeText());
			} else {
				g.setColor(colors.badgeBg());
				g.fillOval(badgeX, badgeY, sl.badgeSize(), sl.badgeSize());
				g.setColor(colors.badgeText());
				g.setFont(numFont);
				FontMetrics numFm = g.getFontMetrics();
				String numStr = String.valueOf(i + 1);
				int numW = numFm.stringWidth(numStr);
				int baseline = badgeY + (sl.badgeSize() + numFm.getAscent() - numFm.getDescent()) / 2;
				g.drawString(numStr, badgeX + (sl.badgeSize() - numW) / 2, baseline);
			}
			List<String> lines = wrapLines(itemFm, items.get(i), textMaxW);
			int lineCount = Math.min(4, Math.max(1, lines.size()));
			int textBlockH = (lineCount - 1) * sl.itemLineH() + itemFm.getAscent() + itemFm.getDescent();
			int textTopY = cardY + (cardH - textBlockH) / 2;
			g.setColor(colors.cardText());
			g.setFont(itemFont);
			drawWrapped(g, items.get(i), textX, textTopY + itemFm.getAscent(),
					textMaxW, sl.itemLineH(), 4, cardY + cardH);
		}
	}

	private static void drawCheckboxBadge(Graphics2D g, int x, int y, int size, Color bg, Color tickColor) {
		Stroke old = g.getStroke();
		try {
			g.setColor(bg);
			g.fillRoundRect(x, y, size, size, 18, 18);
			g.setColor(tickColor);
			g.setStroke(new BasicStroke(Math.max(5f, size * 0.085f), BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
			int x1 = x + (int) Math.round(size * 0.25);
			int y1 = y + (int) Math.round(size * 0.52);
			int x2 = x + (int) Math.round(size * 0.43);
			int y2 = y + (int) Math.round(size * 0.70);
			int x3 = x + (int) Math.round(size * 0.76);
			int y3 = y + (int) Math.round(size * 0.31);
			g.drawLine(x1, y1, x2, y2);
			g.drawLine(x2, y2, x3, y3);
		} finally {
			g.setStroke(old);
		}
	}

	private static void drawCover(Graphics2D g, Draft d, BrandVisualTheme theme,
			BufferedImage cover, BufferedImage page, LayoutColors colors) {
		if (colors.layout() == LAYOUT_LIGHT) {
			g.setColor(colors.accentShape());
			g.fillRect(0, 0, WIDTH, 500);
		} else {
			paintTopAccentBar(g, colors);
		}
		int targetW = 756;
		int maxH = 1134;
		int dw = targetW;
		int dh = maxH;
		if (cover != null) {
			dh = (int) Math.round(dw * (double) cover.getHeight() / cover.getWidth());
			if (dh > maxH) {
				dh = maxH;
				dw = (int) Math.round(dh * (double) cover.getWidth() / cover.getHeight());
			}
		}
		boolean coverOnLeft = colors.layout() % 2 == 0;
		int coverX = coverOnLeft ? 48 : WIDTH - 48 - dw;
		int coverY = 68;

		if (page != null) {
			int pageW = 620;
			int inset = 16;
			int pageDw = pageW - 2 * inset;
			int srcW = page.getWidth();
			int srcH = Math.max(1, (int) Math.floor(page.getHeight() * PAGE_CROP_RATIO));
			int pageDh = (int) Math.round(pageDw * (double) srcH / srcW);
			int maxPageDh = 680;
			if (pageDh > maxPageDh) {
				srcH = Math.max(1, (int) Math.floor(srcH * ((double) maxPageDh / pageDh)));
				pageDh = maxPageDh;
			}
			int pageH = pageDh + 2 * inset;
			int pageX = coverOnLeft ? WIDTH - 36 - pageW : 36;
			int pageY = coverY + 56;
			double angleDeg = coverOnLeft ? 6.5 : -6.5;
			Graphics2D pg = (Graphics2D) g.create();
			try {
				pg.rotate(Math.toRadians(angleDeg), pageX + pageW / 2.0, pageY + pageH / 2.0);
				drawSoftShadow(pg, pageX, pageY, pageW, pageH, 20, colors.layout() == LAYOUT_DARK);
				pg.setColor(theme.paperBg());
				pg.fillRoundRect(pageX, pageY, pageW, pageH, 20, 20);
				drawCroppedPageWithFade(pg, page, pageX + inset, pageY + inset,
						pageDw, pageDh, srcW, srcH, theme.paperBg(), 12);
			} finally {
				pg.dispose();
			}
		}

		drawSoftShadow(g, coverX, coverY, dw, dh, 20, colors.layout() == LAYOUT_DARK);
		if (cover != null) {
			Graphics2D cg = (Graphics2D) g.create();
			try {
				cg.setClip(new RoundRectangle2D.Float(coverX, coverY, dw, dh, 18, 18));
				cg.drawImage(cover, coverX, coverY, dw, dh, null);
			} finally {
				cg.dispose();
			}
		} else {
			g.setColor(theme.paperBg());
			g.fillRoundRect(coverX, coverY, dw, dh, 20, 20);
			g.setColor(readableOn(theme.paperBg(), theme.ink(), Color.BLACK));
			int fallbackSize = fitFontSize(g, d.title(), Font.SERIF, Font.BOLD, 64, 34, dw - 120, 4, coverY + 200, coverY + dh - 80);
			g.setFont(new Font(Font.SERIF, Font.BOLD, fallbackSize));
			drawWrapped(g, d.title(), coverX + 60, coverY + 220, dw - 120, fallbackSize + 12, 4, coverY + dh - 80);
		}

		int titleTopY = coverY + dh + 48;
		int maxBottom = HEIGHT - 42;
		int availTitleH = Math.max(100, maxBottom - titleTopY);
		int titleSize = fitFontSize(g, d.title(), Font.SERIF, Font.BOLD, 68, 36, CONTENT_W, 2, 0, availTitleH);
		Font titleFont = new Font(Font.SERIF, Font.BOLD, titleSize);
		int titleLineH = (int) Math.round(titleSize * 1.16);
		List<String> titleWrapped = wrapLines(g.getFontMetrics(titleFont), d.title(), CONTENT_W);
		int maxTitleLines = 2;
		if (titleWrapped.size() > 2) {
			titleSize = fitFontSize(g, d.title(), Font.SERIF, Font.BOLD, 54, 32, CONTENT_W, 3, 0, availTitleH);
			titleFont = new Font(Font.SERIF, Font.BOLD, titleSize);
			titleLineH = (int) Math.round(titleSize * 1.16);
			titleWrapped = wrapLines(g.getFontMetrics(titleFont), d.title(), CONTENT_W);
			maxTitleLines = 3;
		}
		int titleLines = Math.min(maxTitleLines, Math.max(1, titleWrapped.size()));
		g.setColor(colors.text());
		g.setFont(titleFont);
		FontMetrics titleFm = g.getFontMetrics();
		drawWrapped(g, d.title(), MARGIN, titleTopY + titleFm.getAscent(),
				CONTENT_W, titleLineH, maxTitleLines, maxBottom);

		boolean hasSubtitle = d.body() != null && !d.body().isBlank();
		int afterTitleY = titleTopY + titleLines * titleLineH + 16;
		if (hasSubtitle && afterTitleY + 38 <= maxBottom) {
			Font subFont = new Font(Font.SANS_SERIF, Font.PLAIN, 28);
			g.setFont(subFont);
			g.setColor(colors.mutedText());
			FontMetrics subFm = g.getFontMetrics();
			int subMaxLines = (afterTitleY + 76 <= maxBottom) ? 2 : 1;
			drawWrapped(g, d.body(), MARGIN, afterTitleY + subFm.getAscent(),
					CONTENT_W, 36, subMaxLines, maxBottom);
		}
	}

	private static void drawIdea(Graphics2D g, Draft d, LayoutColors colors) {
		if (colors.layout() == LAYOUT_LIGHT) {
			g.setColor(colors.accentShape());
			g.fillRect(0, 0, WIDTH, 36);
		} else {
			paintTopAccentBar(g, colors);
		}
		int topBound = colors.layout() == LAYOUT_LIGHT ? 92 : 76;
		int availH = CONTENT_BOTTOM - topBound;
		boolean hasBody = d.body() != null && !d.body().isBlank();
		String hero = hasBody
				? d.body()
				: (d.sectionTitle() != null && !d.sectionTitle().isBlank() ? d.sectionTitle() : d.title());

		int pillH = 44;
		int pillGap = 34;
		Font quoteFont = new Font(Font.SERIF, Font.BOLD, 250);
		GlyphVector gv = quoteFont.createGlyphVector(g.getFontRenderContext(), "\u201C");
		Rectangle2D quoteBounds = gv.getVisualBounds();
		int quoteVisualH = Math.max(80, (int) Math.ceil(quoteBounds.getHeight()));
		int quoteGap = 28;

		Font sourceFont = new Font(Font.SANS_SERIF, Font.BOLD, 34);
		int ruleGap = hasBody ? 46 : 0;
		int ruleH = hasBody ? 6 : 0;
		int sourceGap = hasBody ? 24 : 0;
		int sourceLineH = 44;
		int sourceLines = hasBody
				? Math.min(2, Math.max(1, wrapLines(g.getFontMetrics(sourceFont), d.sectionTitle(), CONTENT_W).size()))
				: 0;
		int sourceBlockH = hasBody ? (ruleGap + ruleH + sourceGap + sourceLines * sourceLineH) : 0;

		int maxHeroH = Math.max(260, availH - pillH - pillGap - quoteVisualH - quoteGap - sourceBlockH - 20);
		int heroSize = fitFontSize(g, hero, Font.SERIF, Font.BOLD, 86, 60, CONTENT_W, 9, 0, maxHeroH);
		Font heroFont = new Font(Font.SERIF, Font.BOLD, heroSize);
		int heroLineH = (int) Math.round(heroSize * 1.22);
		List<String> heroWrapped = wrapLines(g.getFontMetrics(heroFont), hero, CONTENT_W);
		if (heroWrapped.size() * heroLineH > maxHeroH) {
			heroSize = fitFontSize(g, hero, Font.SERIF, Font.BOLD, 58, 44, CONTENT_W, 12, 0, maxHeroH);
			heroFont = new Font(Font.SERIF, Font.BOLD, heroSize);
			heroLineH = (int) Math.round(heroSize * 1.22);
			heroWrapped = wrapLines(g.getFontMetrics(heroFont), hero, CONTENT_W);
		}
		int maxHeroLines = Math.max(1, maxHeroH / heroLineH);
		int heroLines = Math.min(maxHeroLines, Math.max(1, heroWrapped.size()));
		int heroH = heroLines * heroLineH;

		int totalH = pillH + pillGap + quoteVisualH + quoteGap + heroH + sourceBlockH;
		int curY = topBound + Math.max(0, (availH - totalH) / 2);

		String labelText = (d.label() != null && !d.label().isBlank() ? d.label() : "Key idea")
				.toUpperCase(Locale.ROOT);
		drawPill(g, labelText, MARGIN, curY, pillH, new Font(Font.SANS_SERIF, Font.BOLD, 20),
				colors.tagBg(), colors.tagText());
		curY += pillH + pillGap;

		// Large accent quotation mark aligned cleanly by visual bounds
		g.setFont(quoteFont);
		g.setColor(colors.accentShape());
		float quoteDrawX = (float) (MARGIN - quoteBounds.getX());
		float quoteDrawY = (float) (curY - quoteBounds.getY());
		g.drawGlyphVector(gv, quoteDrawX, quoteDrawY);
		curY += quoteVisualH + quoteGap;

		g.setFont(heroFont);
		g.setColor(colors.text());
		FontMetrics heroFm = g.getFontMetrics();
		drawWrapped(g, hero, MARGIN, curY + heroFm.getAscent(), CONTENT_W, heroLineH, maxHeroLines, CONTENT_BOTTOM);
		curY += heroH;

		if (hasBody && d.sectionTitle() != null && !d.sectionTitle().isBlank()) {
			curY += ruleGap;
			g.setColor(colors.accentShape());
			g.fillRoundRect(MARGIN, curY, 84, ruleH, 3, 3);
			curY += ruleH + sourceGap;
			g.setFont(sourceFont);
			g.setColor(colors.mutedText());
			FontMetrics secFm = g.getFontMetrics();
			drawWrapped(g, d.sectionTitle(), MARGIN, curY + secFm.getAscent(),
					CONTENT_W, sourceLineH, 2, CONTENT_BOTTOM);
		}
	}

	private static void drawFooter(Graphics2D g, Draft d, LayoutColors colors) {
		if (d.style() == Style.COVER) {
			return;
		}
		Color lineColor = new Color(colors.text().getRed(), colors.text().getGreen(), colors.text().getBlue(), 60);
		g.setColor(lineColor);
		g.fillRect(MARGIN, FOOTER_LINE_Y, CONTENT_W, 2);
		Font footerFont = new Font(Font.SANS_SERIF, Font.BOLD, 22);
		g.setFont(footerFont);
		g.setColor(colors.mutedText());
		FontMetrics fm = g.getFontMetrics();
		String footerTitle = d.productTitle() != null && !d.productTitle().isBlank() ? d.productTitle() : d.title();
		int textTopY = FOOTER_LINE_Y + 2 + FOOTER_GAP;
		drawWrapped(g, PinDraftBuilder.clampTitle(footerTitle, 64), MARGIN, textTopY + fm.getAscent(),
				CONTENT_W, 28, 2, HEIGHT - 14);
	}

	private static Color blend(Color a, Color b, double ratioB) {
		double t = Math.max(0.0, Math.min(1.0, ratioB));
		int r = Math.max(0, Math.min(255, (int) Math.round(a.getRed() * (1.0 - t) + b.getRed() * t)));
		int gr = Math.max(0, Math.min(255, (int) Math.round(a.getGreen() * (1.0 - t) + b.getGreen() * t)));
		int bl = Math.max(0, Math.min(255, (int) Math.round(a.getBlue() * (1.0 - t) + b.getBlue() * t)));
		return new Color(r, gr, bl);
	}

	static int fitFontSize(Graphics2D g, String text, String family, int style, int startSize, int minSize,
			int maxWidth, int maxLines, int startY, int maxY) {
		if (text == null || text.isBlank()) {
			return startSize;
		}
		for (int size = startSize; size >= minSize; size -= 2) {
			Font f = new Font(family, style, size);
			FontMetrics fm = g.getFontMetrics(f);
			int lines = wrapLines(fm, text, maxWidth).size();
			int lineH = (int) Math.round(size * 1.22);
			if (lines <= maxLines && startY + lines * lineH <= maxY) {
				return size;
			}
		}
		return minSize;
	}

	static int countWrappedLines(FontMetrics fm, String text, int maxWidth) {
		return wrapLines(fm, text, maxWidth).size();
	}

	static int drawWrapped(Graphics2D g, String text, int x, int startY, int maxWidth, int lineHeight, int maxLines, int maxY) {
		if (text == null || text.isBlank()) {
			return startY;
		}
		FontMetrics fm = g.getFontMetrics();
		List<String> lines = wrapLines(fm, text, maxWidth);
		int y = startY;
		int drawn = 0;
		for (String line : lines) {
			if (drawn >= maxLines || y > maxY) {
				break;
			}
			String out = line;
			if (drawn == maxLines - 1 && drawn < lines.size() - 1) {
				out = line.endsWith("…") ? line : line + "…";
			}
			g.drawString(out, x, y);
			y += lineHeight;
			drawn++;
		}
		return y;
	}

	static List<String> wrapLines(FontMetrics fm, String text, int maxWidth) {
		List<String> lines = new ArrayList<>();
		if (text == null || text.isBlank()) {
			return lines;
		}
		StringBuilder line = new StringBuilder();
		for (String word : text.split("\\s+")) {
			if (word.isEmpty()) {
				continue;
			}
			String candidate = line.isEmpty() ? word : line + " " + word;
			if (fm.stringWidth(candidate) <= maxWidth) {
				line = new StringBuilder(candidate);
			} else if (line.isEmpty()) {
				lines.addAll(splitLongWord(fm, word, maxWidth));
			} else {
				lines.add(line.toString());
				if (fm.stringWidth(word) <= maxWidth) {
					line = new StringBuilder(word);
				} else {
					lines.addAll(splitLongWord(fm, word, maxWidth));
					line = new StringBuilder();
				}
			}
		}
		if (!line.isEmpty()) {
			lines.add(line.toString());
		}
		return lines;
	}

	static List<String> splitLongWord(FontMetrics fm, String word, int maxWidth) {
		List<String> parts = new ArrayList<>();
		StringBuilder cur = new StringBuilder();
		for (int i = 0; i < word.length(); i++) {
			String candidate = cur.toString() + word.charAt(i);
			if (fm.stringWidth(candidate) <= maxWidth || cur.isEmpty()) {
				cur = new StringBuilder(candidate);
			} else {
				parts.add(cur.toString());
				cur = new StringBuilder(String.valueOf(word.charAt(i)));
			}
		}
		if (cur.length() > 0) {
			parts.add(cur.toString());
		}
		return parts;
	}
}
