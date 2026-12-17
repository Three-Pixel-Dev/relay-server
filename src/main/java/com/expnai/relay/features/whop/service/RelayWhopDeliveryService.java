package com.expnai.relay.features.whop.service;

import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.util.HtmlUtils;

import com.expnai.relay.common.exception.ResourceNotFoundException;
import com.expnai.relay.common.security.CredentialEncryptionService;
import com.expnai.relay.domain.entity.RelayBrand;
import com.expnai.relay.domain.entity.RelayProduct;
import com.expnai.relay.domain.entity.RelayProductFile;
import com.expnai.relay.domain.entity.RelayServiceConnection;
import com.expnai.relay.domain.entity.RelayWhopProduct;
import com.expnai.relay.domain.enums.RelayServiceStatus;
import com.expnai.relay.domain.repository.RelayBrandRepository;
import com.expnai.relay.domain.repository.RelayProductFileRepository;
import com.expnai.relay.domain.repository.RelayServiceConnectionRepository;
import com.expnai.relay.domain.repository.RelayWhopProductRepository;
import com.expnai.relay.features.product.export.ExportFileNames;
import com.expnai.relay.features.product.storage.FileStorageService;
import com.expnai.relay.features.whop.client.WhopApiClient;
import com.expnai.relay.features.whop.client.WhopApiClient.WhopUserAccess;
import com.expnai.relay.features.whop.client.WhopBuyerOAuthClient;
import com.expnai.relay.features.whop.client.WhopBuyerOAuthClient.VerifiedBuyer;
import com.expnai.relay.features.whop.service.WhopBuyerSessionService.BuyerSessionPayload;
import com.expnai.relay.features.whop.service.WhopBuyerSessionService.OAuthStatePayload;

import lombok.RequiredArgsConstructor;

/**
 * Serves a product's export files only to buyers whose Whop identity and active product entitlement
 * are verified server-side.
 * <p>
 * The {@code deliveryToken} in {@code /api/public/deliveries/{token}} acts strictly as a product
 * locator slug (preserving compatibility with existing buyer links), never as authorization.
 */
@Service
@RequiredArgsConstructor
public class RelayWhopDeliveryService {

	private static final Logger log = LoggerFactory.getLogger(RelayWhopDeliveryService.class);

	private final RelayWhopProductRepository whopProductRepository;
	private final RelayProductFileRepository productFileRepository;
	private final RelayBrandRepository brandRepository;
	private final RelayServiceConnectionRepository connectionRepository;
	private final CredentialEncryptionService credentialEncryptionService;
	private final FileStorageService fileStorageService;
	private final WhopApiClient whopApiClient;
	private final WhopBuyerOAuthClient oauthClient;
	private final WhopBuyerSessionService sessionService;

	private enum AccessOutcome {
		GRANTED,
		DENIED,
		UNAVAILABLE
	}

	@Transactional(readOnly = true)
	public ResponseEntity<String> page(String deliveryToken, String buyerSessionCookie) {
		RelayWhopProduct whop = requireDelivery(deliveryToken);
		String title = resolveProductTitle(whop.getProduct());

		if (!oauthClient.isConfigured()) {
			return htmlResponse(HttpStatus.SERVICE_UNAVAILABLE, renderUnavailablePage(
					title,
					"Buyer verification is not configured on this server yet.",
					"Contact the seller with your Whop receipt ID so they can enable Whop buyer sign-in or assist with access.",
					null));
		}

		Optional<BuyerSessionPayload> session = sessionService.parseBuyerSessionCookie(buyerSessionCookie, deliveryToken);
		if (session.isEmpty()) {
			return htmlResponse(HttpStatus.OK, renderSignInPage(title, deliveryToken, whop.getCheckoutUrl()));
		}

		AccessOutcome outcome = verifyBuyerEntitlement(whop, session.get().whopUserId());
		if (outcome == AccessOutcome.UNAVAILABLE) {
			return htmlResponse(HttpStatus.SERVICE_UNAVAILABLE, renderUnavailablePage(
					title,
					"We could not verify your Whop purchase right now.",
					"Please try again in a moment. If the issue persists, contact the seller with your Whop receipt ID.",
					"/api/public/deliveries/" + deliveryToken));
		}
		if (outcome == AccessOutcome.DENIED) {
			return htmlResponse(HttpStatus.FORBIDDEN, renderAccessDeniedPage(title, deliveryToken, whop.getCheckoutUrl()));
		}

		List<RelayProductFile> files = productFileRepository.findByProductIdOrderByIdAsc(whop.getProduct().getId());
		return htmlResponse(HttpStatus.OK, renderDownloadsPage(title, deliveryToken, files));
	}

	@Transactional(readOnly = true)
	public ResponseEntity<String> startBuyerAuth(String deliveryToken) {
		RelayWhopProduct whop = requireDelivery(deliveryToken);
		String title = resolveProductTitle(whop.getProduct());
		if (!oauthClient.isConfigured()) {
			return htmlResponse(HttpStatus.SERVICE_UNAVAILABLE, renderUnavailablePage(
					title,
					"Buyer sign-in is not configured on this server yet.",
					"Contact the seller with your Whop receipt ID for assistance.",
					null));
		}

		String state = sessionService.randomUrlSafeToken(24);
		String codeVerifier = sessionService.randomUrlSafeToken(32);
		String codeChallenge = sessionService.pkceChallengeS256(codeVerifier);
		String nonce = sessionService.randomUrlSafeToken(16);
		String authorizeUrl = oauthClient.buildAuthorizationUrl(state, codeChallenge, nonce);
		ResponseCookie stateCookie = sessionService.createOAuthStateCookie(state, codeVerifier, deliveryToken);

		return ResponseEntity.status(HttpStatus.FOUND)
				.location(URI.create(authorizeUrl))
				.header(HttpHeaders.SET_COOKIE, stateCookie.toString())
				.header(HttpHeaders.CACHE_CONTROL, "no-store")
				.build();
	}

	@Transactional(readOnly = true)
	public ResponseEntity<String> completeBuyerAuth(
			String code,
			String state,
			String error,
			String oauthStateCookie) {
		Optional<OAuthStatePayload> pending = sessionService.parseOAuthStateCookie(oauthStateCookie);
		ResponseCookie clearState = sessionService.clearOAuthStateCookie();

		if (error != null && !error.isBlank()) {
			String retryUrl = pending.map(p -> "/api/public/deliveries/" + p.deliveryToken()).orElse(null);
			return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
					.contentType(MediaType.TEXT_HTML)
					.header(HttpHeaders.SET_COOKIE, clearState.toString())
					.header(HttpHeaders.CACHE_CONTROL, "no-store")
					.header("X-Robots-Tag", "noindex")
					.body(renderUnavailablePage(
							"Sign-in cancelled",
							"Whop sign-in was cancelled or denied.",
							"Sign in with the Whop account you used at checkout to unlock your files.",
							retryUrl));
		}

		if (pending.isEmpty() || !sessionService.constantTimeEquals(pending.get().state(), state)
				|| code == null || code.isBlank()) {
			return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
					.contentType(MediaType.TEXT_HTML)
					.header(HttpHeaders.SET_COOKIE, clearState.toString())
					.header(HttpHeaders.CACHE_CONTROL, "no-store")
					.header("X-Robots-Tag", "noindex")
					.body(renderUnavailablePage(
							"Sign-in expired",
							"Your Whop sign-in session expired or could not be verified.",
							"Return to your delivery link and try signing in again.",
							null));
		}

		OAuthStatePayload payload = pending.get();
		RelayWhopProduct whop = requireDelivery(payload.deliveryToken());
		String title = resolveProductTitle(whop.getProduct());

		VerifiedBuyer buyer;
		try {
			buyer = oauthClient.exchangeCodeForBuyer(code, payload.codeVerifier());
		}
		catch (RuntimeException ex) {
			log.warn("Whop buyer OAuth exchange failed: {}", ex.getMessage());
			return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
					.contentType(MediaType.TEXT_HTML)
					.header(HttpHeaders.SET_COOKIE, clearState.toString())
					.header(HttpHeaders.CACHE_CONTROL, "no-store")
					.header("X-Robots-Tag", "noindex")
					.body(renderUnavailablePage(
							title,
							"Could not complete Whop sign-in right now.",
							"Please try again in a moment. If the problem continues, contact the seller with your Whop receipt ID.",
							"/api/public/deliveries/" + payload.deliveryToken()));
		}

		ResponseCookie sessionCookie = sessionService.createBuyerSessionCookie(buyer.whopUserId(), payload.deliveryToken());
		return ResponseEntity.status(HttpStatus.FOUND)
				.location(URI.create("/api/public/deliveries/" + payload.deliveryToken()))
				.header(HttpHeaders.SET_COOKIE, clearState.toString())
				.header(HttpHeaders.SET_COOKIE, sessionCookie.toString())
				.header(HttpHeaders.CACHE_CONTROL, "no-store")
				.build();
	}

	public ResponseEntity<Void> logout(String deliveryToken) {
		requireDelivery(deliveryToken);
		ResponseCookie clearSession = sessionService.clearBuyerSessionCookie();
		return ResponseEntity.status(HttpStatus.FOUND)
				.location(URI.create("/api/public/deliveries/" + deliveryToken))
				.header(HttpHeaders.SET_COOKIE, clearSession.toString())
				.header(HttpHeaders.CACHE_CONTROL, "no-store")
				.build();
	}

	@Transactional(readOnly = true)
	public ResponseEntity<Resource> file(String deliveryToken, Long fileId, String buyerSessionCookie) {
		RelayWhopProduct whop = requireDelivery(deliveryToken);
		if (!oauthClient.isConfigured()) {
			return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
					.header(HttpHeaders.CACHE_CONTROL, "no-store")
					.build();
		}

		Optional<BuyerSessionPayload> session = sessionService.parseBuyerSessionCookie(buyerSessionCookie, deliveryToken);
		if (session.isEmpty()) {
			return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
					.header(HttpHeaders.CACHE_CONTROL, "no-store")
					.build();
		}

		AccessOutcome outcome = verifyBuyerEntitlement(whop, session.get().whopUserId());
		if (outcome == AccessOutcome.UNAVAILABLE) {
			return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
					.header(HttpHeaders.CACHE_CONTROL, "no-store")
					.build();
		}
		if (outcome == AccessOutcome.DENIED) {
			return ResponseEntity.status(HttpStatus.FORBIDDEN)
					.header(HttpHeaders.CACHE_CONTROL, "no-store")
					.build();
		}

		RelayProductFile file = productFileRepository.findByIdAndProductId(fileId, whop.getProduct().getId())
				.orElseThrow(() -> new ResourceNotFoundException("File not found"));
		Path path = fileStorageService.resolvePath(file.getUrl());
		if (!Files.exists(path) || !Files.isRegularFile(path)) {
			throw new ResourceNotFoundException("File not found");
		}
		return ResponseEntity.ok()
				.contentType(mediaType(file.getFileType()))
				.header(HttpHeaders.CONTENT_DISPOSITION,
						ExportFileNames.contentDisposition(path.getFileName().toString()))
				.header(HttpHeaders.CACHE_CONTROL, "no-store")
				.body(new FileSystemResource(path));
	}

	private AccessOutcome verifyBuyerEntitlement(RelayWhopProduct whop, String whopUserId) {
		if (whop.getExternalProductId() == null || whop.getExternalProductId().isBlank()) {
			log.warn("Whop delivery row {} has no external product id", whop.getId());
			return AccessOutcome.UNAVAILABLE;
		}
		String sellerApiKey = resolveSellerApiKey(whop);
		if (sellerApiKey == null) {
			log.warn("No active Whop API key available to verify buyer access for product {}", whop.getProduct().getId());
			return AccessOutcome.UNAVAILABLE;
		}
		try {
			WhopUserAccess access = whopApiClient.checkUserAccess(sellerApiKey, whopUserId, whop.getExternalProductId());
			return access.hasAccess() ? AccessOutcome.GRANTED : AccessOutcome.DENIED;
		}
		catch (RuntimeException ex) {
			log.warn("Whop buyer access check failed for product {}: {}", whop.getExternalProductId(), ex.getMessage());
			return AccessOutcome.UNAVAILABLE;
		}
	}

	private String resolveSellerApiKey(RelayWhopProduct whop) {
		Long sellerUserId = whop.getProduct().getUser().getId();
		Optional<RelayServiceConnection> connection = connectionRepository
				.findFirstByUserIdAndServiceIdIgnoreCaseAndStatusOrderByCreatedAtDesc(
						sellerUserId, RelayWhopCommerceReader.PLATFORM, RelayServiceStatus.CONNECTED);
		if (connection.isEmpty()) {
			return null;
		}
		RelayServiceConnection conn = connection.get();
		if (whop.getExternalCompanyId() != null
				&& conn.getExternalAccountId() != null
				&& !whop.getExternalCompanyId().equals(conn.getExternalAccountId())) {
			log.warn("Seller Whop connection account {} does not match product company {}",
					conn.getExternalAccountId(), whop.getExternalCompanyId());
			return null;
		}
		String encrypted = conn.getEncryptedCredential();
		if (encrypted == null || encrypted.isBlank()) {
			return null;
		}
		try {
			String decrypted = credentialEncryptionService.decrypt(encrypted);
			return decrypted == null || decrypted.isBlank() ? null : decrypted.trim();
		}
		catch (RuntimeException ex) {
			log.warn("Could not decrypt seller Whop API key for buyer verification");
			return null;
		}
	}

	private RelayWhopProduct requireDelivery(String token) {
		if (token == null || token.isBlank()) {
			throw new ResourceNotFoundException("Not found");
		}
		return whopProductRepository.findByDeliveryToken(token)
				.orElseThrow(() -> new ResourceNotFoundException("Not found"));
	}

	private String resolveProductTitle(RelayProduct product) {
		return brandRepository.findByProductId(product.getId())
				.map(RelayBrand::getTitle)
				.filter(t -> t != null && !t.isBlank())
				.orElse(product.getName() != null ? product.getName() : "Your purchase");
	}

	private static ResponseEntity<String> htmlResponse(HttpStatus status, String html) {
		return ResponseEntity.status(status)
				.contentType(MediaType.TEXT_HTML)
				.header(HttpHeaders.CACHE_CONTROL, "no-store")
				.header("X-Robots-Tag", "noindex")
				.body(html);
	}

	private static String renderSignInPage(String title, String deliveryToken, String checkoutUrl) {
		String safeTitle = HtmlUtils.htmlEscape(title);
		String signInHref = "/api/public/deliveries/" + HtmlUtils.htmlEscape(deliveryToken) + "/auth/start";
		String buyLink = (checkoutUrl != null && !checkoutUrl.isBlank())
				? "<p class=\"sub\">Haven't purchased yet? <a class=\"inline\" href=\""
						+ HtmlUtils.htmlEscape(checkoutUrl) + "\">View checkout on Whop</a>.</p>"
				: "";
		return pageShell(safeTitle, """
				<h1>%s</h1>
				<p>Sign in with your Whop account to verify your purchase and download your files.</p>
				<p class="sub">Already bought this product earlier? Sign in with the same Whop account you used at checkout to regain access — no new purchase required.</p>
				<a class="btn" href="%s">Sign in with Whop</a>
				%s
				""".formatted(safeTitle, signInHref, buyLink));
	}

	private static String renderAccessDeniedPage(String title, String deliveryToken, String checkoutUrl) {
		String safeTitle = HtmlUtils.htmlEscape(title);
		String switchHref = "/api/public/deliveries/" + HtmlUtils.htmlEscape(deliveryToken) + "/logout";
		String buyBtn = (checkoutUrl != null && !checkoutUrl.isBlank())
				? "<a class=\"btn secondary\" href=\"" + HtmlUtils.htmlEscape(checkoutUrl) + "\">Purchase on Whop</a>"
				: "";
		return pageShell(safeTitle, """
				<h1>%s</h1>
				<p>This Whop account does not currently have active access to this product.</p>
				<p class="sub">If you purchased with a different Whop account, switch accounts below. If your order was refunded or revoked, access is no longer active. For help, contact the seller with your Whop receipt ID.</p>
				<div class="actions">
					<a class="btn" href="%s">Sign in with another Whop account</a>
					%s
				</div>
				""".formatted(safeTitle, switchHref, buyBtn));
	}

	private static String renderUnavailablePage(String title, String headline, String detail, String retryHref) {
		String safeTitle = HtmlUtils.htmlEscape(title);
		String retry = (retryHref != null && !retryHref.isBlank())
				? "<a class=\"btn\" href=\"" + HtmlUtils.htmlEscape(retryHref) + "\">Try again</a>"
				: "";
		return pageShell(safeTitle, """
				<h1>%s</h1>
				<p>%s</p>
				<p class="sub">%s</p>
				%s
				""".formatted(safeTitle, HtmlUtils.htmlEscape(headline), HtmlUtils.htmlEscape(detail), retry));
	}

	private static String renderDownloadsPage(String title, String deliveryToken, List<RelayProductFile> files) {
		String safeTitle = HtmlUtils.htmlEscape(title);
		String safeToken = HtmlUtils.htmlEscape(deliveryToken);
		StringBuilder items = new StringBuilder();
		for (RelayProductFile file : files) {
			items.append("<li><a class=\"file\" href=\"/api/public/deliveries/").append(safeToken)
					.append("/files/").append(file.getId()).append("\">")
					.append(HtmlUtils.htmlEscape(label(file.getFileType()))).append("</a></li>");
		}
		return pageShell(safeTitle, """
				<h1>%s</h1>
				<p>Purchase verified with Whop. Download your files below.</p>
				<ul>%s</ul>
				<p class="sub">Bookmark this page — you can come back anytime and sign in with Whop to download again.</p>
				<p class="sub"><a class="inline" href="/api/public/deliveries/%s/logout">Sign out</a></p>
				""".formatted(safeTitle, items, safeToken));
	}

	private static String pageShell(String safeTitle, String bodyHtml) {
		return """
				<!doctype html><html lang="en"><head><meta charset="utf-8">
				<meta name="viewport" content="width=device-width,initial-scale=1">
				<meta name="robots" content="noindex">
				<title>%s</title>
				<style>body{font-family:system-ui,sans-serif;max-width:540px;margin:10vh auto;padding:0 20px;color:#16161d;line-height:1.5}
				h1{font-size:24px;margin-bottom:8px}ul{list-style:none;padding:0}li{margin:10px 0}
				a.file{display:block;padding:14px 16px;border:1px solid #d8d8e0;border-radius:10px;text-decoration:none;color:inherit;font-weight:600}
				a.file:hover{background:#f4f4f8}
				a.btn{display:inline-block;margin-top:12px;padding:12px 18px;border-radius:10px;background:#16161d;color:#fff;text-decoration:none;font-weight:600}
				a.btn.secondary{background:#fff;color:#16161d;border:1px solid #d8d8e0;margin-left:8px}
				a.inline{color:#16161d;font-weight:600}
				.actions{display:flex;flex-wrap:wrap;gap:8px;align-items:center}
				p{color:#3f3f46}p.sub{font-size:13.5px;color:#5b5b68}</style></head>
				<body>%s</body></html>
				""".formatted(safeTitle, bodyHtml);
	}

	private static String label(String fileType) {
		if (fileType == null) {
			return "Download";
		}
		return switch (fileType.toLowerCase(Locale.ROOT)) {
			case "pdf_letter" -> "PDF (Letter)";
			case "pdf_a4" -> "PDF (A4)";
			case "epub" -> "EPUB";
			case "docx" -> "DOCX";
			case "mockups" -> "Mockups";
			case "html" -> "Canva-editable";
			default -> fileType.toUpperCase(Locale.ROOT);
		};
	}

	private static MediaType mediaType(String fileType) {
		if (fileType == null) {
			return MediaType.APPLICATION_OCTET_STREAM;
		}
		return switch (fileType.toLowerCase(Locale.ROOT)) {
			case "pdf_letter", "pdf_a4" -> MediaType.APPLICATION_PDF;
			case "docx" -> MediaType.parseMediaType(
					"application/vnd.openxmlformats-officedocument.wordprocessingml.document");
			case "epub" -> MediaType.parseMediaType("application/epub+zip");
			case "mockups", "html" -> MediaType.parseMediaType("application/zip");
			default -> MediaType.APPLICATION_OCTET_STREAM;
		};
	}
}
