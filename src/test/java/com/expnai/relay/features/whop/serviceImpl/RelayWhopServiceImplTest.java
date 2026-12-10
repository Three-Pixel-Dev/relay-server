package com.expnai.relay.features.whop.serviceImpl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

import com.expnai.relay.common.exception.BusinessRuleException;
import com.expnai.relay.common.exception.ResourceConflictException;
import com.expnai.relay.common.security.CredentialEncryptionService;
import com.expnai.relay.domain.entity.RelayBrand;
import com.expnai.relay.domain.entity.RelayListing;
import com.expnai.relay.domain.entity.RelayProduct;
import com.expnai.relay.domain.entity.RelayProductFile;
import com.expnai.relay.domain.entity.RelaySection;
import com.expnai.relay.domain.entity.RelayServiceConnection;
import com.expnai.relay.domain.entity.RelayUser;
import com.expnai.relay.domain.entity.RelayWhopProduct;
import com.expnai.relay.domain.enums.RelayProductStage;
import com.expnai.relay.domain.enums.RelayServiceStatus;
import com.expnai.relay.domain.repository.RelayAuditEventRepository;
import com.expnai.relay.domain.repository.RelayBrandRepository;
import com.expnai.relay.domain.repository.RelayListingRepository;
import com.expnai.relay.domain.repository.RelayPartnershipRepository;
import com.expnai.relay.domain.repository.RelayPocketRepository;
import com.expnai.relay.domain.repository.RelayProductFileRepository;
import com.expnai.relay.domain.repository.RelayProductRepository;
import com.expnai.relay.domain.repository.RelaySectionRepository;
import com.expnai.relay.domain.repository.RelayServiceConnectionRepository;
import com.expnai.relay.domain.repository.RelayThreadMessageRepository;
import com.expnai.relay.domain.repository.RelayWhopProductRepository;
import com.expnai.relay.features.auth.security.RelayUserPrincipal;
import com.expnai.relay.features.product.service.RelayProductService;
import com.expnai.relay.features.product.storage.FileStorageService;
import com.expnai.relay.features.whop.client.WhopApiClient;
import com.expnai.relay.features.whop.client.WhopApiClient.WhopProductRequest;
import com.expnai.relay.features.whop.client.WhopApiClient.WhopUploadedFile;
import com.expnai.relay.features.whop.client.WhopBuyerOAuthClient;
import com.expnai.relay.features.whop.dto.request.RelayWhopDraftRequest;
import com.expnai.relay.features.whop.dto.request.RelayWhopPublishRequest;
import com.expnai.relay.features.whop.dto.response.RelayWhopDraftResponse;
import com.fasterxml.jackson.databind.ObjectMapper;

@SuppressWarnings({ "unchecked", "rawtypes" })
class RelayWhopServiceImplTest {

	private WhopApiClient client;
	private WhopBuyerOAuthClient oauthClient;
	private CredentialEncryptionService encryption;
	private RelayServiceConnectionRepository connections;
	private RelayProductRepository products;
	private RelayProductFileRepository files;
	private RelayBrandRepository brands;
	private RelaySectionRepository sections;
	private RelayWhopProductRepository whopProducts;
	private RelayListingRepository listings;
	private RelayProductService productService;
	private FileStorageService fileStorage;
	private RelayWhopServiceImpl service;
	private RelayServiceConnection connection;
	private RelayProduct product;
	private RelayWhopProduct currentRow;

	@TempDir
	Path tempDir;

	@BeforeEach
	void setUp() throws Exception {
		client = mock(WhopApiClient.class);
		oauthClient = mock(WhopBuyerOAuthClient.class);
		when(oauthClient.isConfigured()).thenReturn(true);
		encryption = mock(CredentialEncryptionService.class);
		connections = mock(RelayServiceConnectionRepository.class);
		products = mock(RelayProductRepository.class);
		files = mock(RelayProductFileRepository.class);
		brands = mock(RelayBrandRepository.class);
		sections = mock(RelaySectionRepository.class);
		whopProducts = mock(RelayWhopProductRepository.class);
		listings = mock(RelayListingRepository.class);
		productService = mock(RelayProductService.class);
		fileStorage = mock(FileStorageService.class);
		TransactionTemplate tx = mock(TransactionTemplate.class);
		when(tx.execute(any())).thenAnswer(inv -> ((TransactionCallback) inv.getArgument(0)).doInTransaction(null));
		doAnswer(inv -> {
			((Consumer<TransactionStatus>) inv.getArgument(0)).accept(null);
			return null;
		}).when(tx).executeWithoutResult(any());

		service = new RelayWhopServiceImpl(
				client, oauthClient, encryption, connections, products, files,
				brands, sections, mock(RelayPocketRepository.class),
				whopProducts, listings,
				mock(RelayPartnershipRepository.class), mock(RelayThreadMessageRepository.class),
				mock(RelayAuditEventRepository.class), productService,
				fileStorage, new ObjectMapper(), tx);
		ReflectionTestUtils.setField(service, "publicApiUrl", "https://api.example.com/");

		RelayUser user = mock(RelayUser.class);
		when(user.getId()).thenReturn(7L);
		RelayUserPrincipal principal = new RelayUserPrincipal(user);
		SecurityContextHolder.getContext().setAuthentication(
				new UsernamePasswordAuthenticationToken(principal, null, principal.getAuthorities()));

		product = mock(RelayProduct.class);
		when(product.getId()).thenReturn(5L);
		when(product.getName()).thenReturn("Wi-Fi guide");
		when(product.getUser()).thenReturn(user);
		when(product.getStage()).thenReturn(RelayProductStage.PUBLISH);
		when(products.findByIdAndUserId(5L, 7L)).thenReturn(Optional.of(product));
		when(products.findById(5L)).thenReturn(Optional.of(product));
		when(products.save(any())).thenAnswer(inv -> inv.getArgument(0));
		when(files.findByProductIdOrderByIdAsc(5L)).thenReturn(List.of(new RelayProductFile()));

		RelaySection s1 = new RelaySection();
		s1.setTitle("1. Router placement");
		s1.setText("Place your router high and central in your home away from thick concrete walls, microwaves, and metal cabinets so every room receives a stable signal without dead zones. ".repeat(4));
		RelaySection s2 = new RelaySection();
		s2.setTitle("2. Channel tuning");
		s2.setText("Scan neighboring 2.4 GHz and 5 GHz networks and lock non-overlapping channels to prevent packet drops during video calls and gaming sessions. ".repeat(4));
		when(sections.findByProductIdOrderBySortOrderAscIdAsc(5L)).thenReturn(List.of(s1, s2));

		connection = new RelayServiceConnection();
		connection.setStatus(RelayServiceStatus.CONNECTED);
		connection.setEncryptedCredential("enc-key");
		connection.setExternalAccountId("biz_1");
		when(encryption.decrypt("enc-key")).thenReturn("whop-key-123");
		when(connections.findFirstByUserIdAndServiceIdIgnoreCaseAndStatusOrderByCreatedAtDesc(
				7L, "whop", RelayServiceStatus.CONNECTED)).thenReturn(Optional.of(connection));

		when(whopProducts.findByProductId(5L)).thenReturn(Optional.empty());
		when(whopProducts.saveAndFlush(any())).thenAnswer(inv -> {
			currentRow = inv.getArgument(0);
			return currentRow;
		});
		when(whopProducts.findById(any())).thenAnswer(inv -> Optional.ofNullable(currentRow));
		when(whopProducts.save(any())).thenAnswer(inv -> inv.getArgument(0));
		when(whopProducts.acquirePublishLock(any(), any(), any())).thenReturn(1);
		when(listings.findFirstByProductIdAndPlatformIgnoreCase(5L, "whop")).thenReturn(Optional.empty());

		Path coverPng = tempDir.resolve("cover.png");
		Files.write(coverPng, new byte[] { (byte) 0x89, 'P', 'N', 'G', 1, 2, 3, 4 });
		RelayBrand brand = new RelayBrand();
		brand.setCoverVariant(0);
		brand.setCoverImageKeysJson("[\"covers/cover.png\"]");
		when(brands.findByProductId(5L)).thenReturn(Optional.of(brand));
		when(fileStorage.resolvePath("covers/cover.png")).thenReturn(coverPng);

		when(client.uploadImage(anyString(), eq("cover.png"), anyString(), any()))
				.thenReturn(new WhopUploadedFile("file_cover_1", null));
		when(client.uploadImage(anyString(), eq("sample-page.png"), anyString(), any()))
				.thenReturn(new WhopUploadedFile("file_sample_1", null));
		when(client.findExistingProductByRedirectUrl(anyString(), anyString()))
				.thenReturn(Optional.empty());
		when(client.findExistingOneTimePlan(anyString(), any(), anyString(), any(), anyString()))
				.thenReturn(Optional.empty());
	}

	@AfterEach
	void clear() {
		SecurityContextHolder.clearContext();
	}

	private static RelayWhopPublishRequest request(String price) {
		RelayWhopPublishRequest request = new RelayWhopPublishRequest();
		request.setPrice(new BigDecimal(price));
		return request;
	}

	@Test
	void connectValidatesKeyRegistersWebhookAndStoresSecrets() {
		RelayServiceConnection fresh = new RelayServiceConnection();
		when(client.getCurrentAccount("whop-key-123")).thenReturn(new WhopApiClient.WhopAccount("biz_9", "Acme"));
		when(client.createWebhook(eq("whop-key-123"), anyString(), anyString(), any()))
				.thenReturn(new WhopApiClient.WhopWebhook("hook_1", "ws_secret"));
		when(encryption.encrypt(anyString())).thenAnswer(inv -> "enc:" + inv.getArgument(0));

		service.connect(fresh, " whop-key-123 ");

		assertEquals("biz_9", fresh.getExternalAccountId());
		assertEquals("Acme", fresh.getLabel());
		assertEquals(RelayServiceStatus.CONNECTED, fresh.getStatus());
		assertEquals("enc:whop-key-123", fresh.getEncryptedCredential());
		assertEquals("enc:ws_secret", fresh.getEncryptedWebhookSecret());
		assertEquals("hook_1", fresh.getWebhookExternalId());
	}

	@Test
	void getDraftDefaultsAffiliateToZeroAndDerivesSectionsAndBoundedSample() {
		RelayWhopDraftResponse draft = service.getDraft(5L).getData();

		assertNotNull(draft);
		assertEquals(0, BigDecimal.ZERO.compareTo(draft.affiliatePercent()));
		assertFalse(draft.hasSavedDraft());
		assertEquals(List.of("1. Router placement", "2. Channel tuning"), draft.sections());
		assertNotNull(draft.sampleExcerpt());
		assertTrue(draft.sampleExcerpt().length() < 600);
		assertTrue(draft.whopDescriptionPreview().contains("What's inside:"));
		assertTrue(draft.whopDescriptionPreview().length() <= 1500);
	}

	@Test
	void saveDraftPersistsEditsAndRejectsInvalidAffiliateAndLiveProduct() {
		RelayWhopDraftRequest invalid = new RelayWhopDraftRequest();
		invalid.setAffiliatePercent(new BigDecimal("-5"));
		assertThrows(BusinessRuleException.class, () -> service.saveDraft(5L, invalid));

		RelayWhopDraftRequest valid = new RelayWhopDraftRequest();
		valid.setTitle("Custom Wi-Fi Title");
		valid.setHeadline("Fix slow Wi-Fi today");
		valid.setDescription("Step-by-step home networking playbook.");
		valid.setPrice(new BigDecimal("19"));
		valid.setAffiliatePercent(BigDecimal.ZERO);
		service.saveDraft(5L, valid);

		ArgumentCaptor<RelayListing> saved = ArgumentCaptor.forClass(RelayListing.class);
		verify(listings).save(saved.capture());
		assertEquals("Custom Wi-Fi Title", saved.getValue().getTitle());
		assertEquals(0, BigDecimal.ZERO.compareTo(saved.getValue().getAffiliateRate()));

		// Once live, post-publish draft editing is rejected
		RelayWhopProduct live = new RelayWhopProduct();
		live.setCheckoutUrl("https://whop.com/checkout/plan_1");
		when(whopProducts.findByProductId(5L)).thenReturn(Optional.of(live));
		assertThrows(BusinessRuleException.class, () -> service.saveDraft(5L, valid));
	}

	@Test
	void publishDefaultsAffiliateToZeroUploadsSampleAndSendsSectionsInDescription() {
		when(client.createProduct(eq("whop-key-123"), any(WhopProductRequest.class)))
				.thenReturn(new WhopApiClient.WhopProduct("prod_1", "wifi", Boolean.TRUE));
		when(client.createPlan(eq("whop-key-123"), any(), eq("prod_1"), anyString(), any(), eq("USD")))
				.thenReturn(new WhopApiClient.WhopPlan("plan_1", "https://whop.com/checkout/plan_1"));

		RelayWhopPublishRequest req = request("29");
		req.setDescription("Fix your home Wi-Fi in one afternoon.");
		service.publish(5L, req);

		ArgumentCaptor<WhopProductRequest> cap = ArgumentCaptor.forClass(WhopProductRequest.class);
		verify(client).createProduct(eq("whop-key-123"), cap.capture());
		WhopProductRequest sent = cap.getValue();
		assertEquals(0, BigDecimal.ZERO.compareTo(sent.affiliatePercent()));
		assertTrue(sent.description().contains("Fix your home Wi-Fi in one afternoon."));
		assertTrue(sent.description().contains("1. Router placement"));
		assertTrue(sent.description().length() <= 1500);
		assertEquals(2, sent.galleryImages().size());
		assertEquals("file_cover_1", sent.galleryImages().get(0).id());
		assertEquals("file_sample_1", sent.galleryImages().get(1).id());
		assertTrue(sent.redirectPurchaseUrl().startsWith("https://api.example.com/api/public/deliveries/"));
	}

	@Test
	void retryAfterIncompleteSetupUpdatesExistingProductWithoutCreatingDuplicate() {
		RelayWhopProduct partial = new RelayWhopProduct();
		partial.setProduct(product);
		partial.setExternalProductId("prod_existing");
		partial.setExternalCompanyId("biz_1");
		partial.setDeliveryToken("tok_existing");
		currentRow = partial;
		when(whopProducts.findByProductId(5L)).thenReturn(Optional.of(partial));
		when(client.updateProduct(eq("whop-key-123"), eq("prod_existing"), any(WhopProductRequest.class)))
				.thenReturn(new WhopApiClient.WhopProduct("prod_existing", "wifi", Boolean.TRUE));
		when(client.createPlan(eq("whop-key-123"), any(), eq("prod_existing"), anyString(), any(), eq("USD")))
				.thenReturn(new WhopApiClient.WhopPlan("plan_retry", "https://whop.com/checkout/plan_retry"));

		service.publish(5L, request("29"));

		verify(client, never()).createProduct(anyString(), any(WhopProductRequest.class));
		verify(client).updateProduct(eq("whop-key-123"), eq("prod_existing"), any(WhopProductRequest.class));
		verify(client).createPlan(eq("whop-key-123"), any(), eq("prod_existing"), anyString(), eq(new BigDecimal("29.00")), eq("USD"));
	}

	@Test
	void accountMismatchBlocksPublishingInsteadOfPretendingTransfer() {
		RelayWhopProduct otherAccount = new RelayWhopProduct();
		otherAccount.setProduct(product);
		otherAccount.setExternalProductId("prod_old");
		otherAccount.setExternalCompanyId("biz_other");
		when(whopProducts.findByProductId(5L)).thenReturn(Optional.of(otherAccount));

		BusinessRuleException ex = assertThrows(BusinessRuleException.class, () -> service.publish(5L, request("29")));
		assertTrue(ex.getMessage().contains("biz_other"));
		verify(client, never()).createProduct(anyString(), any(WhopProductRequest.class));
	}

	@Test
	void publishIsIdempotentWhenAlreadyLive() {
		RelayWhopProduct live = new RelayWhopProduct();
		live.setExternalCompanyId("biz_1");
		live.setCheckoutUrl("https://whop.com/checkout/plan_1");
		when(whopProducts.findByProductId(5L)).thenReturn(Optional.of(live));

		service.publish(5L, request("29"));

		verify(client, never()).createProduct(anyString(), any(WhopProductRequest.class));
		verify(client, never()).createPlan(anyString(), any(), anyString(), anyString(), any(), anyString());
		verify(productService).getProduct(5L);
	}

	@Test
	void publishDoesNotRequireBuyerOAuth() {
		when(oauthClient.isConfigured()).thenReturn(false);
		when(client.createProduct(eq("whop-key-123"), any(WhopProductRequest.class)))
				.thenReturn(new WhopApiClient.WhopProduct("prod_1", "wifi", Boolean.TRUE));
		when(client.createPlan(eq("whop-key-123"), any(), eq("prod_1"), anyString(), any(), eq("USD")))
				.thenReturn(new WhopApiClient.WhopPlan("plan_1", "https://whop.com/checkout/plan_1"));

		service.publish(5L, request("29"));

		verify(client).createProduct(eq("whop-key-123"), any(WhopProductRequest.class));
	}

	@Test
	void publishRejectsOverlongDescriptionInsteadOfSilentlyShortening() {
		RelayWhopPublishRequest req = request("29");
		req.setDescription("A".repeat(1490));

		BusinessRuleException ex = assertThrows(BusinessRuleException.class, () -> service.publish(5L, req));
		assertTrue(ex.getMessage().contains("1500"));
		verify(client, never()).createProduct(anyString(), any(WhopProductRequest.class));
	}

	@Test
	void publishRejectsMissingCoverImageInsteadOfPublishingWithoutIt() {
		RelayBrand brand = new RelayBrand();
		brand.setCoverVariant(0);
		brand.setCoverImageKeysJson("[\"covers/missing-cover.png\"]");
		when(brands.findByProductId(5L)).thenReturn(Optional.of(brand));
		when(fileStorage.resolvePath("covers/missing-cover.png"))
				.thenReturn(Path.of("/nonexistent/relay/missing-cover.png"));

		BusinessRuleException ex = assertThrows(BusinessRuleException.class, () -> service.publish(5L, request("29")));
		assertTrue(ex.getMessage().toLowerCase().contains("cover"));
		verify(client, never()).createProduct(anyString(), any(WhopProductRequest.class));
	}

	@Test
	void publishRejectsWhenNoCoverImageKeyExists() {
		when(brands.findByProductId(5L)).thenReturn(Optional.empty());

		BusinessRuleException ex = assertThrows(BusinessRuleException.class, () -> service.publish(5L, request("29")));
		assertTrue(ex.getMessage().toLowerCase().contains("cover"));
		verify(client, never()).createProduct(anyString(), any(WhopProductRequest.class));
	}

	@Test
	void publishUploadsTemplateCoverFromPreviewWhenNoGeneratedCoverExists() {
		when(brands.findByProductId(5L)).thenReturn(Optional.empty());
		when(client.createProduct(eq("whop-key-123"), any(WhopProductRequest.class)))
				.thenReturn(new WhopApiClient.WhopProduct("prod_1", "wifi", Boolean.TRUE));
		when(client.createPlan(eq("whop-key-123"), any(), eq("prod_1"), anyString(), any(), eq("USD")))
				.thenReturn(new WhopApiClient.WhopPlan("plan_1", "https://whop.com/checkout/plan_1"));
		byte[] png = new byte[] { (byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A, 0, 0, 0, 0 };

		RelayWhopPublishRequest req = request("29");
		req.setTemplateCoverPng(java.util.Base64.getEncoder().encodeToString(png));
		service.publish(5L, req);

		verify(client).uploadImage(eq("whop-key-123"), eq("cover.png"), eq("image/png"), eq(png));
		ArgumentCaptor<WhopProductRequest> cap = ArgumentCaptor.forClass(WhopProductRequest.class);
		verify(client).createProduct(eq("whop-key-123"), cap.capture());
		assertEquals("file_cover_1", cap.getValue().galleryImages().get(0).id());
	}

	@Test
	void publishRejectsTemplateCoverThatIsNotPng() {
		when(brands.findByProductId(5L)).thenReturn(Optional.empty());
		RelayWhopPublishRequest req = request("29");
		req.setTemplateCoverPng(java.util.Base64.getEncoder().encodeToString("not an image".getBytes()));

		BusinessRuleException ex = assertThrows(BusinessRuleException.class, () -> service.publish(5L, req));
		assertTrue(ex.getMessage().contains("PNG"));
		verify(client, never()).createProduct(anyString(), any(WhopProductRequest.class));
	}

	@Test
	void publishRejectsOverlappingRequestWhenAtomicDbLockNotAcquired() {
		RelayWhopProduct locked = new RelayWhopProduct();
		locked.setId(42L);
		locked.setProduct(product);
		locked.setExternalCompanyId("biz_1");
		when(whopProducts.findByProductId(5L)).thenReturn(Optional.of(locked));
		when(whopProducts.acquirePublishLock(eq(42L), any(), any())).thenReturn(0);

		assertThrows(ResourceConflictException.class, () -> service.publish(5L, request("29")));
		verify(client, never()).createProduct(anyString(), any(WhopProductRequest.class));
	}

	@Test
	void retryAdoptsExistingProductByRedirectUrlAfterCrashBeforeExternalIdSave() {
		RelayWhopProduct crashed = new RelayWhopProduct();
		crashed.setId(55L);
		crashed.setProduct(product);
		crashed.setExternalCompanyId("biz_1");
		crashed.setDeliveryToken("tok_crashed");
		currentRow = crashed;
		when(whopProducts.findByProductId(5L)).thenReturn(Optional.of(crashed));
		when(whopProducts.acquirePublishLock(eq(55L), any(), any())).thenReturn(1);
		when(client.findExistingProductByRedirectUrl(
				"whop-key-123", "https://api.example.com/api/public/deliveries/tok_crashed"))
				.thenReturn(Optional.of(new WhopApiClient.WhopProduct("prod_recovered", "wifi", null)));
		when(client.updateProduct(eq("whop-key-123"), eq("prod_recovered"), any(WhopProductRequest.class)))
				.thenReturn(new WhopApiClient.WhopProduct("prod_recovered", "wifi", Boolean.TRUE));
		when(client.createPlan(eq("whop-key-123"), any(), eq("prod_recovered"), anyString(), any(), eq("USD")))
				.thenReturn(new WhopApiClient.WhopPlan("plan_1", "https://whop.com/checkout/plan_1"));

		service.publish(5L, request("29"));

		verify(client, never()).createProduct(anyString(), any(WhopProductRequest.class));
		verify(client).updateProduct(eq("whop-key-123"), eq("prod_recovered"), any(WhopProductRequest.class));
		assertEquals("prod_recovered", currentRow.getExternalProductId());
	}

	@Test
	void retryAdoptsExistingMatchingPlanInsteadOfCreatingDuplicate() {
		RelayWhopProduct partial = new RelayWhopProduct();
		partial.setProduct(product);
		partial.setExternalProductId("prod_existing");
		partial.setExternalCompanyId("biz_1");
		partial.setDeliveryToken("tok_existing");
		currentRow = partial;
		when(whopProducts.findByProductId(5L)).thenReturn(Optional.of(partial));
		when(client.updateProduct(eq("whop-key-123"), eq("prod_existing"), any(WhopProductRequest.class)))
				.thenReturn(new WhopApiClient.WhopProduct("prod_existing", "wifi", Boolean.TRUE));
		when(client.findExistingOneTimePlan(eq("whop-key-123"), any(), eq("prod_existing"), eq(new BigDecimal("29.00")), eq("USD")))
				.thenReturn(Optional.of(new WhopApiClient.WhopPlan("plan_adopted", "https://whop.com/checkout/plan_adopted")));

		service.publish(5L, request("29"));

		verify(client, never()).createPlan(anyString(), any(), anyString(), anyString(), any(), anyString());
		assertEquals("plan_adopted", currentRow.getExternalPlanId());
		assertEquals("https://whop.com/checkout/plan_adopted", currentRow.getCheckoutUrl());
	}
}
