package com.expnai.relay.features.promote.render.runtime;

import java.awt.AlphaComposite;
import java.awt.Color;
import java.awt.Composite;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.AffineTransform;
import java.awt.image.BufferedImage;

/**
 * Java2D frame composer for flip-through videos.
 * Uses sub-pixel double-precision transforms to eliminate zoom jitter.
 * Supports parametrized canvas size for testing.
 */
public final class PageTurnFrameComposer {

	private static final Color PAPER_BACK = new Color(0xF3, 0xEF, 0xE6);
	private static final int STRIP_WIDTH = 4;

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
		this.pageW = (int) Math.round(width * 960.0 / 1080.0);
		this.pageH = (int) Math.round(height * 1700.0 / 1920.0);
		this.centerX = width / 2.0;
		this.centerY = height / 2.0;
	}

	public int getWidth() { return width; }
	public int getHeight() { return height; }
	public int getPageW() { return pageW; }
	public int getPageH() { return pageH; }

	/** Prepare a background image: cover-crop, blur, darken. */
	public BufferedImage prepareBackground(BufferedImage src) {
		BufferedImage coverCrop = scaleToCover(src, width, height);
		BufferedImage blurred = cheapBlur(coverCrop);
		return darken(blurred, 0.45f);
	}

	/** Prepare a page image: fit inside page area with high quality. */
	public BufferedImage preparePage(BufferedImage src) {
		return scaleToFit(src, pageW, pageH);
	}

	/** Render a hold frame with gentle zoom. */
	public void renderHoldFrame(Graphics2D g, BufferedImage bg, BufferedImage page, double progress) {
		g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
		g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
		g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);

		g.drawImage(bg, 0, 0, null);

		double scale = 1.0 + 0.035 * smoothstep(progress);
		drawFlatPageWithShadow(g, page, scale);
	}

	/** Get the scale factor at end of hold (for turn continuity). */
	public double getEndHoldScale() {
		return 1.035;
	}

	/** Render a page-turn transition frame. */
	public void renderTurnFrame(Graphics2D g,
			BufferedImage currentBg, BufferedImage nextBg,
			BufferedImage currentPage, BufferedImage nextPage,
			double p) {
		g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
		g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
		g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);

		double easedP = easeInOutCubic(p);
		double theta = easedP * Math.PI;

		// Cross-fade backgrounds
		g.drawImage(currentBg, 0, 0, null);
		if (easedP > 0) {
			Composite oldComp = g.getComposite();
			g.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER, (float) easedP));
			g.drawImage(nextBg, 0, 0, null);
			g.setComposite(oldComp);
		}

		// Draw next page flat underneath at scale 1.0 (its own size)
		drawFlatPageWithShadow(g, nextPage, 1.0);

		int curW = currentPage.getWidth();
		int curH = currentPage.getHeight();
		int nextW = nextPage.getWidth();
		int nextH = nextPage.getHeight();

		// Turning page uses end-hold scale for continuity
		double turnScale = getEndHoldScale();
		double displayedW = curW * turnScale;
		double displayedH = curH * turnScale;

		// Shadow on next page near spine (uses next page's own dims)
		double sinTheta = Math.sin(theta);
		if (sinTheta > 0.01) {
			double spineX = centerX - nextW / 2.0;
			double shadowWidth = nextW * 0.35 * sinTheta;
			float shadowAlpha = (float) (0.35 * sinTheta);
			for (int sx = 0; sx < (int) shadowWidth; sx++) {
				float a = shadowAlpha * (1.0f - (float) sx / (float) shadowWidth);
				g.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER, a));
				g.setColor(Color.BLACK);
				g.fillRect((int) (spineX + sx), (int) (centerY - nextH / 2.0), 1, nextH);
			}
			g.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER, 1.0f));
		}

		// Draw turning page as vertical strips using current page's own dimensions
		double cosTheta = Math.cos(theta);
		double spineX = centerX - displayedW / 2.0;
		boolean frontSide = theta < Math.PI / 2.0;

		for (int x = 0; x < curW; x += STRIP_WIDTH) {
			int stripSrcW = Math.min(STRIP_WIDTH, curW - x);
			if (stripSrcW <= 0) continue;
			double xDisplayed = x * turnScale;
			double screenX = spineX + xDisplayed * cosTheta;
			double dx = STRIP_WIDTH * turnScale * Math.abs(cosTheta);
			int drawW = (int) Math.max(1, dx) + 1;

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
			} else {
				AffineTransform tx = new AffineTransform();
				tx.translate(screenX, stripY);
				tx.scale(drawW / (double) stripSrcW, stripDestH / curH);
				g.setTransform(tx);
				g.setColor(PAPER_BACK);
				g.fillRect(0, 0, stripSrcW, curH);

				int mirrorX = curW - x - stripSrcW;
				if (mirrorX >= 0 && mirrorX + stripSrcW <= curW) {
					BufferedImage strip = currentPage.getSubimage(mirrorX, 0, stripSrcW, curH);
					Composite oldComp = g.getComposite();
					g.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER, 0.12f));
					g.drawImage(strip, 0, 0, null);
					g.setComposite(oldComp);
				}

				float darkAlpha = (float) (0.25 * sinTheta);
				g.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER, darkAlpha));
				g.setColor(Color.BLACK);
				g.fillRect(0, 0, stripSrcW, curH);
				g.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER, 1.0f));
			}
		}

		g.setTransform(new AffineTransform());
	}

	/**
	 * Draw a page at its own fitted size, centered, with soft drop shadow behind it.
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

	private static double smoothstep(double t) {
		t = Math.max(0, Math.min(1, t));
		return t * t * (3 - 2 * t);
	}

	private static double easeInOutCubic(double t) {
		t = Math.max(0, Math.min(1, t));
		return t < 0.5 ? 4 * t * t * t : 1 - Math.pow(-2 * t + 2, 3) / 2;
	}

	private static BufferedImage scaleToCover(BufferedImage src, int w, int h) {
		double scaleX = (double) w / src.getWidth();
		double scaleY = (double) h / src.getHeight();
		double scale = Math.max(scaleX, scaleY);
		int sw = (int) Math.round(w / scale);
		int sh = (int) Math.round(h / scale);
		int sx = (src.getWidth() - sw) / 2;
		int sy = (src.getHeight() - sh) / 2;
		BufferedImage result = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
		Graphics2D g = result.createGraphics();
		g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
		g.drawImage(src, 0, 0, w, h, sx, sy, sx + sw, sy + sh, null);
		g.dispose();
		return result;
	}

	private static BufferedImage scaleToFit(BufferedImage src, int maxW, int maxH) {
		double scaleX = (double) maxW / src.getWidth();
		double scaleY = (double) maxH / src.getHeight();
		double scale = Math.min(scaleX, scaleY);
		int w = (int) Math.round(src.getWidth() * scale);
		int h = (int) Math.round(src.getHeight() * scale);
		BufferedImage result = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
		Graphics2D g = result.createGraphics();
		g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
		g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
		g.drawImage(src, 0, 0, w, h, null);
		g.dispose();
		return result;
	}

	private static BufferedImage cheapBlur(BufferedImage src) {
		int smallW = Math.max(1, src.getWidth() / 16);
		int smallH = Math.max(1, src.getHeight() / 16);
		BufferedImage small = new BufferedImage(smallW, smallH, BufferedImage.TYPE_INT_RGB);
		Graphics2D gs = small.createGraphics();
		gs.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
		gs.drawImage(src, 0, 0, smallW, smallH, null);
		gs.dispose();

		BufferedImage result = new BufferedImage(src.getWidth(), src.getHeight(), BufferedImage.TYPE_INT_RGB);
		Graphics2D gr = result.createGraphics();
		gr.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
		gr.drawImage(small, 0, 0, src.getWidth(), src.getHeight(), null);
		gr.dispose();
		return result;
	}

	private static BufferedImage darken(BufferedImage src, float alpha) {
		BufferedImage result = new BufferedImage(src.getWidth(), src.getHeight(), BufferedImage.TYPE_INT_RGB);
		Graphics2D g = result.createGraphics();
		g.drawImage(src, 0, 0, null);
		g.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER, alpha));
		g.setColor(Color.BLACK);
		g.fillRect(0, 0, src.getWidth(), src.getHeight());
		g.dispose();
		return result;
	}
}