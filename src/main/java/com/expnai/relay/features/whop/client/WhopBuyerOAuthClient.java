package com.expnai.relay.features.whop.client;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import com.expnai.relay.common.exception.BadGatewayException;
import com.expnai.relay.common.exception.BusinessRuleException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Whop OAuth 2.1 + PKCE client for standalone buyer identity verification on Relay's delivery page.
 * Access tokens and client secrets are never logged or exposed in URLs.
 */
@Component
public class WhopBuyerOAuthClient {

	private static final Logger log = LoggerFactory.getLogger(WhopBuyerOAuthClient.class);

	private final ObjectMapper objectMapper;
	private final String oauthBaseUrl;
	private final String clientId;
	private final String clientSecret;
	private final String explicitRedirectUri;
	private final String publicApiUrl;
	private final String scopes;
	private final Duration timeout;
	private final HttpClient http;

	@Autowired
	public WhopBuyerOAuthClient(
			ObjectMapper objectMapper,
			@Value("${relay.whop.oauth-base-url:https://api.whop.com/oauth}") String oauthBaseUrl,
			@Value("${relay.whop.oauth-client-id:}") String clientId,
			@Value("${relay.whop.oauth-client-secret:}") String clientSecret,
			@Value("${relay.whop.oauth-redirect-uri:}") String explicitRedirectUri,
			@Value("${relay.public-api-url:}") String publicApiUrl,
			@Value("${relay.whop.oauth-scopes:openid profile email}") String scopes,
			@Value("${relay.whop.timeout-seconds:30}") int timeoutSeconds) {
		this.objectMapper = objectMapper;
		this.oauthBaseUrl = stripTrailingSlash(oauthBaseUrl);
		this.clientId = clientId == null ? "" : clientId.trim();
		this.clientSecret = clientSecret == null ? "" : clientSecret.trim();
		this.explicitRedirectUri = explicitRedirectUri == null ? "" : explicitRedirectUri.trim();
		this.publicApiUrl = stripTrailingSlash(publicApiUrl);
		this.scopes = scopes == null || scopes.isBlank() ? "openid profile email" : scopes.trim();
		this.timeout = Duration.ofSeconds(Math.max(5, timeoutSeconds));
		this.http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
	}

	public record VerifiedBuyer(String whopUserId, String email, String name) {
	}

	public boolean isConfigured() {
		return !clientId.isEmpty() && resolveRedirectUri() != null;
	}

	public String resolveRedirectUri() {
		if (!explicitRedirectUri.isEmpty()) {
			return explicitRedirectUri;
		}
		if (!publicApiUrl.isEmpty() && publicApiUrl.startsWith("http")) {
			return publicApiUrl + "/api/public/deliveries/oauth/callback";
		}
		return null;
	}

	public String buildAuthorizationUrl(String state, String codeChallenge, String nonce) {
		String redirectUri = resolveRedirectUri();
		if (clientId.isEmpty() || redirectUri == null) {
			throw new BusinessRuleException("Whop buyer sign-in is not configured on this server.");
		}
		return oauthBaseUrl + "/authorize"
				+ "?client_id=" + enc(clientId)
				+ "&redirect_uri=" + enc(redirectUri)
				+ "&response_type=code"
				+ "&scope=" + enc(scopes)
				+ "&code_challenge=" + enc(codeChallenge)
				+ "&code_challenge_method=S256"
				+ "&state=" + enc(state)
				+ "&nonce=" + enc(nonce);
	}

	public VerifiedBuyer exchangeCodeForBuyer(String code, String codeVerifier) {
		String redirectUri = resolveRedirectUri();
		if (clientId.isEmpty() || redirectUri == null) {
			throw new BusinessRuleException("Whop buyer sign-in is not configured on this server.");
		}
		if (code == null || code.isBlank() || codeVerifier == null || codeVerifier.isBlank()) {
			throw new BusinessRuleException("Missing Whop sign-in code.");
		}

		StringBuilder form = new StringBuilder();
		form.append("grant_type=authorization_code")
				.append("&client_id=").append(enc(clientId))
				.append("&code=").append(enc(code.trim()))
				.append("&redirect_uri=").append(enc(redirectUri))
				.append("&code_verifier=").append(enc(codeVerifier.trim()));
		if (!clientSecret.isEmpty()) {
			form.append("&client_secret=").append(enc(clientSecret));
		}

		JsonNode tokenNode = sendFormPost("/token", form.toString());
		String accessToken = text(tokenNode, "access_token");
		if (accessToken == null) {
			throw new BadGatewayException("Whop sign-in did not return an access token.");
		}

		JsonNode userNode = sendBearerGet("/userinfo", accessToken);
		String userId = text(userNode, "sub");
		if (userId == null) {
			userId = text(userNode, "id");
		}
		if (userId == null) {
			throw new BadGatewayException("Whop sign-in did not return a buyer user ID.");
		}
		String email = text(userNode, "email");
		String name = text(userNode, "name");
		if (name == null) {
			name = text(userNode, "preferred_username");
		}
		return new VerifiedBuyer(userId, email, name);
	}

	private JsonNode sendFormPost(String path, String formBody) {
		try {
			HttpRequest request = HttpRequest.newBuilder()
					.uri(URI.create(oauthBaseUrl + path))
					.timeout(timeout)
					.header("Content-Type", "application/x-www-form-urlencoded")
					.header("Accept", "application/json")
					.POST(HttpRequest.BodyPublishers.ofString(formBody, StandardCharsets.UTF_8))
					.build();
			HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
			int status = response.statusCode();
			if (status < 200 || status >= 300) {
				log.warn("Whop OAuth POST {} failed with HTTP {}", path, status);
				throw new BadGatewayException("Whop sign-in token exchange failed (HTTP " + status + ").");
			}
			return objectMapper.readTree(response.body() == null ? "{}" : response.body());
		}
		catch (BadGatewayException ex) {
			throw ex;
		}
		catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			throw new BadGatewayException("Whop sign-in was interrupted.");
		}
		catch (IOException | RuntimeException ex) {
			log.warn("Whop OAuth POST {} failed: {}", path, ex.getClass().getSimpleName());
			throw new BadGatewayException("Could not reach Whop sign-in service.");
		}
	}

	private JsonNode sendBearerGet(String path, String accessToken) {
		try {
			HttpRequest request = HttpRequest.newBuilder()
					.uri(URI.create(oauthBaseUrl + path))
					.timeout(timeout)
					.header("Authorization", "Bearer " + accessToken)
					.header("Accept", "application/json")
					.GET()
					.build();
			HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
			int status = response.statusCode();
			if (status < 200 || status >= 300) {
				log.warn("Whop OAuth GET {} failed with HTTP {}", path, status);
				throw new BadGatewayException("Could not read buyer profile from Whop (HTTP " + status + ").");
			}
			return objectMapper.readTree(response.body() == null ? "{}" : response.body());
		}
		catch (BadGatewayException ex) {
			throw ex;
		}
		catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			throw new BadGatewayException("Whop sign-in was interrupted.");
		}
		catch (IOException | RuntimeException ex) {
			log.warn("Whop OAuth GET {} failed: {}", path, ex.getClass().getSimpleName());
			throw new BadGatewayException("Could not reach Whop buyer profile endpoint.");
		}
	}

	private static String enc(String raw) {
		return URLEncoder.encode(raw, StandardCharsets.UTF_8);
	}

	private static String text(JsonNode node, String field) {
		JsonNode value = node == null ? null : node.get(field);
		if (value == null || value.isNull() || !value.isValueNode()) {
			return null;
		}
		String text = value.asText();
		return text == null || text.isBlank() ? null : text.trim();
	}

	private static String stripTrailingSlash(String url) {
		String trimmed = url == null ? "" : url.trim();
		return trimmed.endsWith("/") ? trimmed.substring(0, trimmed.length() - 1) : trimmed;
	}
}
