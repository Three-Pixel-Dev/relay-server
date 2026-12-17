package com.expnai.relay.features.promote.render.runtime;

import java.awt.Color;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.Locale;

import com.expnai.relay.features.ai.BrandingLlmService;
import com.expnai.relay.features.ai.BrandingLlmService.BrandPalette;

/**
 * Resolved Java2D colour theme for flip-through Shorts derived from a product's {@link BrandPalette}.
 * Guarantees dark background gradient stops with strong WCAG contrast against white pages and near-white text.
 */
public record BrandVisualTheme(
		Color paperBg,
		Color ink,
		Color accent,
		Color tint,
		Color muted,
		Color bgTop,
		Color bgBottom,
		Color accentBar,
		Color textColor
) {

	public static final Color DEFAULT_TEXT_COLOR = new Color(0xF8, 0xF9, 0xFA);
	public static final double MAX_TOP_LUMINANCE = 0.045;
	public static final double MAX_BOTTOM_LUMINANCE = 0.095;

	private static final Color FALLBACK_PAPER = new Color(0xF4, 0xF1, 0xEA);
	private static final Color FALLBACK_INK = new Color(0x25, 0x26, 0x2B);
	private static final Color FALLBACK_ACCENT = new Color(0x8A, 0x3B, 0x2E);
	private static final Color FALLBACK_TINT = new Color(0xDC, 0xCD, 0xBF);
	private static final Color FALLBACK_MUTED = new Color(0x5F, 0x61, 0x68);

	public static BrandVisualTheme fromPalette(BrandPalette palette) {
		BrandPalette effective = (palette != null && palette.cols() != null && !palette.cols().isEmpty())
				? palette
				: BrandingLlmService.housePalette(0);
		List<String> cols = effective.cols();

		Color paperBg = parseHex(colorAt(cols, 0), FALLBACK_PAPER);
		Color ink = parseHex(colorAt(cols, 1), FALLBACK_INK);
		Color accent = parseHex(colorAt(cols, 2), FALLBACK_ACCENT);
		Color tint = parseHex(colorAt(cols, 3), FALLBACK_TINT);
		Color muted = parseHex(colorAt(cols, 4), FALLBACK_MUTED);

		// Deep ink-tinted top colour and slightly lighter accent-warmed bottom colour.
		Color rawTop = blend(ink, accent, 0.10);
		Color bgTop = clampMaxLuminance(rawTop, MAX_TOP_LUMINANCE);

		Color rawBottom = blend(ink, accent, 0.24);
		Color bgBottom = clampMaxLuminance(rawBottom, MAX_BOTTOM_LUMINANCE);
		bgBottom = ensureGradientLift(bgTop, bgBottom, accent);

		Color accentBar = relativeLuminance(accent) < 0.12
				? blend(accent, Color.WHITE, 0.32)
				: accent;

		return new BrandVisualTheme(
				paperBg, ink, accent, tint, muted,
				bgTop, bgBottom, accentBar, DEFAULT_TEXT_COLOR);
	}

	/**
	 * Formats a listing price and optional ISO currency code for the end card.
	 * Uses currency symbol for USD/EUR/GBP, otherwise {@code "9.99 CAD"}.
	 * Returns {@code null} when price is absent or non-positive.
	 */
	public static String formatPrice(BigDecimal price, String currency) {
		if (price == null || price.signum() <= 0) {
			return null;
		}
		String amount = price.setScale(2, RoundingMode.HALF_UP).toPlainString();
		String code = (currency == null || currency.isBlank())
				? "USD"
				: currency.trim().toUpperCase(Locale.ROOT);
		return switch (code) {
			case "USD" -> "$" + amount;
			case "EUR" -> "€" + amount;
			case "GBP" -> "£" + amount;
			default -> amount + " " + code;
		};
	}

	/** WCAG 2.x relative luminance in [0.0, 1.0]. */
	public static double relativeLuminance(Color c) {
		double r = linearizeChannel(c.getRed() / 255.0);
		double g = linearizeChannel(c.getGreen() / 255.0);
		double b = linearizeChannel(c.getBlue() / 255.0);
		return 0.2126 * r + 0.7152 * g + 0.0722 * b;
	}

	/** WCAG 2.x contrast ratio in [1.0, 21.0]. */
	public static double contrastRatio(Color a, Color b) {
		double la = relativeLuminance(a);
		double lb = relativeLuminance(b);
		double lighter = Math.max(la, lb);
		double darker = Math.min(la, lb);
		return (lighter + 0.05) / (darker + 0.05);
	}

	public static Color parseHex(String hex, Color fallback) {
		if (hex == null || hex.isBlank()) {
			return fallback;
		}
		String s = hex.trim();
		if (s.startsWith("#")) {
			s = s.substring(1);
		}
		try {
			if (s.length() == 3) {
				int r = Integer.parseInt(s.substring(0, 1), 16) * 17;
				int g = Integer.parseInt(s.substring(1, 2), 16) * 17;
				int b = Integer.parseInt(s.substring(2, 3), 16) * 17;
				return new Color(r, g, b);
			}
			if (s.length() == 6) {
				int rgb = Integer.parseInt(s, 16);
				return new Color((rgb >> 16) & 0xFF, (rgb >> 8) & 0xFF, rgb & 0xFF);
			}
		}
		catch (NumberFormatException ignored) {
		}
		return fallback;
	}

	private static String colorAt(List<String> cols, int index) {
		return (cols != null && index >= 0 && index < cols.size()) ? cols.get(index) : null;
	}

	private static Color clampMaxLuminance(Color color, double maxLuminance) {
		if (relativeLuminance(color) <= maxLuminance) {
			return color;
		}
		// Binary search RGB scale factor in [0, 1] preserving hue while capping luminance.
		double lo = 0.0;
		double hi = 1.0;
		Color best = Color.BLACK;
		for (int i = 0; i < 18; i++) {
			double mid = (lo + hi) * 0.5;
			Color candidate = scaleRgb(color, mid);
			if (relativeLuminance(candidate) <= maxLuminance) {
				best = candidate;
				lo = mid;
			}
			else {
				hi = mid;
			}
		}
		return best;
	}

	private static Color ensureGradientLift(Color bgTop, Color bgBottom, Color accent) {
		double topLum = relativeLuminance(bgTop);
		double botLum = relativeLuminance(bgBottom);
		if (botLum >= topLum + 0.014 && botLum <= MAX_BOTTOM_LUMINANCE) {
			return bgBottom;
		}
		// Gently lift the bottom stop toward a warm/cool subtle lighter shade while staying within luminance cap.
		Color liftTarget = relativeLuminance(accent) > 0.08
				? blend(accent, Color.WHITE, 0.25)
				: new Color(0x4A, 0x52, 0x62);
		Color candidate = bgBottom;
		for (int step = 1; step <= 8; step++) {
			double alpha = step * 0.06;
			Color mixed = blend(bgTop, liftTarget, alpha);
			double lum = relativeLuminance(mixed);
			if (lum <= MAX_BOTTOM_LUMINANCE) {
				candidate = mixed;
				if (lum >= topLum + 0.016) {
					return candidate;
				}
			}
		}
		return clampMaxLuminance(candidate, MAX_BOTTOM_LUMINANCE);
	}

	private static Color scaleRgb(Color c, double factor) {
		int r = clampByte((int) Math.round(c.getRed() * factor));
		int g = clampByte((int) Math.round(c.getGreen() * factor));
		int b = clampByte((int) Math.round(c.getBlue() * factor));
		return new Color(r, g, b);
	}

	static Color blend(Color a, Color b, double ratioB) {
		double t = Math.max(0.0, Math.min(1.0, ratioB));
		int r = clampByte((int) Math.round(a.getRed() * (1.0 - t) + b.getRed() * t));
		int g = clampByte((int) Math.round(a.getGreen() * (1.0 - t) + b.getGreen() * t));
		int bl = clampByte((int) Math.round(a.getBlue() * (1.0 - t) + b.getBlue() * t));
		return new Color(r, g, bl);
	}

	private static double linearizeChannel(double c) {
		return c <= 0.03928 ? c / 12.92 : Math.pow((c + 0.055) / 1.055, 2.4);
	}

	private static int clampByte(int v) {
		return Math.max(0, Math.min(255, v));
	}
}
