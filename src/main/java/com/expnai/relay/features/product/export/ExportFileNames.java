package com.expnai.relay.features.product.export;

import java.nio.charset.StandardCharsets;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class ExportFileNames {

	private static final Pattern TRAILING_VERSION = Pattern.compile("^(.+)-v\\d+$");
	private static final char[] HEX = "0123456789ABCDEF".toCharArray();

	private ExportFileNames() {
	}

	public static String downloadName(String storedFileName) {
		if (storedFileName == null || storedFileName.isEmpty()) {
			return storedFileName;
		}
		int dot = storedFileName.lastIndexOf('.');
		if (dot <= 0 || dot == storedFileName.length() - 1) {
			return storedFileName;
		}
		String base = storedFileName.substring(0, dot);
		String ext = storedFileName.substring(dot);
		Matcher matcher = TRAILING_VERSION.matcher(base);
		if (!matcher.matches()) {
			return storedFileName;
		}
		String stripped = matcher.group(1);
		if (stripped.isBlank()) {
			return storedFileName;
		}
		return stripped + ext;
	}

	public static String contentDisposition(String storedFileName) {
		String name = downloadName(storedFileName);
		if (name == null || name.isBlank()) {
			name = "download";
		}
		String sanitized = name.replace("\r", "").replace("\n", "");
		if (sanitized.isBlank()) {
			sanitized = "download";
		}
		String plainEscaped = sanitized.replace("\\", "\\\\").replace("\"", "\\\"");
		String rfc5987 = encodeRfc5987(sanitized);
		return "attachment; filename=\"" + plainEscaped + "\"; filename*=UTF-8''" + rfc5987;
	}

	private static String encodeRfc5987(String value) {
		byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
		StringBuilder sb = new StringBuilder(bytes.length * 2);
		for (byte b : bytes) {
			int unsigned = b & 0xFF;
			if (isRfc5987AttrChar(unsigned)) {
				sb.append((char) unsigned);
			}
			else {
				sb.append('%');
				sb.append(HEX[(unsigned >>> 4) & 0x0F]);
				sb.append(HEX[unsigned & 0x0F]);
			}
		}
		return sb.toString();
	}

	private static boolean isRfc5987AttrChar(int c) {
		return (c >= 'a' && c <= 'z')
				|| (c >= 'A' && c <= 'Z')
				|| (c >= '0' && c <= '9')
				|| c == '!' || c == '#' || c == '$' || c == '&'
				|| c == '+' || c == '-' || c == '.' || c == '^'
				|| c == '_' || c == '`' || c == '|' || c == '~';
	}
}
