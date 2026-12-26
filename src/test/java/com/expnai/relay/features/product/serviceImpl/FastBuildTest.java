package com.expnai.relay.features.product.serviceImpl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.lang.reflect.Constructor;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

import com.expnai.relay.common.exception.BusinessRuleException;
import com.expnai.relay.common.persistence.AuditUserContext;
import com.expnai.relay.common.web.ApiResponse;
import com.expnai.relay.domain.entity.RelayAuditEvent;
import com.expnai.relay.domain.entity.RelayBrand;
import com.expnai.relay.domain.entity.RelayPassage;
import com.expnai.relay.domain.entity.RelayPocket;
import com.expnai.relay.domain.entity.RelayProduct;
import com.expnai.relay.domain.entity.RelayProductFile;
import com.expnai.relay.domain.entity.RelaySection;
import com.expnai.relay.domain.entity.RelaySource;
import com.expnai.relay.domain.entity.RelaySourceProfile;
import com.expnai.relay.domain.entity.RelayThreadMessage;
import com.expnai.relay.domain.entity.RelayUser;
import com.expnai.relay.domain.enums.RelayBuildMode;
import com.expnai.relay.domain.enums.RelayProductStage;
import com.expnai.relay.domain.enums.RelayProductType;
import com.expnai.relay.domain.enums.RelaySectionStatus;
import com.expnai.relay.domain.enums.RelaySourceKind;
import com.expnai.relay.domain.enums.RelaySourceStatus;
import com.expnai.relay.domain.enums.RelayThreadWho;
import com.expnai.relay.domain.repository.RelayAiUsageEventRepository;
import com.expnai.relay.domain.repository.RelayAuditEventRepository;
import com.expnai.relay.domain.repository.RelayBrandRepository;
import com.expnai.relay.domain.repository.RelayCitationRepository;
import com.expnai.relay.domain.repository.RelayPassageRepository;
import com.expnai.relay.domain.repository.RelayPocketRepository;
import com.expnai.relay.domain.repository.RelayProductFileRepository;
import com.expnai.relay.domain.repository.RelayProductRepository;
import com.expnai.relay.domain.repository.RelaySectionRepository;
import com.expnai.relay.domain.repository.RelaySourceProfileRepository;
import com.expnai.relay.domain.repository.RelaySourceRepository;
import com.expnai.relay.domain.repository.RelayThreadMessageRepository;
import com.expnai.relay.domain.repository.RelayUserRepository;
import com.expnai.relay.features.ai.AiPricingService;
import com.expnai.relay.features.ai.ListingLlmService;
import com.expnai.relay.features.ai.RelayAiCredentialService;
import com.expnai.relay.features.auth.security.RelayUserPrincipal;
import com.expnai.relay.features.product.dto.request.RelayCreateProductRequest;
import com.expnai.relay.features.product.dto.request.RelaySourceInputDto;
import com.expnai.relay.features.product.export.ReadyExportWorker;
import com.expnai.relay.features.product.ingest.BrandingGenerationWorker;
import com.expnai.relay.features.product.ingest.ManuscriptGenerationWorker;
import com.expnai.relay.features.product.ingest.PocketGenerationWorker;
import com.expnai.relay.features.product.ingest.ProductTypePriceWorker;
import com.expnai.relay.features.product.ingest.SourceIngestionWorker;
import com.expnai.relay.features.product.ingest.SourceQualityService;
import com.expnai.relay.features.product.ingest.StructureGenerationWorker;
import com.expnai.relay.features.product.mapper.RelayProductMapper;
import com.expnai.relay.features.product.service.RelayDistributePromoteReader;
import com.expnai.relay.features.product.sse.ProductSseHub;
import com.expnai.relay.features.product.storage.FileStorageService;
import com.expnai.relay.features.whop.service.RelayWhopCommerceReader;
import com.fasterxml.jackson.databind.ObjectMapper;

class FastBuildTest {

	private static final Long USER_ID = 1L;
	private static final Long PRODUCT_ID = 10L;

	private RelayProductRepository productRepository;
	private RelaySourceRepository sourceRepository;
	private RelayPassageRepository passageRepository;
	private RelaySourceProfileRepository profileRepository;
	private RelayPocketRepository pocketRepository;
	private RelaySectionRepository sectionRepository;
	private RelayCitationRepository citationRepository;
	private RelayBrandRepository brandRepository;
	private RelayProductFileRepository productFileRepository;
	private RelayThreadMessageRepository threadRepository;
	private RelayAuditEventRepository auditRepository;
	private RelayUserRepository userRepository;
	private RelayAiUsageEventRepository aiUsageEventRepository;
	private RelayAiCredentialService credentialService;
	private AiPricingService aiPricingService;
	private RelayProductMapper productMapper;
	private FileStorageService fileStorageService;
	private RelayWhopCommerceReader whopCommerceReader;
	private RelayDistributePromoteReader distributePromoteReader;
	private ListingLlmService listingLlmService;
	private SourceQualityService sourceQualityService;
	private SourceIngestionWorker sourceIngestionWorker;
	private PocketGenerationWorker pocketGenerationWorker;
	private ProductTypePriceWorker productTypePriceWorker;
	private StructureGenerationWorker structureGenerationWorker;
	private ManuscriptGenerationWorker manuscriptGenerationWorker;
	private BrandingGenerationWorker brandingGenerationWorker;
	private ReadyExportWorker readyExportWorker;
	private ProductSseHub productSseHub;
	private ObjectMapper objectMapper;

	private RelayProductServiceImpl service;
	private RelayUser user;
	private final List<RelayThreadMessage> savedMessages = new ArrayList<>();
	private final List<RelayAuditEvent> savedAudits = new ArrayList<>();

	@BeforeEach
	void setUp() throws Exception {
		productRepository = mock(RelayProductRepository.class);
		sourceRepository = mock(RelaySourceRepository.class);
		passageRepository = mock(RelayPassageRepository.class);
		profileRepository = mock(RelaySourceProfileRepository.class);
		pocketRepository = mock(RelayPocketRepository.class);
		sectionRepository = mock(RelaySectionRepository.class);
		citationRepository = mock(RelayCitationRepository.class);
		brandRepository = mock(RelayBrandRepository.class);
		productFileRepository = mock(RelayProductFileRepository.class);
		threadRepository = mock(RelayThreadMessageRepository.class);
		auditRepository = mock(RelayAuditEventRepository.class);
		userRepository = mock(RelayUserRepository.class);
		aiUsageEventRepository = mock(RelayAiUsageEventRepository.class);
		credentialService = mock(RelayAiCredentialService.class);
		aiPricingService = mock(AiPricingService.class);
		productMapper = mock(RelayProductMapper.class);
		fileStorageService = mock(FileStorageService.class);
		whopCommerceReader = mock(RelayWhopCommerceReader.class);
		distributePromoteReader = mock(RelayDistributePromoteReader.class);
		listingLlmService = mock(ListingLlmService.class);
		sourceQualityService = mock(SourceQualityService.class);
		sourceIngestionWorker = mock(SourceIngestionWorker.class);
		pocketGenerationWorker = mock(PocketGenerationWorker.class);
		productTypePriceWorker = mock(ProductTypePriceWorker.class);
		structureGenerationWorker = mock(StructureGenerationWorker.class);
		manuscriptGenerationWorker = mock(ManuscriptGenerationWorker.class);
		brandingGenerationWorker = mock(BrandingGenerationWorker.class);
		readyExportWorker = mock(ReadyExportWorker.class);
		productSseHub = mock(ProductSseHub.class);
		objectMapper = new ObjectMapper();

		user = new RelayUser();
		user.setId(USER_ID);
		user.setEmail("owner@example.com");
		SecurityContextHolder.getContext().setAuthentication(
				new UsernamePasswordAuthenticationToken(new RelayUserPrincipal(user), null, List.of()));

		when(userRepository.findById(USER_ID)).thenReturn(Optional.of(user));
		when(productRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
		when(productRepository.saveAndFlush(any())).thenAnswer(inv -> inv.getArgument(0));
		when(sourceRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
		when(threadRepository.save(any())).thenAnswer(inv -> {
			RelayThreadMessage message = inv.getArgument(0);
			savedMessages.add(message);
			return message;
		});
		when(auditRepository.save(any())).thenAnswer(inv -> {
			RelayAuditEvent event = inv.getArgument(0);
			savedAudits.add(event);
			return event;
		});
		when(aiPricingService.estimateRemainingUsd(any(), anyInt(), anyInt(), anyInt()))
				.thenReturn(Optional.of(BigDecimal.valueOf(2, 2)));
		when(aiPricingService.estimateSourcesUsd()).thenReturn(Optional.empty());
		when(aiPricingService.estimatePocketsUsd()).thenReturn(Optional.empty());
		when(aiPricingService.estimateManuscriptUsd(anyInt())).thenReturn(Optional.empty());
		when(aiPricingService.estimateBrandingUsd()).thenReturn(Optional.empty());
		when(productMapper.toDto(any(), any(), any(), any(), any(), any(), any(), any(), any()))
				.thenReturn(null);
		when(whopCommerceReader.enrich(any(), anyLong())).thenAnswer(inv -> inv.getArgument(0));
		when(distributePromoteReader.enrich(any(), anyLong())).thenAnswer(inv -> inv.getArgument(0));

		Constructor<?> constructor = RelayProductServiceImpl.class.getDeclaredConstructors()[0];
		constructor.setAccessible(true);
		Class<?>[] types = constructor.getParameterTypes();
		Object[] args = new Object[types.length];
		for (int i = 0; i < types.length; i++) {
			args[i] = dependencyFor(types[i]);
		}
		service = (RelayProductServiceImpl) constructor.newInstance(args);
	}

	@AfterEach
	void tearDown() {
		SecurityContextHolder.clearContext();
		AuditUserContext.clear();
	}

	private Object dependencyFor(Class<?> type) {
		if (type == RelayProductRepository.class) return productRepository;
		if (type == RelaySourceRepository.class) return sourceRepository;
		if (type == RelayPassageRepository.class) return passageRepository;
		if (type == RelaySourceProfileRepository.class) return profileRepository;
		if (type == RelayPocketRepository.class) return pocketRepository;
		if (type == RelaySectionRepository.class) return sectionRepository;
		if (type == RelayCitationRepository.class) return citationRepository;
		if (type == RelayBrandRepository.class) return brandRepository;
		if (type == RelayProductFileRepository.class) return productFileRepository;
		if (type == RelayThreadMessageRepository.class) return threadRepository;
		if (type == RelayAuditEventRepository.class) return auditRepository;
		if (type == RelayUserRepository.class) return userRepository;
		if (type == RelayAiUsageEventRepository.class) return aiUsageEventRepository;
		if (type == RelayAiCredentialService.class) return credentialService;
		if (type == AiPricingService.class) return aiPricingService;
		if (type == RelayProductMapper.class) return productMapper;
		if (type == FileStorageService.class) return fileStorageService;
		if (type == RelayWhopCommerceReader.class) return whopCommerceReader;
		if (type == RelayDistributePromoteReader.class) return distributePromoteReader;
		if (type == ListingLlmService.class) return listingLlmService;
		if (type == SourceQualityService.class) return sourceQualityService;
		if (type == SourceIngestionWorker.class) return sourceIngestionWorker;
		if (type == PocketGenerationWorker.class) return pocketGenerationWorker;
		if (type == ProductTypePriceWorker.class) return productTypePriceWorker;
		if (type == StructureGenerationWorker.class) return structureGenerationWorker;
		if (type == ManuscriptGenerationWorker.class) return manuscriptGenerationWorker;
		if (type == BrandingGenerationWorker.class) return brandingGenerationWorker;
		if (type == ReadyExportWorker.class) return readyExportWorker;
		if (type == ProductSseHub.class) return productSseHub;
		if (type == ObjectMapper.class) return objectMapper;
		return mock(type);
	}

	private RelayProduct fastProduct(int step, String status) {
		RelayProduct product = new RelayProduct();
		product.setId(PRODUCT_ID);
		product.setUser(user);
		product.setMode(RelayBuildMode.FAST);
		product.setStage(RelayProductStage.BUILD);
		product.setBuildStep(step);
		product.setStepStatus(status);
		return product;
	}

	private RelayProduct guidedProduct(int step, String status) {
		RelayProduct product = fastProduct(step, status);
		product.setMode(RelayBuildMode.GUIDED);
		return product;
	}

	private RelayPocket pocket(long id, String niche, boolean recommended, int pain, int worse, int power, int speed) {
		RelayPocket pocket = new RelayPocket();
		pocket.setId(id);
		pocket.setNiche(niche);
		pocket.setRecommended(recommended);
		pocket.setScoresJson("{\"pain\":" + pain + ",\"worse\":" + worse
				+ ",\"power\":" + power + ",\"speed\":" + speed + "}");
		return pocket;
	}

	private RelaySection section(long id) {
		RelaySection section = new RelaySection();
		section.setId(id);
		section.setTitle("Section " + id);
		section.setStatus(RelaySectionStatus.TODO);
		return section;
	}

	private RelaySection doneSection(long id) {
		RelaySection section = section(id);
		section.setStatus(RelaySectionStatus.DONE);
		return section;
	}

	private RelaySourceProfile profile(boolean viable) {
		RelaySourceProfile profile = new RelaySourceProfile();
		profile.setViable(viable);
		return profile;
	}

	private void stubLocked(RelayProduct product) {
		when(productRepository.findByIdForUpdate(PRODUCT_ID)).thenReturn(Optional.of(product));
	}

	private void stubOwned(RelayProduct product) {
		when(productRepository.findByIdAndUserIdForUpdate(PRODUCT_ID, USER_ID)).thenReturn(Optional.of(product));
	}

	private void stubOwnedRead(RelayProduct product) {
		when(productRepository.findByIdAndUserId(PRODUCT_ID, USER_ID)).thenReturn(Optional.of(product));
	}

	private List<String> youMessages() {
		return savedMessages.stream()
				.filter(message -> message.getWho() == RelayThreadWho.YOU)
				.map(RelayThreadMessage::getText)
				.toList();
	}

	private List<String> relayMessages() {
		return savedMessages.stream()
				.filter(message -> message.getWho() == RelayThreadWho.RELAY)
				.map(RelayThreadMessage::getText)
				.toList();
	}

	private void assertNoYouMessage() {
		assertTrue(youMessages().isEmpty(), "expected no YOU messages but got: " + youMessages());
	}

	private void assertRelayMessage(String expected) {
		assertTrue(relayMessages().contains(expected),
				"expected RELAY message '" + expected + "' in " + relayMessages());
	}

	@Test
	void step0ViableAdvances() {
		RelayProduct product = fastProduct(0, "review");
		when(profileRepository.findByProductId(PRODUCT_ID)).thenReturn(Optional.of(profile(true)));
		stubLocked(product);
		service.continueFastBuild(PRODUCT_ID);
		assertEquals(1, product.getBuildStep());
		assertEquals("running", product.getStepStatus());
		verify(sourceIngestionWorker, never()).ingestAndSummarizeAsync(anyLong(), anyLong(), any(), any());
	}

	@Test
	void step0NonViableStops() {
		RelayProduct product = fastProduct(0, "review");
		when(profileRepository.findByProductId(PRODUCT_ID)).thenReturn(Optional.of(profile(false)));
		stubLocked(product);
		service.continueFastBuild(PRODUCT_ID);
		assertEquals(0, product.getBuildStep());
		assertEquals("review", product.getStepStatus());
	}

	@Test
	void step1PicksRecommended() {
		RelayProduct product = fastProduct(1, "review");
		when(pocketRepository.findByProductIdOrderByIdAsc(PRODUCT_ID)).thenReturn(List.of(
				pocket(1L, "Low", false, 10, 10, 10, 10),
				pocket(2L, "Best", true, 1, 1, 1, 1)));
		stubLocked(product);
		service.continueFastBuild(PRODUCT_ID);
		assertEquals(2L, product.getChosenPocket().getId());
		assertEquals(2, product.getBuildStep());
		assertNoYouMessage();
		assertRelayMessage("Fast mode picked **Best**, the recommended pocket. You can change it when the first section is ready.");
	}

	@Test
	void step1NoRecommendedUsesHighestScore() {
		RelayProduct product = fastProduct(1, "review");
		when(pocketRepository.findByProductIdOrderByIdAsc(PRODUCT_ID)).thenReturn(List.of(
				pocket(1L, "Low", false, 10, 10, 10, 10),
				pocket(2L, "High", false, 90, 90, 90, 90)));
		stubLocked(product);
		service.continueFastBuild(PRODUCT_ID);
		assertEquals(2L, product.getChosenPocket().getId());
		assertRelayMessage("Fast mode picked **High**, the highest scoring pocket. You can change it when the first section is ready.");
	}

	@Test
	void step2UsesRecommendedType() throws Exception {
		RelayProduct product = fastProduct(2, "review");
		product.setTypePriceSuggestionsJson(new ObjectMapper().writeValueAsString(Map.of(
				"ebook", Map.of("price", "$9", "recommended", true),
				"workbook", Map.of("price", "$12"))));
		stubLocked(product);
		service.continueFastBuild(PRODUCT_ID);
		assertEquals(RelayProductType.EBOOK, product.getProductType());
		assertEquals(3, product.getBuildStep());
		assertNoYouMessage();
	}

	@Test
	void step2FallsBackToEbook() {
		RelayProduct product = fastProduct(2, "review");
		product.setTypePriceSuggestionsJson("{\"workbook\":{\"price\":\"$12\"}}");
		stubLocked(product);
		service.continueFastBuild(PRODUCT_ID);
		assertEquals(RelayProductType.EBOOK, product.getProductType());
		assertRelayMessage("Fast mode picked **eBook / guide**, a safe default for this pocket. You can change it when the first section is ready.");
	}

	@Test
	void step3ApprovesAndStartsManuscript() {
		RelayProduct product = fastProduct(3, "review");
		when(sectionRepository.findByProductIdOrderBySortOrderAscIdAsc(PRODUCT_ID)).thenReturn(List.of(section(1L)));
		stubLocked(product);
		service.continueFastBuild(PRODUCT_ID);
		assertEquals(4, product.getBuildStep());
		assertEquals("running", product.getStepStatus());
		verify(manuscriptGenerationWorker, atLeastOnce()).generateManuscriptAsync(anyLong(), anyLong(), any(), any());
	}

	@Test
	void step4NeverAutoApproves() {
		RelayProduct product = fastProduct(4, "review");
		stubLocked(product);
		service.continueFastBuild(PRODUCT_ID);
		assertEquals(4, product.getBuildStep());
		assertEquals("review", product.getStepStatus());
		verify(manuscriptGenerationWorker, never()).generateManuscriptAsync(anyLong(), anyLong(), any(), any());
	}

	@Test
	void stepNoteStopsOnce() {
		RelayProduct product = fastProduct(1, "review");
		product.setStepNote("make it about dogs");
		when(pocketRepository.findByProductIdOrderByIdAsc(PRODUCT_ID)).thenReturn(List.of(pocket(1L, "Dogs", true, 1, 1, 1, 1)));
		stubLocked(product);
		service.continueFastBuild(PRODUCT_ID);
		assertEquals(1, product.getBuildStep());
		assertNull(product.getChosenPocket());
	}

	@Test
	void pausedAndCancelledDoNothing() {
		RelayProduct paused = fastProduct(1, "review");
		paused.setStage(RelayProductStage.PAUSED);
		stubLocked(paused);
		service.continueFastBuild(PRODUCT_ID);
		assertEquals(1, paused.getBuildStep());

		RelayProduct cancelled = fastProduct(1, "review");
		cancelled.setCancelled(true);
		when(productRepository.findByIdForUpdate(PRODUCT_ID)).thenReturn(Optional.of(cancelled));
		service.continueFastBuild(PRODUCT_ID);
		assertEquals(1, cancelled.getBuildStep());
	}

	@Test
	void guidedDoesNothing() {
		RelayProduct product = fastProduct(1, "review");
		product.setMode(RelayBuildMode.GUIDED);
		stubLocked(product);
		service.continueFastBuild(PRODUCT_ID);
		assertEquals(1, product.getBuildStep());
		assertNull(product.getChosenPocket());
	}

	@Test
	void duplicateEventAdvancesOncePerStep() {
		RelayProduct product = fastProduct(1, "review");
		when(pocketRepository.findByProductIdOrderByIdAsc(PRODUCT_ID)).thenReturn(List.of(pocket(1L, "Dogs", true, 1, 1, 1, 1)));
		stubLocked(product);
		service.continueFastBuild(PRODUCT_ID);
		assertEquals(2, product.getBuildStep());
		service.continueFastBuild(PRODUCT_ID);
		assertEquals(2, product.getBuildStep());
	}

	@Test
	void missingKeyLeavesTodo() {
		RelayProduct product = fastProduct(1, "todo");
		stubLocked(product);
		service.continueFastBuild(PRODUCT_ID);
		assertEquals("todo", product.getStepStatus());
		assertEquals(1, product.getBuildStep());
	}

	@Test
	void reopenPocketAtGate() {
		RelayProduct product = fastProduct(4, "gate");
		product.setProductType(RelayProductType.EBOOK);
		product.setWordCount(500);
		product.setVoiceApproved(true);
		stubOwned(product);
		service.reopenFastChoice(PRODUCT_ID, "pocket");
		assertEquals(1, product.getBuildStep());
		assertEquals("review", product.getStepStatus());
		assertNull(product.getChosenPocket());
		assertNull(product.getProductType());
		assertEquals(0, product.getWordCount());
		assertFalse(product.isVoiceApproved());
		verify(sectionRepository).deleteHardByProductId(PRODUCT_ID);
	}

	@Test
	void reopenTypeKeepsSuggestions() {
		RelayProduct product = fastProduct(4, "gate");
		product.setTypePriceSuggestionsJson("{\"ebook\":{}}");
		stubOwned(product);
		service.reopenFastChoice(PRODUCT_ID, "type");
		assertEquals(2, product.getBuildStep());
		assertEquals("review", product.getStepStatus());
		assertEquals("{\"ebook\":{}}", product.getTypePriceSuggestionsJson());
	}

	@Test
	void reopenRefusals() {
		RelayProduct review = fastProduct(4, "review");
		stubOwned(review);
		assertThrows(BusinessRuleException.class, () -> service.reopenFastChoice(PRODUCT_ID, "pocket"));

		RelayProduct guided = fastProduct(4, "gate");
		guided.setMode(RelayBuildMode.GUIDED);
		when(productRepository.findByIdAndUserIdForUpdate(PRODUCT_ID, USER_ID)).thenReturn(Optional.of(guided));
		assertThrows(BusinessRuleException.class, () -> service.reopenFastChoice(PRODUCT_ID, "pocket"));

		RelayProduct bad = fastProduct(4, "gate");
		when(productRepository.findByIdAndUserIdForUpdate(PRODUCT_ID, USER_ID)).thenReturn(Optional.of(bad));
		assertThrows(BusinessRuleException.class, () -> service.reopenFastChoice(PRODUCT_ID, "structure"));
	}

	@Test
	void fastEstimateUsesRemainingUsd() {
		ApiResponse<Map<String, Object>> response = service.fastEstimate(true);
		assertEquals(BigDecimal.valueOf(2, 2), response.getData().get("usd"));
	}

	@Test
	void createFastTopicOnlyStartsPockets() {
		RelayCreateProductRequest request = new RelayCreateProductRequest();
		request.setMode("fast");
		request.setInput("habit tracker");
		when(credentialService.requireChatModelKey(USER_ID)).thenThrow(new BusinessRuleException("Connect your Google Gemini API key"));
		service.createProduct(request);
		verify(productRepository, atLeastOnce()).save(any());
	}

	@Test
	void createGuidedDoesNotAutoStart() {
		RelayCreateProductRequest request = new RelayCreateProductRequest();
		request.setMode("guided");
		request.setInput("habit tracker");
		service.createProduct(request);
		verify(credentialService, never()).requireChatModelKey(anyLong());
	}

	@Test
	void chainFromStep0ToGateStartsEachWorkerOnce() {
		SecurityContextHolder.clearContext();
		RelayProduct product = fastProduct(0, "review");
		when(profileRepository.findByProductId(PRODUCT_ID)).thenReturn(Optional.of(profile(true)));
		when(pocketRepository.findByProductIdOrderByIdAsc(PRODUCT_ID)).thenReturn(List.of());
		stubLocked(product);

		service.continueFastBuild(PRODUCT_ID);
		assertEquals(1, product.getBuildStep());
		assertEquals("running", product.getStepStatus());
		verify(pocketGenerationWorker, atLeastOnce()).generatePocketsAsync(eq(PRODUCT_ID), eq(USER_ID), any());

		// Simulate the pocket worker finishing: pockets exist, step 1 in review.
		product.setBuildStep(1);
		product.setStepStatus("review");
		product.setStepNote(null);
		when(pocketRepository.findByProductIdOrderByIdAsc(PRODUCT_ID))
				.thenReturn(List.of(pocket(1L, "Dogs", true, 10, 10, 10, 10)));
		service.continueFastBuild(PRODUCT_ID);
		assertEquals(2, product.getBuildStep());
		assertEquals("running", product.getStepStatus());
		verify(productTypePriceWorker, atLeastOnce()).suggestPricesAsync(eq(PRODUCT_ID), eq(USER_ID), any());

		// Simulate the type worker finishing: suggestions exist, step 2 in review.
		product.setBuildStep(2);
		product.setStepStatus("review");
		product.setStepNote(null);
		product.setTypePriceSuggestionsJson("{\"ebook\":{\"price\":\"$9\",\"recommended\":true}}");
		service.continueFastBuild(PRODUCT_ID);
		assertEquals(3, product.getBuildStep());
		assertEquals("running", product.getStepStatus());
		verify(structureGenerationWorker, atLeastOnce()).generateStructureAsync(eq(PRODUCT_ID), eq(USER_ID), any(), any());

		// Simulate the structure worker finishing: sections exist, step 3 in review.
		product.setBuildStep(3);
		product.setStepStatus("review");
		product.setStepNote(null);
		when(sectionRepository.findByProductIdOrderBySortOrderAscIdAsc(PRODUCT_ID)).thenReturn(List.of(section(1L)));
		service.continueFastBuild(PRODUCT_ID);
		assertEquals(4, product.getBuildStep());
		assertEquals("running", product.getStepStatus());
		verify(manuscriptGenerationWorker, atLeastOnce()).generateManuscriptAsync(eq(PRODUCT_ID), eq(USER_ID), any(), any());

		product.setBuildStep(4);
		product.setStepStatus("gate");
		service.continueFastBuild(PRODUCT_ID);
		assertEquals(4, product.getBuildStep());
		assertEquals("gate", product.getStepStatus());

		product.setStepStatus("review");
		service.continueFastBuild(PRODUCT_ID);
		assertEquals(4, product.getBuildStep());
		assertEquals("review", product.getStepStatus());
	}

	@Test
	void auditUserContextPreviousValueIsRestored() {
		SecurityContextHolder.clearContext();
		AuditUserContext.setCurrentUserId(99L);
		RelayProduct product = fastProduct(4, "review");
		stubLocked(product);
		service.continueFastBuild(PRODUCT_ID);
		assertEquals(Optional.of(99L), AuditUserContext.getCurrentUserId());
	}

	@Test
	void auditUserContextClearedWhenPreviouslyUnset() {
		SecurityContextHolder.clearContext();
		RelayProduct product = fastProduct(4, "review");
		stubLocked(product);
		service.continueFastBuild(PRODUCT_ID);
		assertEquals(Optional.empty(), AuditUserContext.getCurrentUserId());
	}

	@Test
	void automaticChoicesWriteNoYouMessage() {
		SecurityContextHolder.clearContext();
		RelayProduct product = fastProduct(1, "review");
		when(pocketRepository.findByProductIdOrderByIdAsc(PRODUCT_ID)).thenReturn(List.of(pocket(1L, "Dogs", true, 1, 1, 1, 1)));
		stubLocked(product);
		service.continueFastBuild(PRODUCT_ID);
		assertNoYouMessage();
		assertTrue(savedAudits.stream().anyMatch(event -> "PRODUCT_CHOOSE_POCKET".equals(event.getAction())));
	}

	@Test
	void manualApproveWritesYouMessage() {
		RelayProduct product = guidedProduct(1, "review");
		RelayPocket chosen = pocket(1L, "Dogs", true, 1, 1, 1, 1);
		product.setChosenPocket(chosen);
		stubOwned(product);
		service.approve(PRODUCT_ID);
		assertEquals(List.of("Picked: **Dogs**"), youMessages());
	}

	@Test
	void guidedManualApproveClearsStepNoteAtSteps1And2() {
		RelayProduct step1 = guidedProduct(1, "review");
		step1.setStepNote("old note");
		step1.setChosenPocket(pocket(1L, "Dogs", true, 1, 1, 1, 1));
		stubOwned(step1);
		ApiResponse<?> response1 = service.approve(PRODUCT_ID);
		assertEquals("Pocket confirmed", response1.getMessage());
		assertNull(step1.getStepNote());
		assertEquals(2, step1.getBuildStep());

		RelayProduct step2 = guidedProduct(2, "review");
		step2.setStepNote("old note");
		step2.setProductType(RelayProductType.EBOOK);
		when(productRepository.findByIdAndUserIdForUpdate(PRODUCT_ID, USER_ID)).thenReturn(Optional.of(step2));
		ApiResponse<?> response2 = service.approve(PRODUCT_ID);
		assertEquals("Product type confirmed", response2.getMessage());
		assertNull(step2.getStepNote());
		assertEquals(3, step2.getBuildStep());
	}

	@Test
	void guidedManualApproveClearsStepNoteAtStep3() {
		RelayProduct product = guidedProduct(3, "review");
		product.setStepNote("old note");
		when(sectionRepository.findByProductIdOrderBySortOrderAscIdAsc(PRODUCT_ID)).thenReturn(List.of(section(1L)));
		stubOwned(product);
		service.approve(PRODUCT_ID);
		assertNull(product.getStepNote());
		assertEquals(4, product.getBuildStep());
	}

	@Test
	void guidedStep0NoteUntouchedAndFastStep0NoteCleared() {
		RelayProduct guided = guidedProduct(0, "review");
		guided.setStepNote("keep me");
		when(profileRepository.findByProductId(PRODUCT_ID)).thenReturn(Optional.of(profile(true)));
		stubOwned(guided);
		service.approve(PRODUCT_ID);
		assertEquals("keep me", guided.getStepNote());
		assertEquals(1, guided.getBuildStep());

		RelayProduct fast = fastProduct(0, "review");
		fast.setStepNote("drop me");
		when(productRepository.findByIdAndUserIdForUpdate(PRODUCT_ID, USER_ID)).thenReturn(Optional.of(fast));
		service.approve(PRODUCT_ID);
		assertNull(fast.getStepNote());
		assertEquals(1, fast.getBuildStep());
	}

	@Test
	void guidedApproveWritesExactPressProceedThreadText() {
		RelayProduct product = guidedProduct(1, "review");
		product.setChosenPocket(pocket(1L, "Dogs", true, 1, 1, 1, 1));
		stubOwned(product);
		service.approve(PRODUCT_ID);
		assertRelayMessage("Next: **Product type**. Press Proceed to check live marketplace prices and pick the format that fits **Dogs** best.");
	}

	@Test
	void fastManualApproveOmitsPressProceed() {
		RelayProduct product = fastProduct(1, "review");
		product.setChosenPocket(pocket(1L, "Dogs", true, 1, 1, 1, 1));
		stubOwned(product);
		service.approve(PRODUCT_ID);
		assertTrue(relayMessages().stream().noneMatch(message -> message.contains("Press Proceed")),
				"FAST approve must not say Press Proceed: " + relayMessages());
	}

	@Test
	void missingKeyOnCreateWithLinkSourcesKeepsProductTodo() {
		RelayCreateProductRequest request = new RelayCreateProductRequest();
		request.setMode("fast");
		request.setInput("habit tracker");
		RelaySourceInputDto source = new RelaySourceInputDto();
		source.setKind("WEB");
		source.setUrl("https://example.com/article");
		request.setSources(List.of(source));
		when(sourceRepository.findByProductIdOrderByCreatedAtAsc(any())).thenReturn(List.of(new RelaySource()));
		when(credentialService.requireGeminiEmbeddingKey(anyLong())).thenThrow(new BusinessRuleException("Connect your Google Gemini API key"));
		ApiResponse<?> response = service.createProduct(request);
		assertEquals(201, response.getCode());
		assertEquals("Product created", response.getMessage());
		verify(productRepository, atLeastOnce()).save(any());
		assertTrue(relayMessages().stream().anyMatch(message -> message.contains("Google Gemini API key")),
				"expected missing-key message in " + relayMessages());
	}

	@Test
	void missingKeyOnCreateTopicOnlyKeepsProductTodo() {
		RelayCreateProductRequest request = new RelayCreateProductRequest();
		request.setMode("fast");
		request.setInput("habit tracker");
		when(credentialService.requireChatModelKey(USER_ID)).thenThrow(new BusinessRuleException("Connect your Google Gemini API key"));
		ApiResponse<?> response = service.createProduct(request);
		assertEquals(201, response.getCode());
		assertTrue(relayMessages().stream().anyMatch(message -> message.contains("Google Gemini API key")),
				"expected missing-key message in " + relayMessages());
	}

	@Test
	void missingKeyOnCreateEmptyKeepsProductTodo() {
		RelayCreateProductRequest request = new RelayCreateProductRequest();
		request.setMode("fast");
		when(credentialService.requireChatModelKey(USER_ID)).thenThrow(new BusinessRuleException("Connect your Google Gemini API key"));
		ApiResponse<?> response = service.createProduct(request);
		assertEquals(201, response.getCode());
		assertTrue(relayMessages().stream().anyMatch(message -> message.contains("Google Gemini API key")),
				"expected missing-key message in " + relayMessages());
	}

	@Test
	void createInsideTransactionTemplateCommitsOnMissingKey() {
		RelayCreateProductRequest request = new RelayCreateProductRequest();
		request.setMode("fast");
		request.setInput("habit tracker");
		when(credentialService.requireChatModelKey(USER_ID)).thenThrow(new BusinessRuleException("Connect your Google Gemini API key"));
		boolean[] committed = { false };
		boolean[] rolledBack = { false };
		PlatformTransactionManager manager = new PlatformTransactionManager() {
			@Override
			public TransactionStatus getTransaction(TransactionDefinition definition) {
				return new SimpleTransactionStatus();
			}
			@Override
			public void commit(TransactionStatus status) {
				committed[0] = true;
			}
			@Override
			public void rollback(TransactionStatus status) {
				rolledBack[0] = true;
			}
		};
		new TransactionTemplate(manager).executeWithoutResult(status -> service.createProduct(request));
		assertTrue(committed[0], "expected commit on missing key");
		assertFalse(rolledBack[0], "expected no rollback on missing key");
	}

	@Test
	void missingKeyAtGateThrowsInBothModesAndVoiceStaysUnapproved() {
		for (RelayBuildMode mode : List.of(RelayBuildMode.FAST, RelayBuildMode.GUIDED)) {
			RelayProduct product = fastProduct(4, "gate");
			product.setMode(mode);
			org.mockito.Mockito.doThrow(new BusinessRuleException("Connect your Google Gemini API key"))
					.when(credentialService).requireChatModelKey(USER_ID);
			stubOwned(product);
			assertThrows(BusinessRuleException.class, () -> service.approve(PRODUCT_ID));
			assertFalse(product.isVoiceApproved());
		}
	}

	@Test
	void fastApproveAtGateStartsManuscriptWorker() {
		RelayProduct product = fastProduct(4, "gate");
		when(credentialService.requireChatModelKey(USER_ID)).thenReturn("chat-key");
		when(passageRepository.countByProductId(PRODUCT_ID)).thenReturn(0L);
		stubOwned(product);
		service.approve(PRODUCT_ID);
		assertTrue(product.isVoiceApproved());
		verify(manuscriptGenerationWorker, atLeastOnce()).generateManuscriptAsync(eq(PRODUCT_ID), eq(USER_ID), any(), eq("chat-key"));
	}

	@Test
	void guidedApproveAtGateDoesNotAutoStartNextStep() {
		RelayProduct product = guidedProduct(4, "gate");
		when(credentialService.requireChatModelKey(USER_ID)).thenReturn("chat-key");
		when(passageRepository.countByProductId(PRODUCT_ID)).thenReturn(0L);
		stubOwned(product);
		service.approve(PRODUCT_ID);
		assertTrue(product.isVoiceApproved());
		assertEquals("running", product.getStepStatus());
		verify(manuscriptGenerationWorker, atLeastOnce()).generateManuscriptAsync(eq(PRODUCT_ID), eq(USER_ID), any(), eq("chat-key"));
	}

	@Test
	void fastApproveAtStep4ReviewStartsBranding() {
		RelayProduct product = fastProduct(4, "review");
		when(sectionRepository.findByProductIdOrderBySortOrderAscIdAsc(PRODUCT_ID)).thenReturn(List.of(doneSection(1L)));
		when(credentialService.requireImageModelKey(USER_ID)).thenReturn("image-key");
		stubOwned(product);
		service.approve(PRODUCT_ID);
		assertEquals(5, product.getBuildStep());
		assertEquals("running", product.getStepStatus());
		verify(brandingGenerationWorker, atLeastOnce()).generateBrandingAsync(eq(PRODUCT_ID), eq(USER_ID), any(), eq("image-key"));
	}

	@Test
	void guidedApproveAtStep4ReviewDoesNotAutoStartBranding() {
		RelayProduct product = guidedProduct(4, "review");
		when(sectionRepository.findByProductIdOrderBySortOrderAscIdAsc(PRODUCT_ID)).thenReturn(List.of(doneSection(1L)));
		stubOwned(product);
		service.approve(PRODUCT_ID);
		assertEquals(5, product.getBuildStep());
		assertEquals("todo", product.getStepStatus());
		verify(brandingGenerationWorker, never()).generateBrandingAsync(anyLong(), anyLong(), any(), any());
	}

	@Test
	void fastApproveAtStep5ReviewStartsExport() {
		RelayProduct product = fastProduct(5, "review");
		RelayBrand brand = new RelayBrand();
		brand.setId(1L);
		when(brandRepository.findByProductId(PRODUCT_ID)).thenReturn(Optional.of(brand));
		when(credentialService.requireImageModelKey(USER_ID)).thenReturn("image-key");
		when(sectionRepository.findByProductIdOrderBySortOrderAscIdAsc(PRODUCT_ID)).thenReturn(List.of(doneSection(1L)));
		stubOwned(product);
		service.approve(PRODUCT_ID);
		assertEquals(6, product.getBuildStep());
		assertEquals("running", product.getStepStatus());
		verify(readyExportWorker, atLeastOnce()).exportAsync(eq(PRODUCT_ID), eq(USER_ID), eq("image-key"));
	}

	@Test
	void guidedApproveAtStep5ReviewDoesNotAutoStartExport() {
		RelayProduct product = guidedProduct(5, "review");
		RelayBrand brand = new RelayBrand();
		brand.setId(1L);
		when(brandRepository.findByProductId(PRODUCT_ID)).thenReturn(Optional.of(brand));
		stubOwned(product);
		service.approve(PRODUCT_ID);
		assertEquals(6, product.getBuildStep());
		assertEquals("todo", product.getStepStatus());
		verify(readyExportWorker, never()).exportAsync(anyLong(), anyLong(), any());
	}

	@Test
	void uploadStartsStep0Once() {
		RelayProduct product = fastProduct(0, "todo");
		stubOwnedRead(product);
		when(credentialService.requireGeminiEmbeddingKey(USER_ID)).thenReturn("embed-key");
		when(credentialService.requireChatModelKey(USER_ID)).thenReturn("chat-key");
		when(sourceRepository.findByProductIdOrderByCreatedAtAsc(PRODUCT_ID)).thenReturn(List.of(new RelaySource()));
		when(profileRepository.findByProductId(PRODUCT_ID)).thenReturn(Optional.empty());
		when(fileStorageService.storeMultipartFile(eq(PRODUCT_ID), any())).thenReturn("products/10/file.txt");
		org.springframework.web.multipart.MultipartFile file = mock(org.springframework.web.multipart.MultipartFile.class);
		when(file.isEmpty()).thenReturn(false);
		when(file.getOriginalFilename()).thenReturn("notes.txt");
		when(file.getSize()).thenReturn(12L);
		service.uploadSources(PRODUCT_ID, List.of(file));
		verify(sourceIngestionWorker, atLeastOnce()).ingestAndSummarizeAsync(eq(PRODUCT_ID), eq(USER_ID), eq("embed-key"), eq("chat-key"));
	}

	@Test
	void secondUploadWhileRunningDoesNotRestart() {
		RelayProduct product = fastProduct(0, "running");
		stubOwnedRead(product);
		when(fileStorageService.storeMultipartFile(eq(PRODUCT_ID), any())).thenReturn("products/10/file.txt");
		org.springframework.web.multipart.MultipartFile file = mock(org.springframework.web.multipart.MultipartFile.class);
		when(file.isEmpty()).thenReturn(false);
		when(file.getOriginalFilename()).thenReturn("notes.txt");
		when(file.getSize()).thenReturn(12L);
		service.uploadSources(PRODUCT_ID, List.of(file));
		verify(sourceIngestionWorker, never()).ingestAndSummarizeAsync(anyLong(), anyLong(), any(), any());
	}

	@Test
	void secondUploadInReviewDoesNotRestart() {
		RelayProduct product = fastProduct(0, "review");
		stubOwnedRead(product);
		when(fileStorageService.storeMultipartFile(eq(PRODUCT_ID), any())).thenReturn("products/10/file.txt");
		org.springframework.web.multipart.MultipartFile file = mock(org.springframework.web.multipart.MultipartFile.class);
		when(file.isEmpty()).thenReturn(false);
		when(file.getOriginalFilename()).thenReturn("notes.txt");
		when(file.getSize()).thenReturn(12L);
		service.uploadSources(PRODUCT_ID, List.of(file));
		verify(sourceIngestionWorker, never()).ingestAndSummarizeAsync(anyLong(), anyLong(), any(), any());
	}

	@Test
	void oldTypeSuggestionJsonWithoutRecommendedLoads() throws Exception {
		RelayProduct product = fastProduct(2, "review");
		product.setTypePriceSuggestionsJson("{\"ebook\":{\"price\":\"$9\",\"median\":9.00,\"pages\":\"40\",\"rationale\":\"fits\",\"source\":\"catalog\"}}");
		stubLocked(product);
		service.continueFastBuild(PRODUCT_ID);
		assertEquals(RelayProductType.EBOOK, product.getProductType());
	}

	@Test
	void missingKeyAfterApproveKeepsTodoAndMessage() {
		RelayProduct product = fastProduct(2, "review");
		product.setProductType(RelayProductType.EBOOK);
		when(credentialService.requireChatModelKey(USER_ID)).thenThrow(new BusinessRuleException("Connect your Google Gemini API key"));
		stubOwned(product);
		ApiResponse<?> response = service.approve(PRODUCT_ID);
		assertEquals("Product type confirmed", response.getMessage());
		assertEquals(3, product.getBuildStep());
		assertEquals("todo", product.getStepStatus());
		assertTrue(relayMessages().stream().anyMatch(message -> message.contains("Google Gemini API key")),
				"expected missing-key message in " + relayMessages());
	}
}
