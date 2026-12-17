package com.expnai.relay.features.promote.render.runtime;

import java.awt.AlphaComposite;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Composite;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.GradientPaint;
import java.awt.Graphics2D;
import java.awt.RadialGradientPaint;
import java.awt.RenderingHints;
import java.awt.geom.AffineTransform;
import java.awt.geom.Point2D;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;

import com.expnai.relay.features.ai.BrandingLlmService.BrandPalette;
import com.expnai.relay.features.promote.render.runtime.FlipThroughTextLayout.WrappedText;

/**
 * Java2D frame composer for flip-through promo Shorts.
 * Renders crisp brand-colour gradient backgrounds, large portrait book pages with realistic
 * page-turn strips and soft shadows, plus hook, section title, and end card overlays.
 */
public final class PageTurnFrameComposer {

	private static final Color PAPER_BACK = new Color(0xF3, 0xEF, 0xE6);
	private static final int STRIP_WIDTH = 4;
	public static final double ZOOM_MIN_SCALE = 1.0;
	public static final double ZOOM_MAX_SCALE = 1.035;

	public static final double PAGE_WIDTH_RATIO = 0.88;
	public static final double PAGE_HEIGHT_RATIO = 0.74;
	public static final double PAGE_CENTER_Y_RATIO = 0.46;

	public static final double HOOK_DURATION_SEC = 2.0;
	public static final double HOOK_FADE_IN_SEC = 0.2;
	public static final double HOOK_FADE_OUT_SEC = 0.3;

	private final int width;
	private final int height;
	private final int pageW;
	private final int pageH;
	private final double centerX;
	private final double centerY;

	/** Production constructor: 1080x1920 canvas. */
	public PageTurnFrameComposer() {
		this(1080, 1920);
	}

	/** Test constructor with custom canvas size. */
	public PageTurnFrameComposer(int width, int height) {
		this.width = width;
		this.height = height;
		this.pageW = (int) Math.round(width * PAGE_WIDTH_RATIO);
		this.pageH = (int) Math.round(height * PAGE_HEIGHT_RATIO);
		this.centerX = width / 2.0;
		this.centerY = height * PAGE_CENTER_Y_RATIO;
	}

	public int getWidth() { return width; }
	public int getHeight() { return height; }
	public int getPageW() { return pageW; }
	public int getPageH() { return pageH; }
	public double getPageCenterY() { return centerY; }

	/** Prepare a smooth brand-colour vertical gradient background with a subtle radial vignette. */
	public BufferedImage prepareBrandBackground(BrandPalette palette) {
		return prepareBrandBackground(BrandVisualTheme.fromPalette(palette));
	}

	/** Prepare a smooth brand-colour vertical gradient background with a subtle radial vignette. */
	public BufferedImage prepareBrandBackground(BrandVisualTheme theme) {
		BrandVisualTheme effective = theme != null ? theme : BrandVisualTheme.fromPalette(null);
		BufferedImage bg = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
		Graphics2D g = bg.createGraphics();
		g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
		g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);

		GradientPaint vertical = new GradientPaint(
				0f, 0f, effective.bgTop(),
				0f, height, effective.bgBottom());
		g.setPaint(vertical);
		g.fillRect(0, 0, width, height);

		float radius = (float) (Math.hypot(width, height) * 0.62);
		RadialGradientPaint vignette = new RadialGradientPaint(
				new Point2D.Float(width / 2f, (float) centerY),
				Math.max(1f, radius),
				new float[] { 0.0f, 0.56f, 1.0f },
				new Color[] {
						new Color(0, 0, 0, 0),
						new Color(0, 0, 0, 12),
						new Color(0, 0, 0, 76)
				});
		g.setPaint(vignette);
		g.fillRect(0, 0, width, height);

		g.dispose();
		return bg;
	}

	/** Prepare a page image: fit inside page area with high quality. */
	public BufferedImage preparePage(BufferedImage src) {
		return scaleToFit(src, pageW, pageH);
	}

	/**
	 * Fallback page card for section illustrations when no PDF is available:
	 * draws a large portrait US-Letter paper card (palette col[0]) with the illustration fitted in the middle.
	 */
	public BufferedImage prepareFallbackPageCard(BufferedImage illustration, BrandVisualTheme theme) {
		BrandVisualTheme effective = theme != null ? theme : BrandVisualTheme.fromPalette(null);
		int cardW = pageW;
		int cardH = Math.min(pageH, (int) Math.round(cardW * 11.0 / 8.5));
		BufferedImage card = new BufferedImage(cardW, cardH, BufferedImage.TYPE_INT_RGB);
		Graphics2D g = card.createGraphics();
		g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
		g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
		g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);

		// Paper surface
		g.setColor(effective.paperBg());
		g.fillRect(0, 0, cardW, cardH);

		// Subtle editorial top accent stripe & thin bottom rule
		double s = width / 1080.0;
		int topStripeH = Math.max(4, (int) Math.round(10.0 * s));
		g.setColor(effective.accent());
		g.fillRect(0, 0, cardW, topStripeH);

		int padX = Math.max(12, (int) Math.round(cardW * 0.075));
		int padY = Math.max(16, (int) Math.round(cardH * 0.10));
		int innerW = Math.max(1, cardW - 2 * padX);
		int innerH = Math.max(1, cardH - 2 * padY);

		if (illustration != null) {
			BufferedImage fitted = scaleToFit(illustration, innerW, innerH);
			int ix = (cardW - fitted.getWidth()) / 2;
			int iy = (cardH - fitted.getHeight()) / 2;
			g.drawImage(fitted, ix, iy, null);
		}

		// Subtle hairline border around the card edge
		g.setColor(effective.tint());
		g.setStroke(new BasicStroke(Math.max(1f, (float) (2.0 * s))));
		g.drawRect(1, topStripeH, cardW - 2, cardH - topStripeH - 2);

		g.dispose();
		return card;
	}

	/** Compute opening hook opacity in [0, 1] for timestamp {@code timeSec}. */
	public float hookOpacity(double timeSec) {
		if (timeSec < 0.0 || timeSec >= HOOK_DURATION_SEC) {
			return 0f;
		}
		if (timeSec < HOOK_FADE_IN_SEC) {
			return (float) (timeSec / HOOK_FADE_IN_SEC);
		}
		double fadeOutStart = HOOK_DURATION_SEC - HOOK_FADE_OUT_SEC;
		if (timeSec > fadeOutStart) {
			return (float) ((HOOK_DURATION_SEC - timeSec) / HOOK_FADE_OUT_SEC);
		}
		return 1f;
	}

	/** Render the opening hook overlay in the top area of the frame. */
	public void renderHookOverlay(Graphics2D g, String hookText, float opacity, BrandVisualTheme theme) {
		if (hookText == null || hookText.isBlank() || opacity <= 0.001f) {
			return;
		}
		BrandVisualTheme effective = theme != null ? theme : BrandVisualTheme.fromPalette(null);
		float alpha = Math.max(0f, Math.min(1f, opacity));
		double scale = width / 1080.0;

		int scrimH = (int) Math.round(height * 0.24);
		Composite oldComp = g.getComposite();
		g.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER, alpha));
		GradientPaint scrim = new GradientPaint(
				0f, 0f, new Color(0, 0, 0, 170),
				0f, scrimH, new Color(0, 0, 0, 0));
		g.setPaint(scrim);
		g.fillRect(0, 0, width, scrimH);
		g.setComposite(oldComp);

		int margin = Math.max(8, (int) Math.round(64.0 * scale));
		int maxTextW = Math.max(20, width - 2 * margin);
		int maxFont = Math.max(14, (int) Math.round(74.0 * scale));
		int twoLineMinFont = Math.max(12, (int) Math.round(52.0 * scale));
		int minFont = Math.max(10, (int) Math.round(38.0 * scale));
		// Prefer 2 crisp lines cleanly above the page top edge; only allow 3 lines for very long hooks.
		WrappedText wrapped = FlipThroughTextLayout.fitText(
				g, hookText, Font.BOLD, maxFont, twoLineMinFont, maxTextW, 2);
		boolean truncatedInTwo = !wrapped.isEmpty()
				&& wrapped.lines().get(wrapped.lines().size() - 1).endsWith("…")
				&& !hookText.trim().endsWith("…");
		if (truncatedInTwo) {
			wrapped = FlipThroughTextLayout.fitText(
					g, hookText, Font.BOLD, twoLineMinFont, minFont, maxTextW, 3);
		}

		double bandTop = Math.round(36.0 * scale);
		double bandHeight = Math.round(200.0 * scale);
		double textTop = bandTop + Math.max(0.0, (bandHeight - wrapped.totalHeight()) / 2.0);
		FlipThroughTextLayout.drawCenteredWithShadow(
				g, wrapped, centerX, textTop, effective.textColor(), alpha, scale);
	}

	/** Render the bottom section-title caption pill/bar below the page. */
	public void renderSectionCaption(Graphics2D g, String sectionTitle, float opacity, BrandVisualTheme theme) {
		if (sectionTitle == null || sectionTitle.isBlank() || opacity <= 0.001f) {
			return;
		}
		BrandVisualTheme effective = theme != null ? theme : BrandVisualTheme.fromPalette(null);
		float alpha = Math.max(0f, Math.min(1f, opacity));
		double scale = width / 1080.0;

		int sideMargin = Math.max(8, (int) Math.round(64.0 * scale));
		int innerPadX = Math.max(8, (int) Math.round(34.0 * scale));
		int innerPadY = Math.max(6, (int) Math.round(22.0 * scale));
		int maxPillW = Math.max(40, width - 2 * sideMargin);
		int maxTextW = Math.max(20, maxPillW - 2 * innerPadX);

		int maxFont = Math.max(12, (int) Math.round(48.0 * scale));
		int minFont = Math.max(10, (int) Math.round(28.0 * scale));
		WrappedText wrapped = FlipThroughTextLayout.fitText(
				g, sectionTitle, Font.BOLD, maxFont, minFont, maxTextW, 2);
		if (wrapped.isEmpty()) {
			return;
		}

		FontMetrics fm = g.getFontMetrics(wrapped.font());
		int widestLine = 0;
		for (String line : wrapped.lines()) {
			widestLine = Math.max(widestLine, fm.stringWidth(line));
		}

		int accentBarH = Math.max(3, (int) Math.round(5.0 * scale));
		int accentGap = Math.max(4, (int) Math.round(14.0 * scale));
		int minPillW = Math.min(maxPillW, (int) Math.round(340.0 * scale));
		int pillW = Math.min(maxPillW, Math.max(minPillW, widestLine + 2 * innerPadX));
		int pillH = innerPadY * 2 + accentBarH + accentGap + wrapped.totalHeight();
		double pillCenterY = height * 0.875;
		double pillX = centerX - pillW / 2.0;
		double pillY = Math.min(height - pillH - sideMargin * 0.4, pillCenterY - pillH / 2.0);
		double arc = Math.max(8.0, 26.0 * scale);

		Composite oldComp = g.getComposite();
		g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);

		// Subtle translucent pill container
		g.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER, alpha * 0.52f));
		g.setColor(Color.BLACK);
		g.fill(new RoundRectangle2D.Double(pillX, pillY, pillW, pillH, arc, arc));

		// Thin accent-colour bar inside top of caption area
		int accentW = Math.min(pillW - innerPadX * 2, Math.max(24, (int) Math.round(76.0 * scale)));
		double accentX = centerX - accentW / 2.0;
		double accentY = pillY + innerPadY;
		g.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER, alpha * 0.95f));
		g.setColor(effective.accentBar());
		g.fill(new RoundRectangle2D.Double(accentX, accentY, accentW, accentBarH, accentBarH, accentBarH));

		// Hairline accent border around pill
		g.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER, alpha * 0.30f));
		g.setStroke(new BasicStroke(Math.max(1f, (float) (2.0 * scale))));
		g.draw(new RoundRectangle2D.Double(pillX, pillY, pillW, pillH, arc, arc));

		g.setComposite(oldComp);

		double textTop = accentY + accentBarH + accentGap;
		FlipThroughTextLayout.drawCenteredWithShadow(
				g, wrapped, centerX, textTop, effective.textColor(), alpha, scale);
	}

	/** Cross-fade section caption during a page turn. Holds steady if both pages share the same section. */
	public void renderSectionCaptionTransition(
			Graphics2D g, String curTitle, String nextTitle, double p, BrandVisualTheme theme) {
		String cur = (curTitle != null && !curTitle.isBlank()) ? curTitle.trim() : null;
		String next = (nextTitle != null && !nextTitle.isBlank()) ? nextTitle.trim() : null;
		if (cur != null && cur.equals(next)) {
			renderSectionCaption(g, cur, 1.0f, theme);
			return;
		}
		if (p < 0.5) {
			if (cur != null) {
				renderSectionCaption(g, cur, (float) (1.0 - p * 2.0), theme);
			}
		}
		else {
			if (next != null) {
				renderSectionCaption(g, next, (float) ((p - 0.5) * 2.0), theme);
			}
		}
	}

	/**
	 * Pre-renders the end card on the brand background:
	 * small cover thumbnail, book title, optional price pill, and "Link in bio" CTA with arrow.
	 */
	public BufferedImage prepareEndCard(
			BufferedImage brandBg,
			BufferedImage coverImage,
			String bookTitle,
			String priceText,
			BrandVisualTheme theme) {
		BrandVisualTheme effective = theme != null ? theme : BrandVisualTheme.fromPalette(null);
		BufferedImage card = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
		Graphics2D g = card.createGraphics();
		g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
		g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
		g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
		g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
		g.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_ON);

		if (brandBg != null) {
			g.drawImage(brandBg, 0, 0, null);
		}
		else {
			BufferedImage fallbackBg = prepareBrandBackground(effective);
			g.drawImage(fallbackBg, 0, 0, null);
		}

		double scale = width / 1080.0;
		int margin = Math.max(8, (int) Math.round(64.0 * scale));
		int maxTextW = Math.max(20, width - 2 * margin);

		// Prepare cover thumbnail
		BufferedImage thumb = null;
		if (coverImage != null) {
			int thumbMaxW = (int) Math.round(width * 0.42);
			int thumbMaxH = (int) Math.round(height * 0.31);
			thumb = scaleToFit(coverImage, thumbMaxW, thumbMaxH);
		}

		// Measure title
		String safeTitle = (bookTitle != null && !bookTitle.isBlank()) ? bookTitle.trim() : "Digital Guide";
		WrappedText titleWrapped = FlipThroughTextLayout.fitText(
				g, safeTitle, Font.BOLD,
				Math.max(14, (int) Math.round(64.0 * scale)),
				Math.max(10, (int) Math.round(36.0 * scale)),
				maxTextW, 3);

		// Measure optional price
		String cleanPrice = (priceText != null && !priceText.isBlank()) ? priceText.trim() : null;
		WrappedText priceWrapped = cleanPrice != null
				? FlipThroughTextLayout.fitText(
						g, cleanPrice, Font.BOLD,
						Math.max(12, (int) Math.round(54.0 * scale)),
						Math.max(10, (int) Math.round(34.0 * scale)),
						maxTextW - (int) Math.round(64.0 * scale), 1)
				: null;

		// Measure CTA
		WrappedText ctaWrapped = FlipThroughTextLayout.fitText(
				g, "Link in bio", Font.BOLD,
				Math.max(12, (int) Math.round(46.0 * scale)),
				Math.max(10, (int) Math.round(30.0 * scale)),
				maxTextW - (int) Math.round(80.0 * scale), 1);

		// Compute total block height to vertically center the composition cleanly
		int dividerH = Math.max(3, (int) Math.round(6.0 * scale));
		int gapThumbToDivider = (int) Math.round(52.0 * scale);
		int gapDividerToTitle = (int) Math.round(42.0 * scale);
		int gapTitleToPrice = (int) Math.round(44.0 * scale);
		int pricePadY = (int) Math.round(18.0 * scale);
		int pricePillH = priceWrapped != null ? priceWrapped.totalHeight() + pricePadY * 2 : 0;
		int gapToCta = (int) Math.round(56.0 * scale);
		int ctaPadY = (int) Math.round(22.0 * scale);
		int ctaPillH = ctaWrapped.totalHeight() + ctaPadY * 2;
		int arrowGap = (int) Math.round(26.0 * scale);
		int arrowH = (int) Math.round(44.0 * scale);

		int totalBlockH = (thumb != null ? thumb.getHeight() + gapThumbToDivider : 0)
				+ dividerH + gapDividerToTitle
				+ titleWrapped.totalHeight()
				+ (priceWrapped != null ? gapTitleToPrice + pricePillH : 0)
				+ gapToCta + ctaPillH + arrowGap + arrowH;

		double cursorY = Math.max(height * 0.08, (height - totalBlockH) / 2.0);

		// 1. Cover thumbnail with soft drop shadow
		if (thumb != null) {
			int tw = thumb.getWidth();
			int th = thumb.getHeight();
			double tx = centerX - tw / 2.0;
			double ty = cursorY;
			for (int i = 0; i < 6; i++) {
				double offsetY = (8.0 + i * 3.0) * scale;
				g.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER, 0.07f));
				g.setColor(Color.BLACK);
				int arc = Math.max(4, (int) Math.round(14.0 * scale));
				g.fillRoundRect((int) Math.round(tx), (int) Math.round(ty + offsetY), tw, th, arc, arc);
			}
			g.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER, 1.0f));
			g.drawImage(thumb, (int) Math.round(tx), (int) Math.round(ty), null);

			// Crisp subtle border around cover thumbnail
			g.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER, 0.28f));
			g.setColor(Color.WHITE);
			g.setStroke(new BasicStroke(Math.max(1f, (float) (2.0 * scale))));
			g.drawRect((int) Math.round(tx), (int) Math.round(ty), tw, th);
			g.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER, 1.0f));

			cursorY += th + gapThumbToDivider;
		}

		// 2. Accent divider bar
		int dividerW = Math.max(36, (int) Math.round(120.0 * scale));
		g.setColor(effective.accentBar());
		g.fill(new RoundRectangle2D.Double(
				centerX - dividerW / 2.0, cursorY, dividerW, dividerH, dividerH, dividerH));
		cursorY += dividerH + gapDividerToTitle;

		// 3. Book title
		FlipThroughTextLayout.drawCenteredWithShadow(
				g, titleWrapped, centerX, cursorY, effective.textColor(), 1.0f, scale);
		cursorY += titleWrapped.totalHeight();

		// 4. Optional price pill
		if (priceWrapped != null) {
			cursorY += gapTitleToPrice;
			FontMetrics pfm = g.getFontMetrics(priceWrapped.font());
			int pw = pfm.stringWidth(priceWrapped.lines().get(0));
			int pricePadX = (int) Math.round(44.0 * scale);
			int pillW = Math.min(maxTextW, pw + pricePadX * 2);
			double pillX = centerX - pillW / 2.0;
			double pillArc = pricePillH;

			g.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER, 0.48f));
			g.setColor(Color.BLACK);
			g.fill(new RoundRectangle2D.Double(pillX, cursorY, pillW, pricePillH, pillArc, pillArc));

			g.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER, 0.92f));
			g.setColor(effective.accentBar());
			g.setStroke(new BasicStroke(Math.max(1.5f, (float) (3.5 * scale))));
			g.draw(new RoundRectangle2D.Double(pillX, cursorY, pillW, pricePillH, pillArc, pillArc));
			g.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER, 1.0f));

			FlipThroughTextLayout.drawCenteredWithShadow(
					g, priceWrapped, centerX, cursorY + pricePadY, effective.textColor(), 1.0f, scale);
			cursorY += pricePillH;
		}

		// 5. "Link in bio" CTA + downward arrow shape
		cursorY += gapToCta;
		FontMetrics cfm = g.getFontMetrics(ctaWrapped.font());
		int cw = cfm.stringWidth(ctaWrapped.lines().get(0));
		int ctaPadX = (int) Math.round(54.0 * scale);
		int ctaPillW = Math.min(maxTextW, cw + ctaPadX * 2);
		double ctaX = centerX - ctaPillW / 2.0;
		double ctaArc = ctaPillH;

		g.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER, 0.90f));
		g.setColor(effective.accentBar());
		g.fill(new RoundRectangle2D.Double(ctaX, cursorY, ctaPillW, ctaPillH, ctaArc, ctaArc));
		g.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER, 1.0f));

		// Choose crisp contrasting text colour on the accent CTA button
		double contrastWhite = BrandVisualTheme.contrastRatio(effective.accentBar(), Color.WHITE);
		double contrastDark = BrandVisualTheme.contrastRatio(effective.accentBar(), effective.bgTop());
		Color ctaTextColor = contrastWhite >= contrastDark ? Color.WHITE : effective.bgTop();
		if (contrastWhite >= contrastDark) {
			FlipThroughTextLayout.drawCenteredWithShadow(
					g, ctaWrapped, centerX, cursorY + ctaPadY, ctaTextColor, 1.0f, scale);
		}
		else {
			g.setFont(ctaWrapped.font());
			g.setColor(ctaTextColor);
			int tx = (int) Math.round(centerX - cw / 2.0);
			int ty = (int) Math.round(cursorY + ctaPadY + ctaWrapped.ascent());
			g.drawString(ctaWrapped.lines().get(0), tx, ty);
		}

		cursorY += ctaPillH + arrowGap;
		drawDownArrow(g, centerX, cursorY, arrowH, effective.textColor(), scale);

		g.dispose();
		return card;
	}

	/** Cross-fades smoothly from the final page frame to the end card. */
	public void renderEndCardTransition(
			Graphics2D g, BufferedImage lastPageFrame, BufferedImage endCard, double progress) {
		double p = easeInOutCubic(progress);
		if (lastPageFrame != null && p < 1.0) {
			g.drawImage(lastPageFrame, 0, 0, null);
		}
		if (p > 0.0) {
			Composite oldComp = g.getComposite();
			g.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER, (float) p));
			g.drawImage(endCard, 0, 0, null);
			g.setComposite(oldComp);
		}
	}

	/** Render a hold frame with gentle zoom (zoom-in default). */
	public void renderHoldFrame(Graphics2D g, BufferedImage bg, BufferedImage page, double progress) {
		renderHoldFrame(g, bg, page, progress, false);
	}

	/** Render a hold frame with gentle zoom (zoom-in when {@code zoomOut} is false, zoom-out when true). */
	public void renderHoldFrame(Graphics2D g, BufferedImage bg, BufferedImage page, double progress, boolean zoomOut) {
		g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
		g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
		g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);

		g.drawImage(bg, 0, 0, null);

		double scale = holdScale(progress, zoomOut);
		drawFlatPageWithShadow(g, page, scale);
	}

	/** Compute the hold scale factor for the given progress [0..1] and zoom direction. */
	public double holdScale(double progress, boolean zoomOut) {
		double s = smoothstep(progress);
		double delta = ZOOM_MAX_SCALE - ZOOM_MIN_SCALE;
		return zoomOut ? (ZOOM_MAX_SCALE - delta * s) : (ZOOM_MIN_SCALE + delta * s);
	}

	/** Get the scale factor at start of hold (for next-page continuity). */
	public double getStartHoldScale(boolean zoomOut) {
		return zoomOut ? ZOOM_MAX_SCALE : ZOOM_MIN_SCALE;
	}

	/** Get the scale factor at end of hold (for turn continuity, zoom-in default). */
	public double getEndHoldScale() {
		return getEndHoldScale(false);
	}

	/** Get the scale factor at end of hold for the given zoom direction (for turn continuity). */
	public double getEndHoldScale(boolean zoomOut) {
		return zoomOut ? ZOOM_MIN_SCALE : ZOOM_MAX_SCALE;
	}

	/** Render a page-turn transition frame (zoom-in default). */
	public void renderTurnFrame(Graphics2D g,
			BufferedImage currentBg, BufferedImage nextBg,
			BufferedImage currentPage, BufferedImage nextPage,
			double p) {
		renderTurnFrame(g, currentBg, nextBg, currentPage, nextPage, p, false);
	}

	/** Render a page-turn transition frame matching the variant's zoom direction. */
	public void renderTurnFrame(Graphics2D g,
			BufferedImage currentBg, BufferedImage nextBg,
			BufferedImage currentPage, BufferedImage nextPage,
			double p,
			boolean zoomOut) {
		g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
		g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
		g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);

		double easedP = easeInOutCubic(p);
		double theta = easedP * Math.PI;

		// Draw background (skip redundant alpha blend when same constant brand background)
		g.drawImage(currentBg, 0, 0, null);
		if (nextBg != null && nextBg != currentBg && easedP > 0) {
			Composite oldComp = g.getComposite();
			g.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER, (float) easedP));
			g.drawImage(nextBg, 0, 0, null);
			g.setComposite(oldComp);
		}

		// Turning page uses end-hold scale for continuity; next page arrives at next segment's start scale.
		double turnScale = getEndHoldScale(zoomOut);
		double nextStartScale = getStartHoldScale(zoomOut);
		double nextScale = nextStartScale > turnScale
				? turnScale + (nextStartScale - turnScale) * easedP
				: nextStartScale;

		// Draw next page flat underneath at its target scale
		drawFlatPageWithShadow(g, nextPage, nextScale);

		int curW = currentPage.getWidth();
		int curH = currentPage.getHeight();
		int nextW = nextPage.getWidth();
		int nextH = nextPage.getHeight();

		double displayedW = curW * turnScale;
		double displayedH = curH * turnScale;

		// Shadow on next page near spine (uses next page's displayed dims)
		double sinTheta = Math.sin(theta);
		if (sinTheta > 0.01) {
			double nextDispW = nextW * nextScale;
			double nextDispH = nextH * nextScale;
			double spineX = centerX - nextDispW / 2.0;
			double shadowWidth = nextDispW * 0.35 * sinTheta;
			float shadowAlpha = (float) (0.35 * sinTheta);
			for (int sx = 0; sx < (int) shadowWidth; sx++) {
				float a = shadowAlpha * (1.0f - (float) sx / (float) shadowWidth);
				g.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER, a));
				g.setColor(Color.BLACK);
				g.fillRect((int) (spineX + sx), (int) (centerY - nextDispH / 2.0), 1, (int) Math.round(nextDispH));
			}
			g.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER, 1.0f));
		}

		// Draw turning page as vertical strips using current page's own dimensions
		double cosTheta = Math.cos(theta);
		double spineX = centerX - displayedW / 2.0;
		boolean frontSide = theta < Math.PI / 2.0;
		// Smoothly fade out the back-side sliver in the last 15% of the turn to eliminate any exit pop
		float backSideOpacity = frontSide ? 1.0f : (easedP > 0.85 ? (float) Math.max(0.0, (1.0 - easedP) / 0.15) : 1.0f);

		if (backSideOpacity > 0.005f) {
			for (int x = 0; x < curW; x += STRIP_WIDTH) {
				int stripSrcW = Math.min(STRIP_WIDTH, curW - x);
				if (stripSrcW <= 0) {
					continue;
				}
				double xDisplayed = x * turnScale;
				double screenX = spineX + xDisplayed * cosTheta;
				double dx = STRIP_WIDTH * turnScale * Math.abs(cosTheta);
				int drawW = (int) Math.max(1, dx) + 1;
				if (screenX + drawW < 0 || screenX > width) {
					continue;
				}

				double perspScale = 1.0 + 0.10 * ((double) x / curW) * sinTheta;
				double stripDestH = displayedH * perspScale;
				double stripY = centerY - stripDestH / 2.0;

				if (frontSide) {
					BufferedImage strip = currentPage.getSubimage(x, 0, stripSrcW, curH);
					AffineTransform tx = new AffineTransform();
					tx.translate(screenX, stripY);
					tx.scale(drawW / (double) stripSrcW, stripDestH / curH);
					g.setTransform(tx);
					g.drawImage(strip, 0, 0, null);

					float darkAlpha = (float) (0.30 * sinTheta);
					g.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER, darkAlpha));
					g.setColor(Color.BLACK);
					g.fillRect(0, 0, stripSrcW, curH);
					g.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER, 1.0f));
				}
				else {
					AffineTransform tx = new AffineTransform();
					tx.translate(screenX, stripY);
					tx.scale(drawW / (double) stripSrcW, stripDestH / curH);
					g.setTransform(tx);
					g.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER, backSideOpacity));
					g.setColor(PAPER_BACK);
					g.fillRect(0, 0, stripSrcW, curH);

					int mirrorX = curW - x - stripSrcW;
					if (mirrorX >= 0 && mirrorX + stripSrcW <= curW) {
						BufferedImage strip = currentPage.getSubimage(mirrorX, 0, stripSrcW, curH);
						g.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER, 0.12f * backSideOpacity));
						g.drawImage(strip, 0, 0, null);
					}

					float darkAlpha = (float) (0.25 * sinTheta) * backSideOpacity;
					g.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER, darkAlpha));
					g.setColor(Color.BLACK);
					g.fillRect(0, 0, stripSrcW, curH);
					g.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER, 1.0f));
				}
			}
		}

		g.setTransform(new AffineTransform());
	}

	/**
	 * Draw a page at its own fitted size, centered at (centerX, centerY), with soft drop shadow behind it.
	 */
	private void drawFlatPageWithShadow(Graphics2D g, BufferedImage page, double scale) {
		int pw = page.getWidth();
		int ph = page.getHeight();
		double displayedW = pw * scale;
		double displayedH = ph * scale;
		double drawX = centerX - displayedW / 2.0;
		double drawY = centerY - displayedH / 2.0;

		double baseScale = height / 1920.0;
		int shadowLayers = 6;
		for (int i = 0; i < shadowLayers; i++) {
			double offsetY = (6.0 + i * 2.4) * baseScale;
			float alpha = 0.06f;
			g.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER, alpha));
			g.setColor(Color.BLACK);
			int arcSize = (int) Math.round(12 * baseScale);
			int rx = (int) Math.round(drawX);
			int ry = (int) Math.round(drawY + offsetY);
			int rw = (int) Math.round(displayedW);
			int rh = (int) Math.round(displayedH);
			g.fillRoundRect(rx, ry, rw, rh, arcSize, arcSize);
		}
		g.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER, 1.0f));

		AffineTransform tx = new AffineTransform();
		tx.translate(centerX, centerY);
		tx.scale(scale, scale);
		tx.translate(-pw / 2.0, -ph / 2.0);
		g.setTransform(tx);
		g.drawImage(page, 0, 0, null);
		g.setTransform(new AffineTransform());
	}

	private static void drawDownArrow(Graphics2D g, double cx, double topY, int arrowH, Color color, double scale) {
		float strokeW = Math.max(2f, (float) (5.0 * scale));
		int halfW = Math.max(6, (int) Math.round(arrowH * 0.42));
		int ix = (int) Math.round(cx);
		int y0 = (int) Math.round(topY);
		int y1 = y0 + arrowH;
		int headY = y1 - halfW;

		g.setStroke(new BasicStroke(strokeW, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
		// Soft shadow
		g.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER, 0.45f));
		g.setColor(Color.BLACK);
		int off = Math.max(1, (int) Math.round(2.5 * scale));
		g.drawLine(ix + off, y0 + off, ix + off, y1 + off);
		g.drawLine(ix - halfW + off, headY + off, ix + off, y1 + off);
		g.drawLine(ix + halfW + off, headY + off, ix + off, y1 + off);

		// Main arrow
		g.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER, 0.95f));
		g.setColor(color);
		g.drawLine(ix, y0, ix, y1);
		g.drawLine(ix - halfW, headY, ix, y1);
		g.drawLine(ix + halfW, headY, ix, y1);
		g.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER, 1.0f));
	}

	private static double smoothstep(double t) {
		t = Math.max(0, Math.min(1, t));
		return t * t * (3 - 2 * t);
	}

	private static double easeInOutCubic(double t) {
		t = Math.max(0, Math.min(1, t));
		return t < 0.5 ? 4 * t * t * t : 1 - Math.pow(-2 * t + 2, 3) / 2;
	}

	private static BufferedImage scaleToFit(BufferedImage src, int maxW, int maxH) {
		double scaleX = (double) maxW / src.getWidth();
		double scaleY = (double) maxH / src.getHeight();
		double scale = Math.min(scaleX, scaleY);
		int w = Math.max(1, (int) Math.round(src.getWidth() * scale));
		int h = Math.max(1, (int) Math.round(src.getHeight() * scale));
		BufferedImage result = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
		Graphics2D g = result.createGraphics();
		g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
		g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
		g.drawImage(src, 0, 0, w, h, null);
		g.dispose();
		return result;
	}
}
