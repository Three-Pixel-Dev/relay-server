package com.expnai.relay.features.whop.service;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.Optional;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseCookie;
import org.springframework.stereotype.Service;

import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Signs and verifies HttpOnly cookies for Whop buyer OAuth PKCE state and verified buyer sessions.
 * Keeps all credentials and tokens out of URLs and logs.
 */
@Service
public class WhopBuyerSessionService {

	public static final String OAUTH_COOKIE_NAME = "relay_whop_oauth";
	public static final String SESSION_COOKIE_NAME = "relay_whop_buyer";
	private static final String COOKIE_PATH = "/api/public/deliveries";
	private static final long OAUTH_TTL_SECONDS = 600L;
	private static final long SESSION_TTL_SECONDS = 3600L;
	private static final SecureRandom RANDOM = new SecureRandom();

	private final ObjectMapper objectMapper;
	private final byte[] signingKey;
	private final boolean secureCookies;

	public WhopBuyerSessionService(
			ObjectMapper objectMapper,
			@Value("${jwt.secret:relay-dev-signing-secret}") String secret,
			@Value("${relay.public-api-url:}") String publicApiUrl) {
		this.objectMapper = objectMapper;
		String keySource = (secret == null || secret.isBlank()) ? "relay-dev-signing-secret" : secret.trim();
		this.signingKey = sha256(("whop-buyer-session:" + keySource).getBytes(StandardCharsets.UTF_8));
		this.secureCookies = publicApiUrl != null && publicApiUrl.trim().toLowerCase().startsWith("https://");
	}

	public record OAuthStatePayload(String state, String codeVerifier, String deliveryToken, long expiresAtEpochSeconds) {
	}

	public record BuyerSessionPayload(String whopUserId, String deliveryToken, long expiresAtEpochSeconds) {
	}

	public String randomUrlSafeToken(int byteCount) {
		byte[] bytes = new byte[byteCount];
		RANDOM.nextBytes(bytes);
		return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
	}

	public String pkceChallengeS256(String codeVerifier) {
		byte[] digest = sha256(codeVerifier.getBytes(StandardCharsets.US_ASCII));
		return Base64.getUrlEncoder().withoutPadding().encodeToString(digest);
	}

	public ResponseCookie createOAuthStateCookie(String state, String codeVerifier, String deliveryToken) {
		OAuthStatePayload payload = new OAuthStatePayload(
				state, codeVerifier, deliveryToken, Instant.now().getEpochSecond() + OAUTH_TTL_SECONDS);
		return buildCookie(OAUTH_COOKIE_NAME, sign(payload), OAUTH_TTL_SECONDS);
	}

	public Optional<OAuthStatePayload> parseOAuthStateCookie(String cookieValue) {
		return verifyAndRead(cookieValue, OAuthStatePayload.class)
				.filter(p -> p.expiresAtEpochSeconds() > Instant.now().getEpochSecond())
				.filter(p -> p.state() != null && !p.state().isBlank())
				.filter(p -> p.codeVerifier() != null && !p.codeVerifier().isBlank())
				.filter(p -> p.deliveryToken() != null && !p.deliveryToken().isBlank());
	}

	public ResponseCookie clearOAuthStateCookie() {
		return buildCookie(OAUTH_COOKIE_NAME, "", 0L);
	}

	public ResponseCookie createBuyerSessionCookie(String whopUserId, String deliveryToken) {
		BuyerSessionPayload payload = new BuyerSessionPayload(
				whopUserId, deliveryToken, Instant.now().getEpochSecond() + SESSION_TTL_SECONDS);
		return buildCookie(SESSION_COOKIE_NAME, sign(payload), SESSION_TTL_SECONDS);
	}

	public Optional<BuyerSessionPayload> parseBuyerSessionCookie(String cookieValue, String expectedDeliveryToken) {
		if (expectedDeliveryToken == null || expectedDeliveryToken.isBlank()) {
			return Optional.empty();
		}
		return verifyAndRead(cookieValue, BuyerSessionPayload.class)
				.filter(p -> p.expiresAtEpochSeconds() > Instant.now().getEpochSecond())
				.filter(p -> p.whopUserId() != null && !p.whopUserId().isBlank())
				.filter(p -> constantTimeEquals(p.deliveryToken(), expectedDeliveryToken));
	}

	public ResponseCookie clearBuyerSessionCookie() {
		return buildCookie(SESSION_COOKIE_NAME, "", 0L);
	}

	public boolean constantTimeEquals(String a, String b) {
		if (a == null || b == null) {
			return false;
		}
		return MessageDigest.isEqual(
				a.getBytes(StandardCharsets.UTF_8),
				b.getBytes(StandardCharsets.UTF_8));
	}

	private ResponseCookie buildCookie(String name, String value, long maxAgeSeconds) {
		return ResponseCookie.from(name, value)
				.httpOnly(true)
				.secure(secureCookies)
				.sameSite("Lax")
				.path(COOKIE_PATH)
				.maxAge(maxAgeSeconds)
				.build();
	}

	private String sign(Object payload) {
		try {
			byte[] json = objectMapper.writeValueAsBytes(payload);
			String encoded = Base64.getUrlEncoder().withoutPadding().encodeToString(json);
			String sig = Base64.getUrlEncoder().withoutPadding().encodeToString(hmac(encoded));
			return encoded + "." + sig;
		}
		catch (Exception ex) {
			throw new IllegalStateException("Could not sign buyer delivery cookie", ex);
		}
	}

	private <T> Optional<T> verifyAndRead(String token, Class<T> type) {
		if (token == null || token.isBlank()) {
			return Optional.empty();
		}
		int dot = token.indexOf('.');
		if (dot <= 0 || dot >= token.length() - 1) {
			return Optional.empty();
		}
		String encoded = token.substring(0, dot);
		String providedSig = token.substring(dot + 1);
		try {
			byte[] expectedBytes = hmac(encoded);
			byte[] providedBytes = Base64.getUrlDecoder().decode(providedSig);
			if (!MessageDigest.isEqual(expectedBytes, providedBytes)) {
				return Optional.empty();
			}
			byte[] json = Base64.getUrlDecoder().decode(encoded);
			return Optional.ofNullable(objectMapper.readValue(json, type));
		}
		catch (Exception ex) {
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
