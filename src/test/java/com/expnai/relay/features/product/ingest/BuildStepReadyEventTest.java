package com.expnai.relay.features.product.ingest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

import com.expnai.relay.common.persistence.AuditUserContext;
import com.expnai.relay.domain.entity.RelayBrand;
import com.expnai.relay.domain.entity.RelayPassage;
import com.expnai.relay.domain.entity.RelayPocket;
import com.expnai.relay.domain.entity.RelayProduct;
import com.expnai.relay.domain.entity.RelayProductFile;
import com.expnai.relay.domain.entity.RelaySection;
import com.expnai.relay.domain.entity.RelaySource;
import com.expnai.relay.domain.entity.RelaySourceProfile;
import com.expnai.relay.domain.entity.RelayThreadMessage;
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
import com.expnai.relay.features.ai.PocketLlmService;
import com.expnai.relay.features.ai.ProductTypePriceSuggestionService;
import com.expnai.relay.features.ai.ProductTypePriceSuggestionService.TypePriceSuggestion;
import com.expnai.relay.features.ai.StructureLlmService;
import com.expnai.relay.features.ai.StructureLlmService.GeneratedSection;
import com.expnai.relay.features.market.MarketResearchPack;
import com.expnai.relay.features.market.MarketResearchService;
import com.expnai.relay.features.market.PocketEvidenceAssembler;
import com.expnai.relay.features.market.PocketScoreCalculator;
import com.expnai.relay.features.product.dto.response.RelayProductResponse;
import com.expnai.relay.features.product.dto.response.RelayProductResponse.PocketScoresDto;
import com.expnai.relay.features.product.event.BuildStepReadyEvent;
import com.expnai.relay.features.product.mapper.RelayProductMapper;
import com.expnai.relay.features.product.sse.ProductSseHub;
import com.expnai.relay.features.retrieval.PassageRetrievalService;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Event-order tests for the three workers that publish {@link BuildStepReadyEvent}.
 *
 * <p>Not covered here: {@code SourceIngestionWorker} (its pipeline parses, embeds and
 * summarises sources through many collaborators, so a full-pipeline run needs far more
 * stubbing than the other three workers) and {@code ManuscriptGenerationWorker} (it
 * never publishes the event; it stops at the voice gate instead). The event is published
 * by the same {@code publishTerminalProduct} + {@code publishEvent} tail in all three
 * workers under test, so the ordering asserted here applies to the shared pattern.</p>
 */
class BuildStepReadyEventTest {

	private static final Long PRODUCT_ID = 10L;
	private static final Long USER_ID = 1L;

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
	private RelayProductMapper productMapper;
	private ProductSseHub productSseHub;
	private ApplicationEventPublisher eventPublisher;
	private ObjectMapper objectMapper;
	private TransactionTemplate transactionTemplate;
	private RelayProduct product;
	private final AtomicBoolean terminalPublished = new AtomicBoolean(false);

	@BeforeEach
	void setUp() {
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
		productMapper = mock(RelayProductMapper.class);
		productSseHub = mock(ProductSseHub.class);
		eventPublisher = mock(ApplicationEventPublisher.class);
		objectMapper = new ObjectMapper();
		transactionTemplate = new TransactionTemplate(new RecordingTransactionManager());

		product = new RelayProduct();
		product.setId(PRODUCT_ID);
		product.setStepStatus("running");
		when(productRepository.findById(PRODUCT_ID)).thenReturn(Optional.of(product));
		when(productRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
		when(productRepository.saveAndFlush(any())).thenAnswer(inv -> inv.getArgument(0));
		when(sourceRepository.findByProductIdOrderByCreatedAtAsc(PRODUCT_ID)).thenReturn(List.of());
		when(profileRepository.findByProductId(PRODUCT_ID)).thenReturn(Optional.empty());
		when(pocketRepository.findByProductIdOrderByIdAsc(PRODUCT_ID)).thenReturn(List.of());
		when(sectionRepository.findByProductIdOrderBySortOrderAscIdAsc(PRODUCT_ID)).thenReturn(List.of());
		when(productFileRepository.findByProductIdOrderByIdAsc(PRODUCT_ID)).thenReturn(List.of());
		when(threadRepository.findByProductIdOrderByCreatedAtAscIdAsc(PRODUCT_ID)).thenReturn(List.of());
		when(productMapper.toDto(any(), any(), any(), any(), any(), any(), any(), any(), any()))
				.thenReturn(new RelayProductResponse("10", "Test", "", "fast", false, null, null, null,
						List.of(), null, null, List.of(), List.of(), null, null, null, null, List.of(),
						0, null, null, null, List.of(), "BUILD", 0, List.of(), List.of(), null, null, null, null,
						BigDecimal.ZERO, null, false, null, null, null, false, null, null));
		when(productMapper.toDto(any(), any(), any(), any(), any(), any()))
				.thenReturn(new RelayProductResponse("10", "Test", "", "fast", false, null, null, null,
						List.of(), null, null, List.of(), List.of(), null, null, null, null, List.of(),
						0, null, null, null, List.of(), "BUILD", 0, List.of(), List.of(), null, null, null, null,
						BigDecimal.ZERO, null, false, null, null, null, false, null, null));
		doAnswer(inv -> {
			terminalPublished.set(true);
			return null;
		}).when(productSseHub).publish(eq(PRODUCT_ID), eq("product"), any(), eq(true));
	}

	@AfterEach
	void tearDown() {
		AuditUserContext.clear();
	}

	private static final class RecordingTransactionManager implements org.springframework.transaction.PlatformTransactionManager {
		@Override
		public TransactionStatus getTransaction(TransactionDefinition definition) {
			return new SimpleTransactionStatus();
		}
		@Override
		public void commit(TransactionStatus status) {
		}
		@Override
		public void rollback(TransactionStatus status) {
		}
	}

	private void assertEventAfterTerminalPublish(int step) {
		verify(eventPublisher, atLeastOnce()).publishEvent(new BuildStepReadyEvent(PRODUCT_ID, step));
		var order = inOrder(productSseHub, eventPublisher);
		order.verify(productSseHub, atLeastOnce()).publish(eq(PRODUCT_ID), eq("product"), any(), eq(true));
		order.verify(eventPublisher).publishEvent(new BuildStepReadyEvent(PRODUCT_ID, step));
		assertTrue(terminalPublished.get(), "terminal SSE publish must happen before the event");
	}

	@Test
	void productTypePriceWorkerPublishesEventAfterTerminalPublish() {
		ProductTypePriceSuggestionService priceService = mock(ProductTypePriceSuggestionService.class);
		when(priceService.suggestPrices(any(), any(), any())).thenReturn(Map.of(
				"ebook", new TypePriceSuggestion("$9", null, "40", "fits", "catalog")));
		ProductTypePriceWorker worker = new ProductTypePriceWorker(
				productRepository, sourceRepository, profileRepository, pocketRepository,
				sectionRepository, citationRepository, brandRepository, productFileRepository,
				threadRepository, priceService, productMapper, productSseHub,
				transactionTemplate, objectMapper, eventPublisher);
		worker.suggestPricesAsync(PRODUCT_ID, USER_ID, "chat-key");
		assertEquals("review", product.getStepStatus());
		assertEventAfterTerminalPublish(2);
	}

	@Test
	void productTypePriceWorkerPublishesNoEventWhenCancelled() {
		product.setCancelled(true);
		ProductTypePriceSuggestionService priceService = mock(ProductTypePriceSuggestionService.class);
		ProductTypePriceWorker worker = new ProductTypePriceWorker(
				productRepository, sourceRepository, profileRepository, pocketRepository,
				sectionRepository, citationRepository, brandRepository, productFileRepository,
				threadRepository, priceService, productMapper, productSseHub,
				transactionTemplate, objectMapper, eventPublisher);
		worker.suggestPricesAsync(PRODUCT_ID, USER_ID, "chat-key");
		verify(eventPublisher, never()).publishEvent((Object) any());
	}

	@Test
	void productTypePriceWorkerFallsBackToCatalogAndPublishesOnFailure() {
		ProductTypePriceSuggestionService priceService = mock(ProductTypePriceSuggestionService.class);
		when(priceService.suggestPrices(any(), any(), any())).thenThrow(new RuntimeException("boom"));
		ProductTypePriceWorker worker = new ProductTypePriceWorker(
				productRepository, sourceRepository, profileRepository, pocketRepository,
				sectionRepository, citationRepository, brandRepository, productFileRepository,
				threadRepository, priceService, productMapper, productSseHub,
				transactionTemplate, objectMapper, eventPublisher);
		worker.suggestPricesAsync(PRODUCT_ID, USER_ID, "chat-key");
		// Pricing failure falls back to catalog prices via finishReview(productId, Map.of()):
		// step status becomes "review" and step 2 is published after the terminal SSE publish.
		assertEquals("review", product.getStepStatus());
		assertEventAfterTerminalPublish(2);
	}

	@Test
	void pocketWorkerPublishesEventAfterTerminalPublish() {
		PocketLlmService pocketLlmService = mock(PocketLlmService.class);
		when(pocketLlmService.deriveKeywords(any(), any(), any())).thenReturn(List.of("habit", "tracker"));
		MarketResearchService marketResearchService = mock(MarketResearchService.class);
		MarketResearchPack pack = new MarketResearchPack("2026-01-01", List.of("habit"), List.of(), List.of(), List.of(), List.of());
		when(marketResearchService.research(any(), any())).thenReturn(pack);
		PocketLlmService.GeneratedPocket generated = new PocketLlmService.GeneratedPocket(
				"Headline", "Industry", "Dogs", "Know", "Problem",
				new PocketLlmService.GeneratedPocketScores(10, 10, 10, 10), List.of(), true, true);
		when(pocketLlmService.generatePockets(any(), any(), any(), any())).thenReturn(List.of(generated));
		PocketScoreCalculator scoreCalculator = mock(PocketScoreCalculator.class);
		when(scoreCalculator.calculateAll(any(), any(), any()))
				.thenReturn(List.of(new PocketScoresDto(10, 10, 10, 10)));
		PocketEvidenceAssembler evidenceAssembler = mock(PocketEvidenceAssembler.class);
		when(evidenceAssembler.assemble(any(), any(), any())).thenReturn(List.of("evidence"));
		PocketGenerationWorker worker = new PocketGenerationWorker(
				productRepository, sourceRepository, profileRepository, pocketRepository,
				sectionRepository, threadRepository, marketResearchService, pocketLlmService,
				evidenceAssembler, scoreCalculator, productMapper, productSseHub,
				transactionTemplate, objectMapper, eventPublisher);
		worker.generatePocketsAsync(PRODUCT_ID, USER_ID, "chat-key");
		assertEquals("review", product.getStepStatus());
		assertEventAfterTerminalPublish(1);
	}

	@Test
	void pocketWorkerPublishesNoEventWhenCancelled() {
		product.setCancelled(true);
		PocketLlmService pocketLlmService = mock(PocketLlmService.class);
		MarketResearchService marketResearchService = mock(MarketResearchService.class);
		PocketScoreCalculator scoreCalculator = mock(PocketScoreCalculator.class);
		PocketEvidenceAssembler evidenceAssembler = mock(PocketEvidenceAssembler.class);
		PocketGenerationWorker worker = new PocketGenerationWorker(
				productRepository, sourceRepository, profileRepository, pocketRepository,
				sectionRepository, threadRepository, marketResearchService, pocketLlmService,
				evidenceAssembler, scoreCalculator, productMapper, productSseHub,
				transactionTemplate, objectMapper, eventPublisher);
		worker.generatePocketsAsync(PRODUCT_ID, USER_ID, "chat-key");
		verify(eventPublisher, never()).publishEvent((Object) any());
	}

	@Test
	void pocketWorkerPublishesNoEventOnFailure() {
		PocketLlmService pocketLlmService = mock(PocketLlmService.class);
		when(pocketLlmService.deriveKeywords(any(), any(), any())).thenThrow(new RuntimeException("boom"));
		MarketResearchService marketResearchService = mock(MarketResearchService.class);
		PocketScoreCalculator scoreCalculator = mock(PocketScoreCalculator.class);
		PocketEvidenceAssembler evidenceAssembler = mock(PocketEvidenceAssembler.class);
		PocketGenerationWorker worker = new PocketGenerationWorker(
				productRepository, sourceRepository, profileRepository, pocketRepository,
				sectionRepository, threadRepository, marketResearchService, pocketLlmService,
				evidenceAssembler, scoreCalculator, productMapper, productSseHub,
				transactionTemplate, objectMapper, eventPublisher);
		worker.generatePocketsAsync(PRODUCT_ID, USER_ID, "chat-key");
		verify(eventPublisher, never()).publishEvent((Object) any());
	}

	@Test
	void structureWorkerPublishesEventAfterTerminalPublish() {
		PassageRetrievalService retrievalService = mock(PassageRetrievalService.class);
		StructureLlmService structureLlmService = mock(StructureLlmService.class);
		when(structureLlmService.generateStructure(any(), any(), any(), any(), any(), any()))
				.thenReturn(List.of(new GeneratedSection("Intro", "Opening moment")));
		ManuscriptBudgetService budgetService = mock(ManuscriptBudgetService.class);
		StructureGenerationWorker worker = new StructureGenerationWorker(
				productRepository, sourceRepository, passageRepository, profileRepository,
				pocketRepository, sectionRepository, threadRepository, retrievalService,
				structureLlmService, budgetService, productMapper, productSseHub,
				transactionTemplate, objectMapper, eventPublisher);
		worker.generateStructureAsync(PRODUCT_ID, USER_ID, "", "chat-key");
		assertEquals("review", product.getStepStatus());
		assertEventAfterTerminalPublish(3);
	}

	@Test
	void structureWorkerPublishesNoEventWhenCancelled() {
		product.setCancelled(true);
		PassageRetrievalService retrievalService = mock(PassageRetrievalService.class);
		StructureLlmService structureLlmService = mock(StructureLlmService.class);
		ManuscriptBudgetService budgetService = mock(ManuscriptBudgetService.class);
		StructureGenerationWorker worker = new StructureGenerationWorker(
				productRepository, sourceRepository, passageRepository, profileRepository,
				pocketRepository, sectionRepository, threadRepository, retrievalService,
				structureLlmService, budgetService, productMapper, productSseHub,
				transactionTemplate, objectMapper, eventPublisher);
		worker.generateStructureAsync(PRODUCT_ID, USER_ID, "", "chat-key");
		verify(eventPublisher, never()).publishEvent((Object) any());
	}

	@Test
	void structureWorkerPublishesNoEventOnFailure() {
		PassageRetrievalService retrievalService = mock(PassageRetrievalService.class);
		StructureLlmService structureLlmService = mock(StructureLlmService.class);
		when(structureLlmService.generateStructure(any(), any(), any(), any(), any(), any()))
				.thenThrow(new RuntimeException("boom"));
		ManuscriptBudgetService budgetService = mock(ManuscriptBudgetService.class);
		StructureGenerationWorker worker = new StructureGenerationWorker(
				productRepository, sourceRepository, passageRepository, profileRepository,
				pocketRepository, sectionRepository, threadRepository, retrievalService,
				structureLlmService, budgetService, productMapper, productSseHub,
				transactionTemplate, objectMapper, eventPublisher);
		worker.generateStructureAsync(PRODUCT_ID, USER_ID, "", "chat-key");
		verify(eventPublisher, never()).publishEvent((Object) any());
	}

	@Test
	void fastBuildListenerSwallowsAndLogsExceptions() {
		com.expnai.relay.features.product.service.RelayProductService productService =
				mock(com.expnai.relay.features.product.service.RelayProductService.class);
		org.mockito.Mockito.doThrow(new RuntimeException("boom"))
				.when(productService).continueFastBuild(PRODUCT_ID);
		com.expnai.relay.features.product.event.FastBuildListener listener =
				new com.expnai.relay.features.product.event.FastBuildListener(productService);
		listener.onBuildStepReady(new BuildStepReadyEvent(PRODUCT_ID, 1));
		verify(productService).continueFastBuild(PRODUCT_ID);
	}

	@Test
	void fastBuildListenerIgnoresNullAndNullIdEvents() {
		com.expnai.relay.features.product.service.RelayProductService productService =
				mock(com.expnai.relay.features.product.service.RelayProductService.class);
		com.expnai.relay.features.product.event.FastBuildListener listener =
				new com.expnai.relay.features.product.event.FastBuildListener(productService);
		listener.onBuildStepReady(null);
		listener.onBuildStepReady(new BuildStepReadyEvent(null, 1));
		verify(productService, never()).continueFastBuild(anyLong());
	}
}
