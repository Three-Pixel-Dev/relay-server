package com.expnai.relay.features.whop.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;

import com.expnai.relay.common.exception.BadGatewayException;
import com.expnai.relay.common.security.CredentialEncryptionService;
import com.expnai.relay.domain.entity.RelayProduct;
import com.expnai.relay.domain.entity.RelayProductFile;
import com.expnai.relay.domain.entity.RelayServiceConnection;
import com.expnai.relay.domain.entity.RelayUser;
import com.expnai.relay.domain.entity.RelayWhopProduct;
import com.expnai.relay.domain.enums.RelayServiceStatus;
import com.expnai.relay.domain.repository.RelayBrandRepository;
import com.expnai.relay.domain.repository.RelayProductFileRepository;
import com.expnai.relay.domain.repository.RelayServiceConnectionRepository;
import com.expnai.relay.domain.repository.RelayWhopProductRepository;
import com.expnai.relay.features.product.storage.FileStorageService;
import com.expnai.relay.features.whop.client.WhopApiClient;
import com.expnai.relay.features.whop.client.WhopApiClient.WhopUserAccess;
import com.expnai.relay.features.whop.client.WhopBuyerOAuthClient;
import com.expnai.relay.features.whop.client.WhopBuyerOAuthClient.VerifiedBuyer;
import com.fasterxml.jackson.databind.ObjectMapper;

class RelayWhopDeliveryServiceTest {

	private static final String TOKEN = "legacy_delivery_slug_123";

	private RelayWhopProductRepository whopProducts;
	private RelayProductFileRepository productFiles;
	private RelayBrandRepository brands;
	private RelayServiceConnectionRepository connections;
	private CredentialEncryptionService encryption;
	private FileStorageService fileStorage;
	private WhopApiClient whopApi;
	private WhopBuyerOAuthClient oauthClient;
	private WhopBuyerSessionService sessionService;
	private RelayWhopDeliveryService deliveryService;

	private RelayWhopProduct whopRow;
	private RelayProductFile productFile;

	@TempDir
	Path tempDir;

	@BeforeEach
	void setUp() throws Exception {
		whopProducts = mock(RelayWhopProductRepository.class);
		productFiles = mock(RelayProductFileRepository.class);
		brands = mock(RelayBrandRepository.class);
		connections = mock(RelayServiceConnectionRepository.class);
		encryption = mock(CredentialEncryptionService.class);
		fileStorage = mock(FileStorageService.class);
		whopApi = mock(WhopApiClient.class);
		oauthClient = mock(WhopBuyerOAuthClient.class);
		sessionService = new WhopBuyerSessionService(
				new ObjectMapper(), "test-signing-secret-1234567890", "https://api.example.com");

		deliveryService = new RelayWhopDeliveryService(
				whopProducts, productFiles, brands, connections, encryption,
				fileStorage, whopApi, oauthClient, sessionService);

		RelayUser seller = mock(RelayUser.class);
		when(seller.getId()).thenReturn(7L);

		RelayProduct product = mock(RelayProduct.class);
		when(product.getId()).thenReturn(5L);
		when(product.getName()).thenReturn("Wi-Fi Blueprint");
		when(product.getUser()).thenReturn(seller);

		whopRow = new RelayWhopProduct();
		whopRow.setProduct(product);
		whopRow.setDeliveryToken(TOKEN);
		whopRow.setExternalProductId("prod_whop_5");
		whopRow.setExternalCompanyId("biz_1");
		whopRow.setCheckoutUrl("https://whop.com/checkout/plan_5");
		when(whopProducts.findByDeliveryToken(TOKEN)).thenReturn(Optional.of(whopRow));
		when(brands.findByProductId(5L)).thenReturn(Optional.empty());

		Path samplePdf = tempDir.resolve("guide.pdf");
		Files.writeString(samplePdf, "%PDF-1.4 sample");
		productFile = new RelayProductFile();
		productFile.setId(99L);
		productFile.setFileType("pdf_letter");
		productFile.setUrl("exports/guide.pdf");
		when(productFiles.findByProductIdOrderByIdAsc(5L)).thenReturn(List.of(productFile));
		when(productFiles.findByIdAndProductId(99L, 5L)).thenReturn(Optional.of(productFile));
		when(fileStorage.resolvePath("exports/guide.pdf")).thenReturn(samplePdf);

		RelayServiceConnection conn = new RelayServiceConnection();
		conn.setStatus(RelayServiceStatus.CONNECTED);
		conn.setExternalAccountId("biz_1");
		conn.setEncryptedCredential("enc_seller_key");
		when(connections.findFirstByUserIdAndServiceIdIgnoreCaseAndStatusOrderByCreatedAtDesc(
				7L, "whop", RelayServiceStatus.CONNECTED)).thenReturn(Optional.of(conn));
		when(encryption.decrypt("enc_seller_key")).thenReturn("seller_whop_key");

		when(oauthClient.isConfigured()).thenReturn(true);
	}

	@Test
	void legacyDeliveryLinkRequiresSignInAndNeverServesFilesDirectly() {
		ResponseEntity<String> page = deliveryService.page(TOKEN, null);
		assertEquals(HttpStatus.OK, page.getStatusCode());
		assertNotNull(page.getBody());
		assertTrue(page.getBody().contains("Sign in with Whop"));
		assertTrue(page.getBody().contains("no new purchase required"));
		assertFalse(page.getBody().contains("/files/99"));

		ResponseEntity<Resource> file = deliveryService.file(TOKEN, 99L, null);
		assertEquals(HttpStatus.UNAUTHORIZED, file.getStatusCode());
		verify(whopApi, never()).checkUserAccess(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
	}

	@Test
	void unconfiguredOAuthBlocksAccessWith503AndNeverFallsBackToPublicBearer() {
		when(oauthClient.isConfigured()).thenReturn(false);

		ResponseEntity<String> page = deliveryService.page(TOKEN, null);
		assertEquals(HttpStatus.SERVICE_UNAVAILABLE, page.getStatusCode());
		assertTrue(page.getBody().contains("not configured"));

		ResponseEntity<Resource> file = deliveryService.file(TOKEN, 99L, null);
		assertEquals(HttpStatus.SERVICE_UNAVAILABLE, file.getStatusCode());
	}

	@Test
	void authorizedBuyerCanCompleteOAuthRecoveryAndDownloadFile() {
		// Step 1: OAuth callback verifies code + PKCE state and issues HttpOnly session cookie
		ResponseCookie stateCookie = sessionService.createOAuthStateCookie("state_xyz", "verifier_abc", TOKEN);
		when(oauthClient.exchangeCodeForBuyer("auth_code_1", "verifier_abc"))
				.thenReturn(new VerifiedBuyer("user_buyer_1", "buyer@example.com", "Buyer"));

		ResponseEntity<String> callback = deliveryService.completeBuyerAuth("auth_code_1", "state_xyz", null, stateCookie.getValue());
		assertEquals(HttpStatus.FOUND, callback.getStatusCode());
		assertEquals("/api/public/deliveries/" + TOKEN, callback.getHeaders().getLocation().toString());
		List<String> setCookies = callback.getHeaders().get(HttpHeaders.SET_COOKIE);
		assertNotNull(setCookies);
		String buyerCookieValue = setCookies.stream()
				.filter(c -> c.startsWith(WhopBuyerSessionService.SESSION_COOKIE_NAME + "="))
				.map(c -> c.substring((WhopBuyerSessionService.SESSION_COOKIE_NAME + "=").length()).split(";")[0])
				.findFirst()
				.orElseThrow();

		// Step 2: Authorized buyer sees downloads and can download file
		when(whopApi.checkUserAccess("seller_whop_key", "user_buyer_1", "prod_whop_5"))
				.thenReturn(new WhopUserAccess(true, "customer"));

		ResponseEntity<String> page = deliveryService.page(TOKEN, buyerCookieValue);
		assertEquals(HttpStatus.OK, page.getStatusCode());
		assertTrue(page.getBody().contains("/api/public/deliveries/" + TOKEN + "/files/99"));
		assertTrue(page.getBody().contains("Bookmark this page — you can come back anytime and sign in with Whop to download again."));

		ResponseEntity<Resource> file = deliveryService.file(TOKEN, 99L, buyerCookieValue);
		assertEquals(HttpStatus.OK, file.getStatusCode());
		assertEquals("no-store", file.getHeaders().getCacheControl());
		assertNotNull(file.getBody());
	}

	@Test
	void unauthorizedOrRevokedBuyerIsDeniedWith403() {
		ResponseCookie buyerCookie = sessionService.createBuyerSessionCookie("user_revoked", TOKEN);
		when(whopApi.checkUserAccess("seller_whop_key", "user_revoked", "prod_whop_5"))
				.thenReturn(new WhopUserAccess(false, "no_access"));

		ResponseEntity<String> page = deliveryService.page(TOKEN, buyerCookie.getValue());
		assertEquals(HttpStatus.FORBIDDEN, page.getStatusCode());
		assertTrue(page.getBody().contains("does not currently have active access"));

		ResponseEntity<Resource> file = deliveryService.file(TOKEN, 99L, buyerCookie.getValue());
		assertEquals(HttpStatus.FORBIDDEN, file.getStatusCode());
	}

	@Test
	void whopVerificationFailureReturns503AndDoesNotGrantAccess() {
		ResponseCookie buyerCookie = sessionService.createBuyerSessionCookie("user_buyer_1", TOKEN);
		when(whopApi.checkUserAccess("seller_whop_key", "user_buyer_1", "prod_whop_5"))
				.thenThrow(new BadGatewayException("Whop temporarily unavailable"));

		ResponseEntity<String> page = deliveryService.page(TOKEN, buyerCookie.getValue());
		assertEquals(HttpStatus.SERVICE_UNAVAILABLE, page.getStatusCode());
		assertTrue(page.getBody().contains("could not verify"));

		ResponseEntity<Resource> file = deliveryService.file(TOKEN, 99L, buyerCookie.getValue());
		assertEquals(HttpStatus.SERVICE_UNAVAILABLE, file.getStatusCode());
	}

	@Test
	void buyerDownloadStripsVersionSuffixFromContentDisposition() throws Exception {
		Path versionedPdf = tempDir.resolve("calm-walk-guide-letter-v1.pdf");
		Files.writeString(versionedPdf, "%PDF-1.4 sample");
		productFile.setUrl("products/5/exports/calm-walk-guide-letter-v1.pdf");
		when(fileStorage.resolvePath(productFile.getUrl())).thenReturn(versionedPdf);

		ResponseCookie buyerCookie = sessionService.createBuyerSessionCookie("user_buyer_1", TOKEN);
		when(whopApi.checkUserAccess("seller_whop_key", "user_buyer_1", "prod_whop_5"))
				.thenReturn(new WhopUserAccess(true, "customer"));

		ResponseEntity<Resource> file = deliveryService.file(TOKEN, 99L, buyerCookie.getValue());
		assertEquals(HttpStatus.OK, file.getStatusCode());
		String contentDisposition = file.getHeaders().getFirst(HttpHeaders.CONTENT_DISPOSITION);
		assertNotNull(contentDisposition);
		assertFalse(contentDisposition.contains("-v1"));
		assertEquals(
				"attachment; filename=\"calm-walk-guide-letter.pdf\"; filename*=UTF-8''calm-walk-guide-letter.pdf",
				contentDisposition);
	}
}
