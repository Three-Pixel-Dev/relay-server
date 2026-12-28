package com.expnai.relay.features.product.export;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import com.expnai.relay.domain.entity.RelayProduct;
import com.expnai.relay.domain.entity.RelayProductFile;
import com.expnai.relay.domain.entity.RelayUser;
import com.expnai.relay.domain.repository.RelayProductFileRepository;
import com.expnai.relay.domain.repository.RelayProductRepository;
import com.expnai.relay.features.auth.security.RelayUserPrincipal;
import com.expnai.relay.features.product.serviceImpl.RelayProductServiceImpl;
import com.expnai.relay.features.product.storage.FileStorageService;

class ExportFileNamesTest {

	private static final Pattern WEB_CLIENT_FILENAME_REGEX = Pattern.compile("filename=\"?([^\";]+)\"?");

	@TempDir
	Path tempDir;

	@AfterEach
	void clearSecurityContext() {
		SecurityContextHolder.clearContext();
	}

	@Test
	void stripsTrailingVersionBeforeExtension() {
		assertEquals("calm-walk-guide-letter.pdf", ExportFileNames.downloadName("calm-walk-guide-letter-v3.pdf"));
		assertEquals("calm-walk-guide.epub", ExportFileNames.downloadName("calm-walk-guide-v1.epub"));
		assertEquals("x-mockups.zip", ExportFileNames.downloadName("x-mockups-v12.zip"));
	}

	@Test
	void leavesNamesWithoutTrailingVersionUnchanged() {
		assertEquals("calm-walk-guide.pdf", ExportFileNames.downloadName("calm-walk-guide.pdf"));
		assertEquals("calm-walk-guide-v.pdf", ExportFileNames.downloadName("calm-walk-guide-v.pdf"));
		assertEquals("guide-v1-final.pdf", ExportFileNames.downloadName("guide-v1-final.pdf"));
		assertEquals("guide-v1", ExportFileNames.downloadName("guide-v1"));
	}

	@Test
	void preservesUppercaseExtension() {
		assertEquals("calm-walk-guide.PDF", ExportFileNames.downloadName("calm-walk-guide-v1.PDF"));
		assertEquals("calm-walk-guide.EPUB", ExportFileNames.downloadName("calm-walk-guide-v2.EPUB"));
	}

	@Test
	void neverReturnsEmptyBaseName() {
		assertEquals("-v1.pdf", ExportFileNames.downloadName("-v1.pdf"));
		assertEquals("   -v1.pdf", ExportFileNames.downloadName("   -v1.pdf"));
	}

	@Test
	void formatsContentDispositionWithPlainAndRfc5987Filenames() {
		String header = ExportFileNames.contentDisposition("calm-walk-guide-letter-v1.pdf");
		assertEquals(
				"attachment; filename=\"calm-walk-guide-letter.pdf\"; filename*=UTF-8''calm-walk-guide-letter.pdf",
				header);
		assertFalse(header.contains("-v1"));

		Matcher matcher = WEB_CLIENT_FILENAME_REGEX.matcher(header);
		assertTrue(matcher.find());
		assertEquals("calm-walk-guide-letter.pdf", matcher.group(1));
	}

	@Test
	void escapesQuotesInPlainFilenameAndPercentEncodesRfc5987() {
		String header = ExportFileNames.contentDisposition("my \"guide\" café-v2.pdf");
		assertEquals(
				"attachment; filename=\"my \\\"guide\\\" café.pdf\"; filename*=UTF-8''my%20%22guide%22%20caf%C3%A9.pdf",
				header);
	}

	@Test
	void ownerDownloadResponseHeaderOmitsVersionSuffix() throws Exception {
		RelayProductRepository productRepository = mock(RelayProductRepository.class);
		RelayProductFileRepository productFileRepository = mock(RelayProductFileRepository.class);
		FileStorageService fileStorageService = mock(FileStorageService.class);

		RelayProductServiceImpl service = new RelayProductServiceImpl(
				productRepository, null, null, null, null, null, null, null,
				productFileRepository, null, null, null, null, null,
				fileStorageService, null, null, null, null, null, null,
				null, null, null, null, null, null, null, null, null, null, null, null);

		RelayUser user = mock(RelayUser.class);
		when(user.getId()).thenReturn(42L);
		when(user.getEmail()).thenReturn("owner@example.com");
		when(user.isEnable()).thenReturn(true);
		RelayUserPrincipal principal = new RelayUserPrincipal(user);
		SecurityContextHolder.getContext().setAuthentication(
				new UsernamePasswordAuthenticationToken(principal, null, principal.getAuthorities()));

		RelayProduct product = mock(RelayProduct.class);
		when(productRepository.findByIdAndUserId(10L, 42L)).thenReturn(Optional.of(product));

		Path storedPdf = tempDir.resolve("calm-walk-guide-letter-v1.pdf");
		Files.writeString(storedPdf, "%PDF-1.4 sample");

		RelayProductFile file = new RelayProductFile();
		file.setId(99L);
		file.setFileType("pdf_letter");
		file.setUrl("products/10/exports/calm-walk-guide-letter-v1.pdf");
		when(productFileRepository.findByIdAndProductId(99L, 10L)).thenReturn(Optional.of(file));
		when(fileStorageService.resolvePath(file.getUrl())).thenReturn(storedPdf);

		ResponseEntity<Resource> response = service.downloadFile(10L, 99L);
		assertEquals(HttpStatus.OK, response.getStatusCode());
		String contentDisposition = response.getHeaders().getFirst(HttpHeaders.CONTENT_DISPOSITION);
		assertNotNull(contentDisposition);
		assertFalse(contentDisposition.contains("-v1"));
		assertEquals(
				"attachment; filename=\"calm-walk-guide-letter.pdf\"; filename*=UTF-8''calm-walk-guide-letter.pdf",
				contentDisposition);
	}
}
