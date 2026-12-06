package com.expnai.relay.features.promote.service;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.bind.annotation.GetMapping;

import com.expnai.relay.common.exception.BusinessRuleException;
import com.expnai.relay.domain.entity.RelayBrand;
import com.expnai.relay.domain.entity.RelayProduct;
import com.expnai.relay.domain.entity.RelaySection;
import com.expnai.relay.domain.repository.RelayBrandRepository;
import com.expnai.relay.domain.repository.RelayProductRepository;
import com.expnai.relay.domain.repository.RelaySectionRepository;
import com.expnai.relay.features.product.controller.RelayProductController;
import com.expnai.relay.features.product.storage.FileStorageService;
import com.expnai.relay.features.promote.controller.RelayPromotePublicMediaController;
import com.expnai.relay.features.promote.service.PromoteMediaSelector.GroundedMedia;
import com.expnai.relay.features.promote.service.PromoteMediaTokenService.MediaTokenPayload;
import com.fasterxml.jackson.databind.ObjectMapper;

class PromoteSignedMediaTest {

	private static final String SECRET = "test-promote-media-secret-123456";
	private final ObjectMapper objectMapper = new ObjectMapper();

	@TempDir
	Path tempDir;

	@Test
	void tokenServiceSignsVerifiesEnforcesExactTenMinuteTtlAndDetectsTampering() {
		Instant t0 = Instant.parse("2026-12-06T12:00:00Z");
		PromoteMediaTokenService signer = new PromoteMediaTokenService(objectMapper, SECRET, Clock.fixed(t0, ZoneOffset.UTC));

		String coverToken = signer.signCoverToken(5L, 2);
		String pageToken = signer.signPageToken(5L, 42L);

		// Valid immediately and at 9m59s
		PromoteMediaTokenService at599s = new PromoteMediaTokenService(
				objectMapper, SECRET, Clock.fixed(t0.plusSeconds(599), ZoneOffset.UTC));
		MediaTokenPayload cover = at599s.verify(coverToken).orElseThrow();
		assertEquals(5L, cover.productId());
		assertEquals(PromoteMediaTokenService.KIND_COVER, cover.kind());
		assertEquals(2L, cover.targetId());
		assertEquals(t0.getEpochSecond() + 600L, cover.expiresAtEpochSeconds());

		MediaTokenPayload page = at599s.verify(pageToken).orElseThrow();
		assertEquals(5L, page.productId());
		assertEquals(PromoteMediaTokenService.KIND_PAGE, page.kind());
		assertEquals(42L, page.targetId());

		// Expired at exactly 10m (600s)
		PromoteMediaTokenService at600s = new PromoteMediaTokenService(
				objectMapper, SECRET, Clock.fixed(t0.plusSeconds(600), ZoneOffset.UTC));
		assertTrue(at600s.verify(coverToken).isEmpty());
		assertTrue(at600s.verify(pageToken).isEmpty());

		// Tampered token rejected
		String tampered = coverToken.substring(0, coverToken.length() - 2) + "AA";
		assertTrue(signer.verify(tampered).isEmpty());

		// Different secret rejected
		PromoteMediaTokenService otherSecret = new PromoteMediaTokenService(
				objectMapper, "different-secret-999999", Clock.fixed(t0, ZoneOffset.UTC));
		assertTrue(otherSecret.verify(coverToken).isEmpty());

		// Malformed / blank rejected
		assertTrue(signer.verify("").isEmpty());
		assertTrue(signer.verify("not-a-valid-token").isEmpty());
	}

	@Test
	void selectorPageOwnerRouteMatchesControllerContract() throws Exception {
		GetMapping mapping = RelayProductController.class
				.getMethod("getSectionGraphicImage", Long.class, Long.class)
				.getAnnotation(GetMapping.class);
		assertNotNull(mapping);
		assertEquals("/{id}/brand/pages/{sectionId}", mapping.value()[0]);
		assertEquals("/api/products/5/brand/pages/42", PromoteMediaSelector.ownerPagePath(5L, 42L));
	}

	@Test
	void selectorEmitsSignedUrlsAndFailsWhenPublicApiUrlMissingOrInsecure() throws Exception {
		RelayProductRepository products = mock(RelayProductRepository.class);
		RelayBrandRepository brands = mock(RelayBrandRepository.class);
		RelaySectionRepository sections = mock(RelaySectionRepository.class);
		FileStorageService storage = mock(FileStorageService.class);
		PromoteMediaTokenService tokenService = new PromoteMediaTokenService(objectMapper, SECRET);

		PromoteMediaSelector selector = new PromoteMediaSelector(
				products, brands, sections, storage, tokenService, objectMapper);

		RelayProduct product = mock(RelayProduct.class);
		when(product.getId()).thenReturn(5L);
		when(product.getName()).thenReturn("Calm Walk Guide");
		when(products.findById(5L)).thenReturn(Optional.of(product));

		// Missing public API URL -> explicit error
		ReflectionTestUtils.setField(selector, "publicApiUrl", "");
		BusinessRuleException missingUrlEx = assertThrows(BusinessRuleException.class, () -> selector.selectForProduct(5L));
		assertTrue(missingUrlEx.getMessage().contains("RELAY_PUBLIC_API_URL"));

		// Non-HTTPS public API URL -> explicit error
		ReflectionTestUtils.setField(selector, "publicApiUrl", "http://localhost:8080");
		assertThrows(BusinessRuleException.class, () -> selector.selectForProduct(5L));

		// Valid HTTPS public API URL -> emits signed provider URLs and non-sensitive sourceMediaJson
		ReflectionTestUtils.setField(selector, "publicApiUrl", "https://api.example.com/");
		Path coverFile = tempDir.resolve("cover.png");
		Path pageFile = tempDir.resolve("page-11.png");
		Files.write(coverFile, new byte[] { (byte) 0x89, 'P', 'N', 'G', 1, 2 });
		Files.write(pageFile, new byte[] { (byte) 0x89, 'P', 'N', 'G', 3, 4 });

		RelayBrand brand = new RelayBrand();
		brand.setTitle("Calm Walk Guide");
		brand.setCoverVariant(0);
		brand.setCoverImageKeysJson("[\"products/5/graphics/cover.png\"]");
		brand.setPageGraphicsJson("{\"11\":\"products/5/graphics/page-11.png\"}");
		when(brands.findByProductId(5L)).thenReturn(Optional.of(brand));
		when(storage.resolvePath("products/5/graphics/cover.png")).thenReturn(coverFile);
		when(storage.resolvePath("products/5/graphics/page-11.png")).thenReturn(pageFile);

		RelaySection s1 = new RelaySection();
		s1.setId(11L);
		s1.setTitle("Section 1");
		s1.setText("Practical steps for calm walks.");
		when(sections.findByProductIdOrderBySortOrderAscIdAsc(5L)).thenReturn(List.of(s1));

		GroundedMedia media = selector.selectForProduct(5L);
		assertTrue(media.coverPublicUrl().startsWith("https://api.example.com/api/public/promote/media/"));
		assertEquals(1, media.pagePublicUrls().size());
		assertTrue(media.pagePublicUrls().get(0).startsWith("https://api.example.com/api/public/promote/media/"));
		assertEquals("/api/products/5/brand/pages/11", media.pages().get(0).ownerPagePath());
		assertTrue(media.sourceMediaJson().contains("/api/products/5/brand/pages/11"));
		// Signed tokens must not be persisted in sourceMediaJson
		assertFalse(media.sourceMediaJson().contains("/api/public/promote/media/"));
	}

	@Test
	void publicMediaControllerStreamsValidSignedMediaAndRejectsInvalidOrMissing() throws Exception {
		Instant t0 = Instant.parse("2026-12-06T12:00:00Z");
		PromoteMediaTokenService tokenService = new PromoteMediaTokenService(
				objectMapper, SECRET, Clock.fixed(t0, ZoneOffset.UTC));
		RelayBrandRepository brands = mock(RelayBrandRepository.class);
		FileStorageService storage = mock(FileStorageService.class);

		RelayPromotePublicMediaController controller = new RelayPromotePublicMediaController(
				tokenService, brands, storage, objectMapper);

		byte[] pngBytes = new byte[] { (byte) 0x89, 'P', 'N', 'G', 10, 20, 30 };
		Path pageFile = tempDir.resolve("page-11.png");
		Files.write(pageFile, pngBytes);

		RelayBrand brand = new RelayBrand();
		brand.setPageGraphicsJson("{\"11\":\"products/5/graphics/page-11.png\"}");
		when(brands.findByProductId(5L)).thenReturn(Optional.of(brand));
		when(storage.resolvePath("products/5/graphics/page-11.png")).thenReturn(pageFile);

		// Valid token -> 200 OK with image bytes and restrictive cache headers
		String validToken = tokenService.signPageToken(5L, 11L);
		ResponseEntity<Resource> ok = controller.fetchSignedMedia(validToken);
		assertEquals(HttpStatus.OK, ok.getStatusCode());
		assertEquals(MediaType.IMAGE_PNG, ok.getHeaders().getContentType());
		assertEquals("private, no-store", ok.getHeaders().getCacheControl());
		assertEquals("noindex", ok.getHeaders().getFirst("X-Robots-Tag"));
		assertArrayEquals(pngBytes, ok.getBody().getInputStream().readAllBytes());

		// Tampered / malformed token -> 401
		assertEquals(HttpStatus.UNAUTHORIZED, controller.fetchSignedMedia("invalid.token").getStatusCode());

		// Expired token -> 401
		PromoteMediaTokenService expiredService = new PromoteMediaTokenService(
				objectMapper, SECRET, Clock.fixed(t0.plusSeconds(601), ZoneOffset.UTC));
		RelayPromotePublicMediaController expiredController = new RelayPromotePublicMediaController(
				expiredService, brands, storage, objectMapper);
		assertEquals(HttpStatus.UNAUTHORIZED, expiredController.fetchSignedMedia(validToken).getStatusCode());

		// Valid token for missing section graphic -> 404
		String missingPageToken = tokenService.signPageToken(5L, 999L);
		assertEquals(HttpStatus.NOT_FOUND, controller.fetchSignedMedia(missingPageToken).getStatusCode());
	}
}
