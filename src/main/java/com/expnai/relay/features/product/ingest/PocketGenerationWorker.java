package com.expnai.relay.features.product.ingest;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Async;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import com.expnai.relay.common.logging.RelayTrace;
import com.expnai.relay.common.persistence.AuditUserContext;
import com.expnai.relay.domain.entity.RelayPocket;
import com.expnai.relay.domain.entity.RelayProduct;
import com.expnai.relay.domain.entity.RelaySection;
import com.expnai.relay.domain.entity.RelaySource;
import com.expnai.relay.domain.entity.RelaySourceProfile;
import com.expnai.relay.domain.entity.RelayThreadMessage;
import com.expnai.relay.domain.enums.RelayThreadWho;
import com.expnai.relay.domain.repository.RelayPocketRepository;
import com.expnai.relay.domain.repository.RelayProductRepository;
import com.expnai.relay.domain.repository.RelaySectionRepository;
import com.expnai.relay.domain.repository.RelaySourceProfileRepository;
import com.expnai.relay.domain.repository.RelaySourceRepository;
import com.expnai.relay.domain.repository.RelayThreadMessageRepository;
import com.expnai.relay.features.ai.AiProviderException;
import com.expnai.relay.features.ai.PocketLlmService;
import com.expnai.relay.features.ai.PocketLlmService.GeneratedPocket;
import com.expnai.relay.features.market.MarketResearchPack;
import com.expnai.relay.features.market.MarketResearchService;
import com.expnai.relay.features.market.PocketEvidenceAssembler;
import com.expnai.relay.features.market.PocketScoreCalculator;
import com.expnai.relay.features.product.dto.response.RelayProductResponse;
import com.expnai.relay.features.product.event.BuildStepReadyEvent;
import com.expnai.relay.features.product.dto.response.RelayProductResponse.PocketScoresDto;
import com.expnai.relay.features.product.mapper.RelayProductMapper;
import com.expnai.relay.features.product.sse.ProductSseHub;
import com.fasterxml.jackson.databind.ObjectMapper;

import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
public class PocketGenerationWorker {

	private static final Logger log = LoggerFactory.getLogger(PocketGenerationWorker.class);

	private final RelayProductRepository productRepository;
	private final RelaySourceRepository sourceRepository;
	private final RelaySourceProfileRepository sourceProfileRepository;
	private final RelayPocketRepository pocketRepository;
	private final RelaySectionRepository sectionRepository;
	private final RelayThreadMessageRepository threadMessageRepository;
	private final MarketResearchService marketResearchService;
	private final PocketLlmService pocketLlmService;
	private final PocketEvidenceAssembler pocketEvidenceAssembler;
	private final PocketScoreCalculator pocketScoreCalculator;
	private final RelayProductMapper productMapper;
	private final ProductSseHub productSseHub;
	private final TransactionTemplate transactionTemplate;
	private final ObjectMapper objectMapper;
	private final ApplicationEventPublisher eventPublisher;

	private volatile boolean shuttingDown;

	@EventListener(ContextClosedEvent.class)
	public void onContextClosed(ContextClosedEvent event) {
		shuttingDown = true;
	}

	@Async("relayIngestionTaskExecutor")
	public void generatePocketsAsync(Long productId, Long userId, String chatApiKey) {
		AuditUserContext.setCurrentUserId(userId);
		RelayTrace.step("start product={} step=1(Pockets)", productId);
		try {
			runPipeline(productId, chatApiKey);
			RelayTrace.step("done product={} step=1(Pockets)", productId);
		}
		catch (Exception ex) {
			log.error("Pocket generation failed for product {}: {}", productId, ex.getMessage(), ex);
			String code = ex instanceof AiProviderException aiEx ? aiEx.getErrorCode() : "STEP_ERROR";
			failStepGracefully(productId, code, ex.getMessage() != null
					? ex.getMessage()
					: "Could not generate profitable pockets. Please try again.");
		}
		finally {
			AuditUserContext.clear();
		}
	}

	private void runPipeline(Long productId, String chatApiKey) {
		RelayProduct snapshot = productRepository.findById(productId).orElse(null);
		if (snapshot == null || snapshot.isCancelled()) {
			return;
		}
		RelaySourceProfile profile = sourceProfileRepository.findByProductId(productId).orElse(null);
		List<String> progressLines = new ArrayList<>();

		addProgress(productId, progressLines, "Deriving buyer search keywords");
		List<String> keywords = pocketLlmService.deriveKeywords(chatApiKey, snapshot, profile);

		if (isProductCancelled(productId)) {
			return;
		}

		MarketResearchPack pack = marketResearchService.research(
				keywords,
				line -> addProgress(productId, progressLines, line));

		if (isProductCancelled(productId)) {
			return;
		}

		addProgress(productId, progressLines, "Scoring pockets");
		List<GeneratedPocket> generatedPockets = pocketLlmService.generatePockets(
				chatApiKey,
				snapshot,
				profile,
				pack);

		if (isProductCancelled(productId)) {
			return;
		}

		List<PocketScoresDto> computedScores = pocketScoreCalculator.calculateAll(generatedPockets, pack, profile);
		List<List<String>> assembledEvidence = new ArrayList<>(generatedPockets.size());
		for (GeneratedPocket gp : generatedPockets) {
			assembledEvidence.add(pocketEvidenceAssembler.assemble(gp, pack, profile));
		}

		transactionTemplate.executeWithoutResult(status -> {
			RelayProduct product = productRepository.findById(productId).orElse(null);
			if (product == null) {
				return;
			}
			product.setChosenPocket(null);
			productRepository.saveAndFlush(product);
			pocketRepository.deleteHardByProductId(productId);

			for (int i = 0; i < generatedPockets.size(); i++) {
				GeneratedPocket gp = generatedPockets.get(i);
				PocketScoresDto scores = i < computedScores.size()
						? computedScores.get(i)
						: new PocketScoresDto(65, 58, 62, 60);
				List<String> evidence = i < assembledEvidence.size() ? assembledEvidence.get(i) : List.of();

				RelayPocket entity = new RelayPocket();
				entity.setProduct(product);
				entity.setHeadline(gp.h());
				entity.setIndustry(gp.ind());
				entity.setNiche(gp.niche());
				entity.setKnowledge(gp.know());
				entity.setProblem(gp.prob());
				try {
					entity.setScoresJson(objectMapper.writeValueAsString(scores));
				}
				catch (Exception ex) {
					entity.setScoresJson("{\"pain\":65,\"worse\":58,\"power\":62,\"speed\":60}");
				}
				try {
					entity.setEvidenceJson(objectMapper.writeValueAsString(evidence));
				}
				catch (Exception ex) {
					entity.setEvidenceJson("[]");
				}
				entity.setRecommended(gp.rec());
				entity.setGrounded(gp.grounded());
				pocketRepository.save(entity);
			}

			try {
				Map<String, Object> persistedPack = new LinkedHashMap<>();
				persistedPack.put("queriedAt", pack.queriedAt());
				persistedPack.put("keywords", pack.keywords());
				persistedPack.put("etsyResults", pack.etsyResults());
				persistedPack.put("googleResults", pack.googleResults());
				persistedPack.put("trendsResults", pack.trendsResults());
				persistedPack.put("missingProviders", pack.missingProviders());
				product.setMarketResearchJson(objectMapper.writeValueAsString(persistedPack));
			}
			catch (Exception ignored) {
			}
			product.setTypePriceSuggestionsJson(null);
			product.setStepProgress(null);
			product.setStepStatus("review");
			productRepository.save(product);

			String msg = buildCoverageThreadMessage(generatedPockets.size(), pack);
			saveThreadMessage(product, RelayThreadWho.RELAY, msg);
		});

		publishTerminalProduct(productId);
		eventPublisher.publishEvent(new BuildStepReadyEvent(productId, 1));
	}

	static String buildCoverageThreadMessage(int pocketCount, MarketResearchPack pack) {
		List<String> active = new ArrayList<>();
		List<String> missing = new ArrayList<>();
		if (pack != null && pack.hasEtsy()) {
			active.add("Etsy");
		}
		else {
			missing.add("Etsy");
		}
		if (pack != null && pack.hasGoogle()) {
			active.add("Google Search");
		}
		else {
			missing.add("Google Search");
		}
		if (pack != null && pack.hasTrends()) {
			active.add("Google Trends");
		}
		else {
			missing.add("Google Trends");
		}

		String backedBy = active.isEmpty()
				? "your sources"
				: String.join(", ", active) + " data and your sources";
		String missingNote = missing.isEmpty()
				? ""
				: " (" + String.join(" and ", missing) + " unavailable for this run)";
		return "Found " + pocketCount + " profitable pockets backed by " + backedBy + missingNote
				+ ". Pick the one you want to build, or suggest a change to regenerate.";
	}

	private boolean isProductCancelled(Long productId) {
		return productRepository.findById(productId)
				.map(RelayProduct::isCancelled)
				.orElse(true);
	}

	private void addProgress(Long productId, List<String> progressLines, String newLine) {
		progressLines.add(newLine);
		transactionTemplate.executeWithoutResult(status -> {
			productRepository.findById(productId).ifPresent(product -> {
				try {
					product.setStepProgress(objectMapper.writeValueAsString(progressLines));
					productRepository.save(product);
				}
				catch (Exception ignored) {
				}
			});
		});
		productSseHub.publish(
				productId,
				"progress",
				Map.of("progress", List.copyOf(progressLines), "stepStatus", "running"),
				false);
	}

	private void saveThreadMessage(RelayProduct product, RelayThreadWho who, String text) {
		RelayThreadMessage msg = new RelayThreadMessage();
		msg.setProduct(product);
		msg.setWho(who);
		msg.setText(text);
		threadMessageRepository.save(msg);
	}

	private void failStepGracefully(Long productId, String errorCode, String message) {
		if (shuttingDown) {
			return;
		}
		String code = (errorCode != null && !errorCode.isBlank()) ? errorCode : "STEP_ERROR";
		transactionTemplate.executeWithoutResult(status -> {
			productRepository.findById(productId).ifPresent(product -> {
				product.setStepProgress(null);
				product.setStepStatus("todo");
				product.setLastErrorCode(code);
				product.setLastErrorMessage(message);
				productRepository.save(product);
				saveThreadMessage(product, RelayThreadWho.RELAY, message);
			});
		});
		RelayProductResponse dto = buildProductResponse(productId);
		if (dto != null) {
			productSseHub.publish(productId, "product", dto, true);
		}
		else {
			productSseHub.publish(productId, "error", Map.of("message", message), true);
		}
	}

	private void publishTerminalProduct(Long productId) {
		RelayProductResponse dto = buildProductResponse(productId);
		if (dto != null) {
			productSseHub.publish(productId, "product", dto, true);
		}
	}

	private RelayProductResponse buildProductResponse(Long productId) {
		return transactionTemplate.execute(status -> {
			RelayProduct product = productRepository.findById(productId).orElse(null);
			if (product == null) {
				return null;
			}
			List<RelaySource> sources = sourceRepository.findByProductIdOrderByCreatedAtAsc(productId);
			RelaySourceProfile profile = sourceProfileRepository.findByProductId(productId).orElse(null);
			List<RelayPocket> pockets = pocketRepository.findByProductIdOrderByIdAsc(productId);
			List<RelaySection> sections = sectionRepository.findByProductIdOrderBySortOrderAscIdAsc(productId);
			List<RelayThreadMessage> messages = threadMessageRepository
					.findByProductIdOrderByCreatedAtAscIdAsc(productId);
			return productMapper.toDto(product, sources, profile, pockets, sections, messages);
		});
	}
}

