package com.expnai.relay.features.partners.mail;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.Locale;
import java.util.Optional;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

/**
 * Signs the per-recipient one-click unsubscribe link (RFC 8058) used in the List-Unsubscribe header.
 * Tokens do not expire: an unsubscribe link must keep working for as long as the email exists.
 */
@Service
public class OutreachUnsubscribeTokenService {

	public static final String PATH = "/api/public/outreach/unsubscribe/";

	private final byte[] signingKey;
	private final String publicApiUrl;

	public OutreachUnsubscribeTokenService(
			@Value("${jwt.secret:relay-dev-signing-secret}") String secret,
			@Value("${relay.public-api-url:}") String publicApiUrl) {
		String keySource = (secret == null || secret.isBlank()) ? "relay-dev-signing-secret" : secret.trim();
		this.signingKey = sha256(("outreach-unsubscribe:" + keySource).getBytes(StandardCharsets.UTF_8));
		String base = publicApiUrl == null ? "" : publicApiUrl.trim();
		while (base.endsWith("/")) {
			base = base.substring(0, base.length() - 1);
		}
		this.publicApiUrl = base;
	}

	public record Payload(long userId, String email) {
	}

	/** HTTPS one-click URL for this recipient, or null when RELAY_PUBLIC_API_URL is not set. */
	public String oneClickUrl(Long userId, String email) {
		if (userId == null || !StringUtils.hasText(email) || !publicApiUrl.startsWith("https://")) {
			return null;
		}
		return publicApiUrl + PATH + sign(userId, email);
	}

	public String sign(long userId, String email) {
		String payload = userId + ":" + email.trim().toLowerCase(Locale.ROOT);
		String encoded = Base64.getUrlEncoder().withoutPadding()
				.encodeToString(payload.getBytes(StandardCharsets.UTF_8));
		return encoded + "." + Base64.getUrlEncoder().withoutPadding().encodeToString(hmac(encoded));
	}

	public Optional<Payload> verify(String token) {
		if (!StringUtils.hasText(token)) {
			return Optional.empty();
		}
		int dot = token.indexOf('.');
		if (dot <= 0 || dot == token.length() - 1) {
			return Optional.empty();
		}
		String encoded = token.substring(0, dot);
		try {
			byte[] given = Base64.getUrlDecoder().decode(token.substring(dot + 1));
			if (!MessageDigest.isEqual(given, hmac(encoded))) {
				return Optional.empty();
			}
			String payload = new String(Base64.getUrlDecoder().decode(encoded), StandardCharsets.UTF_8);
			int sep = payload.indexOf(':');
			if (sep <= 0) {
				return Optional.empty();
			}
			long userId = Long.parseLong(payload.substring(0, sep));
			String email = payload.substring(sep + 1);
			return email.isBlank() ? Optional.empty() : Optional.of(new Payload(userId, email));
		}
		catch (IllegalArgumentException ex) {
			return Optional.empty();
		}
	}

	private byte[] hmac(String message) {
		try {
			Mac mac = Mac.getInstance("HmacSHA256");
			mac.init(new SecretKeySpec(signingKey, "HmacSHA256"));
			return mac.doFinal(message.getBytes(StandardCharsets.UTF_8));
		}
		catch (GeneralSecurityException ex) {
			throw new IllegalStateException("HMAC-SHA256 unavailable", ex);
		}
	}

	private static byte[] sha256(byte[] input) {
		try {
			return MessageDigest.getInstance("SHA-256").digest(input);
		}
		catch (GeneralSecurityException ex) {
			throw new IllegalStateException("SHA-256 unavailable", ex);
		}
	}
}
