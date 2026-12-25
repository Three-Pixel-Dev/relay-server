package com.expnai.relay.features.product.serviceImpl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.lang.reflect.Constructor;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import com.expnai.relay.common.exception.BusinessRuleException;
import com.expnai.relay.common.exception.ResourceNotFoundException;
import com.expnai.relay.domain.entity.RelayProduct;
import com.expnai.relay.domain.entity.RelaySource;
import com.expnai.relay.domain.entity.RelayUser;
import com.expnai.relay.domain.enums.RelaySourceKind;
import com.expnai.relay.domain.enums.RelaySourceStatus;
import com.expnai.relay.domain.repository.RelayProductRepository;
import com.expnai.relay.domain.repository.RelaySourceRepository;
import com.expnai.relay.domain.repository.RelayUserRepository;
import com.expnai.relay.features.ai.AiPricingService;
import com.expnai.relay.features.auth.security.RelayUserPrincipal;
import com.expnai.relay.features.product.dto.request.RelayCreateProductRequest;
import com.expnai.relay.features.product.mapper.RelayProductMapper;
import com.expnai.relay.features.product.storage.FileStorageService;
import com.fasterxml.jackson.databind.ObjectMapper;

class RelayProductCopySourcesTest {

	@TempDir
	Path tempDir;

	private RelayProductRepository productRepository;
	private RelaySourceRepository sourceRepository;
	private RelayUserRepository userRepository;
	private AiPricingService aiPricingService;
	private RelayProductMapper productMapper;
	private FileStorageService fileStorageService;
	private ObjectMapper objectMapper;
	private RelayProductServiceImpl service;
	private RelayUser user;
	private final List<RelaySource> savedSources = new ArrayList<>();

	@BeforeEach
	void setUp() throws Exception {
		productRepository = mock(RelayProductRepository.class);
		sourceRepository = mock(RelaySourceRepository.class);
		userRepository = mock(RelayUserRepository.class);
		aiPricingService = mock(AiPricingService.class);
		productMapper = mock(RelayProductMapper.class);
		fileStorageService = new FileStorageService(tempDir.toString());
		objectMapper = new ObjectMapper();

		user = new RelayUser();
		user.setId(1L);
		user.setEmail("owner@example.com");
		SecurityContextHolder.getContext().setAuthentication(
				new UsernamePasswordAuthenticationToken(new RelayUserPrincipal(user), null, List.of()));

		when(userRepository.findById(1L)).thenReturn(Optional.of(user));
		when(productRepository.save(any())).thenAnswer(inv -> {
			RelayProduct p = inv.getArgument(0);
			if (p.getId() == null) {
				p.setId(200L);
			}
			return p;
		});
		when(sourceRepository.save(any())).thenAnswer(inv -> {
			RelaySource s = inv.getArgument(0);
			savedSources.add(s);
			return s;
		});
		when(aiPricingService.estimateSourcesUsd()).thenReturn(Optional.empty());
		when(aiPricingService.estimatePocketsUsd()).thenReturn(Optional.empty());
		when(productMapper.toDto(any(), any(), any(), any(), any(), any(), any(), any(), any()))
				.thenReturn(null);

		Constructor<?> c = RelayProductServiceImpl.class.getDeclaredConstructors()[0];
		c.setAccessible(true);
		Class<?>[] types = c.getParameterTypes();
		Object[] args = new Object[types.length];
		for (int i = 0; i < types.length; i++) {
			if (types[i] == FileStorageService.class) {
				args[i] = fileStorageService;
			}
			else if (types[i] == ObjectMapper.class) {
				args[i] = objectMapper;
			}
			else if (types[i] == RelayProductRepository.class) {
				args[i] = productRepository;
			}
			else if (types[i] == RelaySourceRepository.class) {
				args[i] = sourceRepository;
			}
			else if (types[i] == RelayUserRepository.class) {
				args[i] = userRepository;
			}
			else if (types[i] == AiPricingService.class) {
				args[i] = aiPricingService;
			}
			else if (types[i] == RelayProductMapper.class) {
				args[i] = productMapper;
			}
			else {
				args[i] = mock(types[i]);
			}
		}
		service = (RelayProductServiceImpl) c.newInstance(args);
	}

	@AfterEach
	void tearDown() {
		SecurityContextHolder.clearContext();
	}

	private RelayProduct oldProduct() {
		RelayProduct p = new RelayProduct();
		p.setId(100L);
		p.setUser(user);
		p.setName("Old product");
		return p;
	}

	private RelaySource oldSource(long id, RelaySourceKind kind, String name, String url, String storageKey) {
		RelaySource s = new RelaySource();
		s.setId(id);
		s.setProduct(oldProduct());
		s.setKind(kind);
		s.setName(name);
		s.setUrl(url);
		s.setStorageKey(storageKey);
		s.setStatus(RelaySourceStatus.READY);
		return s;
	}

	private void stubOldSources(List<RelaySource> old) {
		when(productRepository.findByIdAndUserId(100L, 1L)).thenReturn(Optional.of(oldProduct()));
		when(sourceRepository.findByProductIdOrderByCreatedAtAsc(100L)).thenReturn(old);
	}

	private RelayCreateProductRequest request(List<String> copySourceIds) {
		RelayCreateProductRequest r = new RelayCreateProductRequest();
		r.setName("New product");
		r.setMode("guided");
		r.setCopySourcesFromProductId(100L);
		r.setCopySourceIds(copySourceIds);
		return r;
	}

	private void writeOldFile(String key, String content) throws Exception {
		Path p = tempDir.resolve(key);
		Files.createDirectories(p.getParent());
		Files.writeString(p, content, StandardCharsets.UTF_8);
	}

	@Test
	void copiesLinkAndFileWithNewKeyAndPendingStatus() throws Exception {
		String oldKey = "products/100/abc_notes.txt";
		writeOldFile(oldKey, "hello bytes");
		RelaySource link = oldSource(1L, RelaySourceKind.WEB, "Link", "https://example.com", null);
		RelaySource file = oldSource(2L, RelaySourceKind.FILE, "notes.txt", null, oldKey);
		stubOldSources(List.of(link, file));

		service.createProduct(request(null));

		assertEquals(2, savedSources.size());
		RelaySource copiedLink = savedSources.get(0);
		assertEquals(RelaySourceKind.WEB, copiedLink.getKind());
		assertEquals("https://example.com", copiedLink.getUrl());
		assertEquals(RelaySourceStatus.PENDING, copiedLink.getStatus());
		assertNull(copiedLink.getStorageKey());
		assertEquals(200L, copiedLink.getProduct().getId());

		RelaySource copiedFile = savedSources.get(1);
		assertEquals(RelaySourceKind.FILE, copiedFile.getKind());
		assertEquals("notes.txt", copiedFile.getName());
		assertEquals(RelaySourceStatus.PENDING, copiedFile.getStatus());
		assertNotEquals(oldKey, copiedFile.getStorageKey());
		assertTrue(copiedFile.getStorageKey().startsWith("products/200/"));
		assertEquals("hello bytes", Files.readString(tempDir.resolve(copiedFile.getStorageKey())));
		assertEquals("hello bytes", Files.readString(tempDir.resolve(oldKey)));
		assertEquals(RelaySourceStatus.READY, file.getStatus());
		assertEquals(oldKey, file.getStorageKey());
	}

	@Test
	void onlySelectedIdsAreCopied() throws Exception {
		RelaySource link = oldSource(1L, RelaySourceKind.WEB, "Link", "https://example.com", null);
		RelaySource file = oldSource(2L, RelaySourceKind.FILE, "notes.txt", null, "products/100/abc_notes.txt");
		stubOldSources(List.of(link, file));

		service.createProduct(request(List.of("1")));

		assertEquals(1, savedSources.size());
		assertEquals(RelaySourceKind.WEB, savedSources.get(0).getKind());
	}

	@Test
	void emptySelectionCopiesNone() {
		RelaySource link = oldSource(1L, RelaySourceKind.WEB, "Link", "https://example.com", null);
		stubOldSources(List.of(link));

		service.createProduct(request(List.of()));

		assertTrue(savedSources.isEmpty());
	}

	@Test
	void nullSelectionCopiesAll() {
		RelaySource link = oldSource(1L, RelaySourceKind.WEB, "Link", "https://example.com", null);
		RelaySource other = oldSource(2L, RelaySourceKind.WEB, "Other", "https://other.example.com", null);
		stubOldSources(List.of(link, other));

		service.createProduct(request(null));

		assertEquals(2, savedSources.size());
	}

	@Test
	void productNotOwnedThrowsAndSavesNothing() {
		when(productRepository.findByIdAndUserId(100L, 1L)).thenReturn(Optional.empty());

		assertThrows(ResourceNotFoundException.class, () -> service.createProduct(request(null)));

		verify(productRepository, never()).save(any());
	}

	@Test
	void unknownSourceIdThrowsBusinessRule() {
		RelaySource link = oldSource(1L, RelaySourceKind.WEB, "Link", "https://example.com", null);
		stubOldSources(List.of(link));

		assertThrows(BusinessRuleException.class, () -> service.createProduct(request(List.of("99"))));
	}

	@Test
	void secondFileMissingOnDiskThrowsAndLeavesNoRegularFile() throws Exception {
		String firstKey = "products/100/first.txt";
		writeOldFile(firstKey, "first");
		RelaySource first = oldSource(1L, RelaySourceKind.FILE, "first.txt", null, firstKey);
		RelaySource second = oldSource(2L, RelaySourceKind.FILE, "second.txt", null, "products/100/missing.txt");
		stubOldSources(List.of(first, second));

		BusinessRuleException ex = assertThrows(BusinessRuleException.class,
				() -> service.createProduct(request(null)));
		assertTrue(ex.getMessage().contains("second.txt"));

		Path dir = tempDir.resolve("products/200");
		if (Files.isDirectory(dir)) {
			try (Stream<Path> walk = Files.walk(dir)) {
				assertTrue(walk.filter(Files::isRegularFile).findAny().isEmpty());
			}
		}
	}

	@Test
	void deleteProductDirectoryLeavesOldFileInPlace() throws Exception {
		String oldKey = "products/100/abc_notes.txt";
		writeOldFile(oldKey, "hello bytes");

		fileStorageService.deleteProductDirectory(200L);

		assertTrue(Files.isRegularFile(tempDir.resolve(oldKey)));
		assertEquals("hello bytes", Files.readString(tempDir.resolve(oldKey)));
	}

	@Test
	void withoutNewFieldsSourcesAreNeverQueried() {
		RelayCreateProductRequest r = new RelayCreateProductRequest();
		r.setName("Plain");
		r.setMode("guided");

		service.createProduct(r);

		verify(sourceRepository, never()).findByProductIdOrderByCreatedAtAsc(eq(100L));
		assertTrue(savedSources.isEmpty());
	}

	@Test
	void jsonAcceptsStringAndNumberCopySourcesFromProductId() throws Exception {
		RelayCreateProductRequest fromString = objectMapper.readValue(
				"{\"copySourcesFromProductId\":\"100\"}", RelayCreateProductRequest.class);
		assertEquals(100L, fromString.getCopySourcesFromProductId());

		RelayCreateProductRequest fromNumber = objectMapper.readValue(
				"{\"copySourcesFromProductId\":100}", RelayCreateProductRequest.class);
		assertEquals(100L, fromNumber.getCopySourcesFromProductId());
	}
}

