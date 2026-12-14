package com.expnai.relay.features.product.ingest;

import java.util.regex.Pattern;

public final class ColorDescriber {

	private static final Pattern HEX6 = Pattern.compile("^#[0-9a-fA-F]{6}$");
	private static final Pattern HEX3 = Pattern.compile("^#[0-9a-fA-F]{3}$");

	private ColorDescriber() {
	}

	public static String describe(String hex) {
		if (hex == null) {
			return "neutral";
		}
		String trimmed = hex.trim();
		int rInt;
		int gInt;
		int bInt;
		if (HEX6.matcher(trimmed).matches()) {
			rInt = Integer.parseInt(trimmed.substring(1, 3), 16);
			gInt = Integer.parseInt(trimmed.substring(3, 5), 16);
			bInt = Integer.parseInt(trimmed.substring(5, 7), 16);
		}
		else if (HEX3.matcher(trimmed).matches()) {
			rInt = Integer.parseInt(trimmed.substring(1, 2), 16) * 17;
			gInt = Integer.parseInt(trimmed.substring(2, 3), 16) * 17;
			bInt = Integer.parseInt(trimmed.substring(3, 4), 16) * 17;
		}
		else {
			return "neutral";
		}

		double r = rInt / 255.0;
		double g = gInt / 255.0;
		double b = bInt / 255.0;

		double max = Math.max(r, Math.max(g, b));
		double min = Math.min(r, Math.min(g, b));
		double l = (max + min) / 2.0;
		double d = max - min;
		double s;
		double h;

		if (d == 0.0) {
			s = 0.0;
			h = 0.0;
		}
		else {
			s = l > 0.5 ? d / (2.0 - max - min) : d / (max + min);
			if (max == r) {
				h = ((g - b) / d + (g < b ? 6.0 : 0.0)) * 60.0;
			}
			else if (max == g) {
				h = ((b - r) / d + 2.0) * 60.0;
			}
			else {
				h = ((r - g) / d + 4.0) * 60.0;
			}
		}

		if (l >= 0.92) {
			return (s < 0.05 && l > 0.97) ? "white" : "off-white";
		}
		if (l <= 0.12) {
			return "near-black";
		}
		if (s < 0.12) {
			if (l >= 0.72) {
				return "light grey";
			}
			if (l <= 0.40) {
				return "charcoal";
			}
			return "grey";
		}

		String hueName = hueName(h);
		if (l > 0.75) {
			return "pale " + hueName;
		}
		if (l < 0.30) {
			return "deep " + hueName;
		}
		if (s > 0.70 && l > 0.35 && l < 0.65) {
			return "vivid " + hueName;
		}
		return hueName;
	}

	private static String hueName(double h) {
		double deg = ((h % 360.0) + 360.0) % 360.0;
		if (deg < 10.0 || deg >= 355.0) {
			return "red";
		}
		if (deg < 22.0) {
			return "red-orange";
		}
		if (deg < 36.0) {
			return "orange";
		}
		if (deg < 48.0) {
			return "amber";
		}
		if (deg < 66.0) {
			return "yellow";
		}
		if (deg < 95.0) {
			return "lime";
		}
		if (deg < 155.0) {
			return "green";
		}
		if (deg < 178.0) {
			return "teal";
		}
		if (deg < 195.0) {
			return "cyan";
		}
		if (deg < 215.0) {
			return "sky blue";
		}
		if (deg < 245.0) {
			return "blue";
		}
		if (deg < 265.0) {
			return "indigo";
		}
		if (deg < 280.0) {
			return "violet";
		}
		if (deg < 295.0) {
			return "purple";
		}
		if (deg < 325.0) {
			return "magenta";
		}
		if (deg < 345.0) {
			return "pink";
		}
		return "crimson";
	}
}
