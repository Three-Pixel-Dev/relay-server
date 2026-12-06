package com.expnai.relay.features.promote.service;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.util.Base64;
import java.util.Optional;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Signs and verifies short-lived (10-minute TTL) HMAC-SHA256 tokens for provider-facing
 * grounded promo media fetches ({@code GET /api/public/promote/media/{token}}).
 * <p>
 * Payloads contain only non-secret identifiers ({@code productId}, {@code kind}, {@code targetId},
 * {@code expiresAtEpochSeconds}) and never expose raw credentials or broad storage paths.
 */
@Service
public class PromoteMediaTokenService {

	public static final String KIND_COVER = "cover";
	public static final String KIND_PAGE = "page";
	public static final Duration TOKEN_TTL = Duration.ofMinutes(10);
	public static final long TOKEN_TTL_SECONDS = TOKEN_TTL.toSeconds();

	private final ObjectMapper objectMapper;
	private final byte[] signingKey;
	private final Clock clock;

	@Autowired
	public PromoteMediaTokenService(
			ObjectMapper objectMapper,
			@Value("${jwt.secret:relay-dev-signing-secret}") String secret) {
		this(objectMapper, secret, Clock.systemUTC());
	}

	PromoteMediaTokenService(ObjectMapper objectMapper, String secret, Clock clock) {
		this.objectMapper = objectMapper;
		String keySource = (secret == null || secret.isBlank()) ? "relay-dev-signing-secret" : secret.trim();
		this.signingKey = sha256(("promote-media-token:" + keySource).getBytes(StandardCharsets.UTF_8));
		this.clock = clock != null ? clock : Clock.systemUTC();
	}

	public record MediaTokenPayload(
			long productId,
			String kind,
			long targetId,
			long expiresAtEpochSeconds
	) {
	}

	public String signCoverToken(long productId, int variantIndex) {
		if (productId <= 0 || variantIndex < 0) {
			throw new IllegalArgumentException("Invalid cover media token parameters.");
		}
		return sign(new MediaTokenPayload(
				productId,
				KIND_COVER,
				variantIndex,
				clock.instant().getEpochSecond() + TOKEN_TTL_SECONDS));
	}

	public String signPageToken(long productId, long sectionId) {
		if (productId <= 0 || sectionId <= 0) {
			throw new IllegalArgumentException("Invalid page media token parameters.");
		}
		return sign(new MediaTokenPayload(
				productId,
				KIND_PAGE,
				sectionId,
				clock.instant().getEpochSecond() + TOKEN_TTL_SECONDS));
	}

	/**
	 * Produces a stable, unguessable HMAC signature for a locally rendered promo MP4 so Reach
	 * platforms and the browser player can stream it across the 10-day schedule without enumerating IDs.
	 */
	public String signVideoAccessSig(long productId, long assetId) {
		if (productId <= 0 || assetId <= 0) {
			throw new IllegalArgumentException("Invalid promo video signature parameters.");
		}
		return Base64.getUrlEncoder().withoutPadding()
				.encodeToString(hmac("video:" + productId + ":" + assetId));
	}

	public boolean verifyVideoAccessSig(long productId, long assetId, String providedSig) {
		if (productId <= 0 || assetId <= 0 || providedSig == null || providedSig.isBlank()) {
			return false;
		}
		try {
			byte[] expected = hmac("video:" + productId + ":" + assetId);
			byte[] actual = Base64.getUrlDecoder().decode(providedSig.trim());
			return MessageDigest.isEqual(expected, actual);
		}
		catch (IllegalArgumentException ex) {
			return false;
		}
	}

	/**
	 * Verifies HMAC signature, payload shape, and strict expiry against the current clock.
	 */
	public Optional<MediaTokenPayload> verify(String token) {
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
			byte[] expectedSig = hmac(encoded);
			byte[] actualSig = Base64.getUrlDecoder().decode(providedSig);
			if (!MessageDigest.isEqual(expectedSig, actualSig)) {
				return Optional.empty();
			}
			byte[] json = Base64.getUrlDecoder().decode(encoded);
			MediaTokenPayload payload = objectMapper.readValue(json, MediaTokenPayload.class);
			if (payload == null) {
				return Optional.empty();
			}
			if (payload.productId() <= 0) {
				return Optional.empty();
			}
			if (KIND_COVER.equals(payload.kind())) {
				if (payload.targetId() < 0) {
					return Optional.empty();
				}
			}
			else if (KIND_PAGE.equals(payload.kind())) {
				if (payload.targetId() <= 0) {
					return Optional.empty();
				}
			}
			else {
				return Optional.empty();
			}
			long now = clock.instant().getEpochSecond();
			if (payload.expiresAtEpochSeconds() <= now) {
				return Optional.empty();
			}
			// Reject tokens with an implausibly far future expiry (> TTL + 60s skew).
			if (payload.expiresAtEpochSeconds() > now + TOKEN_TTL_SECONDS + 60L) {
				return Optional.empty();
			}
			return Optional.of(payload);
		}
		catch (Exception ex) {
			return Optional.empty();
		}
	}

	private String sign(MediaTokenPayload payload) {
		try {
			byte[] json = objectMapper.writeValueAsBytes(payload);
			String encoded = Base64.getUrlEncoder().withoutPadding().encodeToString(json);
			String sig = Base64.getUrlEncoder().withoutPadding().encodeToString(hmac(encoded));
			return encoded + "." + sig;
		}
		catch (Exception ex) {
			throw new IllegalStateException("Could not sign promote media token", ex);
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
