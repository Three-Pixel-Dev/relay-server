package com.expnai.relay.features.product.ingest;

import java.text.NumberFormat;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.support.TransactionTemplate;

import com.expnai.relay.common.logging.RelayTrace;
import com.expnai.relay.common.persistence.AuditUserContext;
import com.expnai.relay.domain.entity.RelayCitation;
import com.expnai.relay.domain.entity.RelayPassage;
import com.expnai.relay.domain.entity.RelayPocket;
import com.expnai.relay.domain.entity.RelayProduct;
import com.expnai.relay.domain.entity.RelaySection;
import com.expnai.relay.domain.entity.RelaySource;
import com.expnai.relay.domain.entity.RelaySourceProfile;
import com.expnai.relay.domain.entity.RelayThreadMessage;
import com.expnai.relay.domain.enums.RelaySectionStatus;
import com.expnai.relay.domain.enums.RelayThreadWho;
import com.expnai.relay.domain.repository.RelayCitationRepository;
import com.expnai.relay.domain.repository.RelayPassageRepository;
import com.expnai.relay.domain.repository.RelayPocketRepository;
import com.expnai.relay.domain.repository.RelayProductRepository;
import com.expnai.relay.domain.repository.RelaySectionRepository;
import com.expnai.relay.domain.repository.RelaySourceProfileRepository;
import com.expnai.relay.domain.repository.RelaySourceRepository;
import com.expnai.relay.domain.repository.RelayThreadMessageRepository;
import com.expnai.relay.features.ai.AiProviderException;
import com.expnai.relay.features.ai.ManuscriptLlmService;
import com.expnai.relay.features.product.dto.response.RelayProductResponse;
import com.expnai.relay.features.product.mapper.RelayProductMapper;
import com.expnai.relay.features.product.sse.ProductSseHub;
import com.expnai.relay.features.retrieval.PassageRetrievalService;
import com.expnai.relay.features.retrieval.RetrievedPassage;
import com.fasterxml.jackson.databind.ObjectMapper;

import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
public class ManuscriptGenerationWorker {

	private static final Logger log = LoggerFactory.getLogger(ManuscriptGenerationWorker.class);

	private final RelayProductRepository productRepository;
	private final RelaySourceRepository sourceRepository;
	private final RelayPassageRepository passageRepository;
	private final RelaySourceProfileRepository sourceProfileRepository;
	private final RelayPocketRepository pocketRepository;
	private final RelaySectionRepository sectionRepository;
	private final RelayCitationRepository citationRepository;
	private final RelayThreadMessageRepository threadMessageRepository;
	private final PassageRetrievalService passageRetrievalService;
	private final ManuscriptLlmService manuscriptLlmService;
	private final ManuscriptBudgetService manuscriptBudgetService;
	private final RelayProductMapper productMapper;
	private final ProductSseHub productSseHub;
	private final TransactionTemplate transactionTemplate;
	private final ObjectMapper objectMapper;

	private volatile boolean shuttingDown;

	@EventListener(ContextClosedEvent.class)
	public void onContextClosed(ContextClosedEvent event) {
		shuttingDown = true;
	}

	@Async("relayIngestionTaskExecutor")
	public void generateManuscriptAsync(Long productId, Long userId, String embedApiKey, String chatApiKey) {
		AuditUserContext.setCurrentUserId(userId);
		RelayTrace.step("start product={} step=4(Manuscript)", productId);
		try {
			runPipeline(productId, embedApiKey, chatApiKey);
			RelayTrace.step("done product={} step=4(Manuscript)", productId);
		}
		catch (Exception ex) {
			log.error("Manuscript generation failed for product {}: {}", productId, ex.getMessage(), ex);
			String code = ex instanceof AiProviderException aiEx ? aiEx.getErrorCode() : "STEP_ERROR";
			failStepGracefully(productId, "todo", code, ex.getMessage() != null
					? ex.getMessage()
					: "Could not write manuscript section. Please try again.");
		}
		finally {
			AuditUserContext.clear();
		}
	}

	@Async("relayIngestionTaskExecutor")
	public void regenerateSingleSectionAsync(
			Long productId,
			Long sectionId,
			String returnStatus,
			Long userId,
			String embedApiKey,
			String chatApiKey) {
		AuditUserContext.setCurrentUserId(userId);
		try {
			runSingleRegenerate(productId, sectionId, returnStatus, embedApiKey, chatApiKey);
		}
		catch (Exception ex) {
			log.error("Section {} regeneration failed for product {}: {}", sectionId, productId, ex.getMessage(), ex);
			String code = ex instanceof AiProviderException aiEx ? aiEx.getErrorCode() : "STEP_ERROR";
			restoreRegenerateState(productId, sectionId, returnStatus, code,
					ex.getMessage() != null ? ex.getMessage() : "Could not regenerate section. Please try again.");
		}
		finally {
			AuditUserContext.clear();
		}
	}

	/** Restores the previous status and the section's DONE state when it has text. */
	private void restoreRegenerateState(Long productId, Long sectionId, String returnStatus, String errorCode,
			String message) {
		if (shuttingDown) {
			return;
		}
		TransactionTemplate requiresNew = new TransactionTemplate(transactionTemplate.getTransactionManager());
		requiresNew.setPropagationBehavior(org.springframework.transaction.TransactionDefinition.PROPAGATION_REQUIRES_NEW);
		requiresNew.executeWithoutResult(status -> {
			productRepository.findById(productId).ifPresent(product -> {
				product.setStepProgress(null);
				product.setStepStatus(returnStatus != null && !returnStatus.isBlank() ? returnStatus : "todo");
				product.setLastErrorCode(errorCode != null && !errorCode.isBlank() ? errorCode : "STEP_ERROR");
				product.setLastErrorMessage(message);
				productRepository.save(product);
				saveThreadMessage(product, RelayThreadWho.RELAY, message);
			});
			sectionRepository.findById(sectionId).ifPresent(section -> {
				if (section.getText() != null && !section.getText().isBlank()
						&& section.getStatus() != RelaySectionStatus.DONE) {
					section.setStatus(RelaySectionStatus.DONE);
					sectionRepository.save(section);
				}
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

	private void runPipeline(Long productId, String embedApiKey, String chatApiKey) {
		ManuscriptContext ctx = loadContext(productId);
		if (ctx == null || ctx.sections().isEmpty()) {
			failStepGracefully(productId, "todo", "No sections found to write. Go back to Structure first.");
			return;
		}

		List<String> progressLines = new ArrayList<>();
		List<RelaySection> sections = ctx.sections();
		int total = sections.size();
		Set<Long> usedPassageIds = new LinkedHashSet<>(ctx.usedPassageIds());

		for (int i = 0; i < total; i++) {
			if (isProductCancelled(productId)) {
				return;
			}
			RelaySection sec = sections.get(i);
			if (sec.getStatus() == RelaySectionStatus.DONE && sec.getText() != null && !sec.getText().isBlank()) {
				continue;
			}

			addProgress(productId, progressLines,
					"Writing section " + (i + 1) + " of " + total + ": " + sec.getTitle());
			markSectionLive(sec.getId());
			publishLiveProduct(productId);

			PassageSelection selection = retrieveSectionPassagesWithStatus(
					productId, ctx, sec, embedApiKey, usedPassageIds);
			List<RetrievedPassage> passages = selection.passages();

			if (isProductCancelled(productId)) {
				return;
			}

			List<String> previousSummaries = new ArrayList<>(buildPreviousSectionSummaries(sections, sec.getId()));
			if (selection.allPassagesReused()) {
				previousSummaries.add(
						"IMPORTANT: All source passages have already been used in earlier sections. Go deeper on concepts, frameworks, and practical application rather than retelling earlier stories or examples.");
			}
			String body = manuscriptLlmService.writeSection(
					chatApiKey,
					ctx.product(),
					ctx.pocket(),
					ctx.profile(),
					sec,
					i,
					total,
					sections,
					passages,
					ctx.budget(),
					previousSummaries);

			if (isProductCancelled(productId)) {
				return;
			}

			saveCompletedSection(productId, sec.getId(), body, passages);
			sec.setText(body);
			sec.setStatus(RelaySectionStatus.DONE);
			for (RetrievedPassage p : passages) {
				if (p.passageId() != null) {
					usedPassageIds.add(p.passageId());
				}
			}

			// Voice gate after section 1 if voice is not yet approved
			boolean voiceApproved = Boolean.TRUE.equals(
					productRepository.findById(productId).map(RelayProduct::isVoiceApproved).orElse(false));
			if (i == 0 && !voiceApproved) {
				transactionTemplate.executeWithoutResult(status -> {
					productRepository.findById(productId).ifPresent(product -> {
						product.setStepProgress(null);
						product.setStepStatus("gate");
						productRepository.save(product);
						saveThreadMessage(product, RelayThreadWho.RELAY,
								"The first section is written. Read it. If the voice and depth are right, I'll write the rest the same way.");
					});
				});
				publishTerminalProduct(productId);
				return;
			}

			// Stream updated section to client while continuing remaining sections
			publishLiveProduct(productId);
		}

		// All sections DONE -> review
		transactionTemplate.executeWithoutResult(status -> {
			productRepository.findById(productId).ifPresent(product -> {
				int totalWords = product.getWordCount() != null ? product.getWordCount() : 0;
				product.setStepProgress(null);
				product.setStepStatus("review");
				productRepository.save(product);
				String formattedWords = NumberFormat.getIntegerInstance(Locale.US).format(totalWords);
				saveThreadMessage(product, RelayThreadWho.RELAY,
						"All " + total + " sections written, " + formattedWords
								+ " words. Regenerate any section, or click **Looks good, continue** to proceed to branding.");
			});
		});

		publishTerminalProduct(productId);
	}

	private void runSingleRegenerate(
			Long productId,
			Long sectionId,
			String returnStatus,
			String embedApiKey,
			String chatApiKey) {
		ManuscriptContext ctx = loadContext(productId);
		if (ctx == null) {
			return;
		}
		List<RelaySection> sections = ctx.sections();
		int idx = -1;
		for (int i = 0; i < sections.size(); i++) {
			if (sections.get(i).getId().equals(sectionId)) {
				idx = i;
				break;
			}
		}
		if (idx < 0) {
			failStepGracefully(productId, returnStatus, "Section not found for regeneration.");
			return;
		}

		RelaySection target = sections.get(idx);
		List<String> progressLines = new ArrayList<>();
		addProgress(productId, progressLines, "Regenerating section " + (idx + 1) + ": " + target.getTitle());
		markSectionLive(target.getId());
		publishLiveProduct(productId);

		Set<Long> otherUsedPassageIds = loadUsedPassageIdsExcluding(sections, target.getId());
		PassageSelection selection = retrieveSectionPassagesWithStatus(productId, ctx, target, embedApiKey, otherUsedPassageIds);
		List<RetrievedPassage> passages = selection.passages();
		if (isProductCancelled(productId)) {
			return;
		}

		List<String> previousSummaries = new ArrayList<>(buildPreviousSectionSummaries(sections, target.getId()));
		if (selection.allPassagesReused()) {
			previousSummaries.add(
					"IMPORTANT: All source passages have already been used in earlier sections. Go deeper on concepts, frameworks, and practical application rather than retelling earlier stories or examples.");
		}
		String body = manuscriptLlmService.writeSection(
				chatApiKey,
				ctx.product(),
				ctx.pocket(),
				ctx.profile(),
				target,
				idx,
				sections.size(),
				sections,
				passages,
				ctx.budget(),
				previousSummaries);

		if (isProductCancelled(productId)) {
			return;
		}

		saveCompletedSection(productId, target.getId(), body, passages);

		String finalStatus = ("gate".equals(returnStatus) || "review".equals(returnStatus))
				? returnStatus
				: "review";

		transactionTemplate.executeWithoutResult(status -> {
			productRepository.findById(productId).ifPresent(product -> {
				product.setStepProgress(null);
				product.setStepStatus(finalStatus);
				productRepository.save(product);
				saveThreadMessage(product, RelayThreadWho.RELAY,
						"Regenerated **" + target.getTitle() + "**.");
			});
		});

		publishTerminalProduct(productId);
	}

	private ManuscriptContext loadContext(Long productId) {
		return transactionTemplate.execute(status -> {
			RelayProduct product = productRepository.findById(productId).orElse(null);
			if (product == null || product.isCancelled()) {
				return null;
			}
			RelayPocket chosenPocket = product.getChosenPocket() != null
					? pocketRepository.findById(product.getChosenPocket().getId()).orElse(null)
					: null;
			RelaySourceProfile profile = sourceProfileRepository.findByProductId(productId).orElse(null);
			List<RelaySection> sections = sectionRepository.findByProductIdOrderBySortOrderAscIdAsc(productId);
			List<RelaySource> sources = sourceRepository.findByProductIdOrderByCreatedAtAsc(productId);
			List<RelayPassage> allPassages = passageRepository.findByProductIdOrderByIdAsc(productId);
			ManuscriptBudgetService.ManuscriptBudget budget = !allPassages.isEmpty()
					? manuscriptBudgetService.budgetFor(sources, allPassages, product.getProductType())
					: null;
			Set<Long> usedPassageIds = collectUsedPassageIds(sections, null);
			return new ManuscriptContext(product, chosenPocket, profile, sections, allPassages.size(), budget, usedPassageIds);
		});
	}

	private Set<Long> loadUsedPassageIdsExcluding(List<RelaySection> sections, Long excludeSectionId) {
		return transactionTemplate.execute(status -> collectUsedPassageIds(sections, excludeSectionId));
	}

	private Set<Long> collectUsedPassageIds(List<RelaySection> sections, Long excludeSectionId) {
		Set<Long> used = new LinkedHashSet<>();
		if (sections == null || sections.isEmpty()) {
			return used;
		}
		List<Long> doneIds = sections.stream()
				.filter(s -> s.getStatus() == RelaySectionStatus.DONE)
				.map(RelaySection::getId)
				.filter(id -> id != null && !id.equals(excludeSectionId))
				.toList();
		if (doneIds.isEmpty()) {
			return used;
		}
		for (RelayCitation c : citationRepository.findBySectionIdInOrderBySectionIdAscIdAsc(doneIds)) {
			if (c.getPassage() != null && c.getPassage().getId() != null) {
				used.add(c.getPassage().getId());
			}
		}
		return used;
	}

	private static List<String> buildPreviousSectionSummaries(List<RelaySection> sections, Long excludeSectionId) {
		if (sections == null || sections.isEmpty()) {
			return List.of();
		}
		List<String> summaries = new ArrayList<>();
		for (RelaySection s : sections) {
			if (s == null || (excludeSectionId != null && excludeSectionId.equals(s.getId()))) {
				continue;
			}
			if (s.getStatus() != RelaySectionStatus.DONE || s.getText() == null || s.getText().isBlank()) {
				continue;
			}
			String summary = summarizeSectionExamples(s.getText());
			summaries.add((s.getTitle() != null ? s.getTitle() : "Section") + ": " + summary);
		}
		return summaries;
	}

	static String summarizeSectionExamples(String text) {
		if (text == null || text.isBlank()) {
			return "";
		}
		String compact = text.replaceAll("(?m)^#{1,6}\\s+", "").replaceAll("\\s+", " ").trim();
		if (compact.length() <= 320) {
			return compact;
		}
		// Keep opening (~160 chars) plus any concrete story/example sentence so later sections do not repeat it.
		StringBuilder sb = new StringBuilder();
		sb.append(compact, 0, 160).append("…");
		String remainder = compact.substring(160);
		String[] sentences = remainder.split("(?<=[.!?])\\s+");
		for (String sentence : sentences) {
			String lower = sentence.toLowerCase(Locale.ROOT);
			if (lower.contains("example") || lower.contains("story") || lower.contains("client")
					|| lower.contains("for instance") || lower.contains("case ") || lower.contains("when i ")
					|| lower.contains("remember ") || sentence.matches(".*\\$\\d+.*")) {
				String trimmed = sentence.trim();
				if (sb.length() + trimmed.length() + 12 <= 340) {
					sb.append(" [Used: ").append(trimmed).append("]");
				}
				else if (sb.length() < 300) {
					int avail = 330 - sb.length();
					sb.append(" [Used: ").append(trimmed, 0, Math.min(trimmed.length(), avail)).append("…]");
					break;
				}
			}
		}
		return sb.toString();
	}

	private record ManuscriptContext(
			RelayProduct product,
			RelayPocket pocket,
			RelaySourceProfile profile,
			List<RelaySection> sections,
			long passageCount,
			ManuscriptBudgetService.ManuscriptBudget budget,
			Set<Long> usedPassageIds
	) {
	}

	private record PassageSelection(List<RetrievedPassage> passages, boolean allPassagesReused) {
	}

	private PassageSelection retrieveSectionPassagesWithStatus(
			Long productId,
			ManuscriptContext ctx,
			RelaySection section,
			String embedApiKey,
			Set<Long> usedPassageIds) {
		if (ctx.passageCount() <= 0 || embedApiKey == null || embedApiKey.isBlank()) {
			return new PassageSelection(List.of(), false);
		}
		try {
			StringBuilder q = new StringBuilder();
			if (section.getTitle() != null) {
				q.append(section.getTitle()).append(' ');
			}
			if (section.getMoment() != null) {
				q.append(section.getMoment()).append(' ');
			}
			if (ctx.pocket() != null && ctx.pocket().getNiche() != null) {
				q.append(ctx.pocket().getNiche());
			}
			List<RetrievedPassage> candidates = passageRetrievalService.retrieveWithApiKey(
					productId, q.toString().trim(), 16, embedApiKey, 4);
			boolean allReused = !candidates.isEmpty() && usedPassageIds != null && !usedPassageIds.isEmpty()
					&& candidates.stream().allMatch(p -> p != null && p.passageId() != null && usedPassageIds.contains(p.passageId()));
			return new PassageSelection(filterUnusedPassages(candidates, usedPassageIds, 8), allReused);
		}
		catch (Exception ex) {
			log.warn("RAG retrieval skipped for section {} on product {}: {}",
					section.getId(), productId, ex.getMessage());
			return new PassageSelection(List.of(), false);
		}
	}

	private List<RetrievedPassage> retrieveSectionPassages(
			Long productId,
			ManuscriptContext ctx,
			RelaySection section,
			String embedApiKey,
			Set<Long> usedPassageIds) {
		return retrieveSectionPassagesWithStatus(productId, ctx, section, embedApiKey, usedPassageIds).passages();
	}

	static List<RetrievedPassage> filterUnusedPassages(
			List<RetrievedPassage> candidates,
			Set<Long> usedPassageIds,
			int limit) {
		if (candidates == null || candidates.isEmpty()) {
			return List.of();
		}
		int max = Math.max(1, limit);
		if (usedPassageIds == null || usedPassageIds.isEmpty()) {
			return candidates.size() <= max ? candidates : candidates.subList(0, max);
		}
		List<RetrievedPassage> unused = new ArrayList<>();
		for (RetrievedPassage p : candidates) {
			if (p != null && (p.passageId() == null || !usedPassageIds.contains(p.passageId()))) {
				unused.add(p);
				if (unused.size() >= max) {
					break;
				}
			}
		}
		if (!unused.isEmpty()) {
			return unused;
		}
		return candidates.size() <= max ? candidates : candidates.subList(0, max);
	}

	private void markSectionLive(Long sectionId) {
		transactionTemplate.executeWithoutResult(status -> {
			sectionRepository.findById(sectionId).ifPresent(sec -> {
				sec.setStatus(RelaySectionStatus.LIVE);
				sectionRepository.save(sec);
			});
		});
	}

	private void saveCompletedSection(
			Long productId,
			Long sectionId,
			String body,
			List<RetrievedPassage> passages) {
		int wordCount = countWords(body);
		transactionTemplate.executeWithoutResult(status -> {
			RelaySection sec = sectionRepository.findById(sectionId).orElse(null);
			if (sec == null) {
				return;
			}
			sec.setText(body);
			sec.setWords(wordCount);
			sec.setStatus(RelaySectionStatus.DONE);
			sec.setVersion(sec.getVersion() + 1);
			sectionRepository.save(sec);

			citationRepository.deleteHardBySectionId(sectionId);
			if (passages != null && !passages.isEmpty()) {
				Set<String> seenLocators = new LinkedHashSet<>();
				for (RetrievedPassage p : passages) {
					String label = (p.locator() != null && !p.locator().isBlank())
							? p.locator().trim()
							: (p.sourceName() != null ? p.sourceName().trim() : "");
					if (label.isEmpty() || !seenLocators.add(label)) {
						continue;
					}
					RelayCitation citation = new RelayCitation();
					citation.setSection(sec);
					if (p.passageId() != null) {
						RelayPassage passageRef = passageRepository.getReferenceById(p.passageId());
						citation.setPassage(passageRef);
					}
					citation.setLocator(label);
					citationRepository.save(citation);
					if (seenLocators.size() >= 4) {
						break;
					}
				}
			}

			int totalProductWords = sectionRepository.findByProductIdOrderBySortOrderAscIdAsc(productId)
					.stream()
					.mapToInt(s -> s.getWords() != null ? s.getWords() : 0)
					.sum();

			productRepository.findById(productId).ifPresent(product -> {
				product.setWordCount(totalProductWords);
				productRepository.save(product);
			});
		});
	}

	private int countWords(String text) {
		if (text == null || text.isBlank()) {
			return 0;
		}
		return text.trim().split("\\s+").length;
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

	private void failStepGracefully(Long productId, String fallbackStatus, String message) {
		failStepGracefully(productId, fallbackStatus, "STEP_ERROR", message);
	}

	private void failStepGracefully(Long productId, String fallbackStatus, String errorCode, String message) {
		if (shuttingDown) {
			return;
		}
		String targetStatus = (fallbackStatus != null && !fallbackStatus.isBlank()) ? fallbackStatus : "todo";
		String code = (errorCode != null && !errorCode.isBlank()) ? errorCode : "STEP_ERROR";
		transactionTemplate.executeWithoutResult(status -> {
			productRepository.findById(productId).ifPresent(product -> {
				product.setStepProgress(null);
				product.setStepStatus(targetStatus);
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

	private void publishLiveProduct(Long productId) {
		RelayProductResponse dto = buildProductResponse(productId);
		if (dto != null) {
			productSseHub.publish(productId, "product", dto, false);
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
			List<RelayCitation> citations = sections.isEmpty()
					? List.of()
					: citationRepository.findBySectionIdInOrderBySectionIdAscIdAsc(
							sections.stream().map(RelaySection::getId).toList());
			List<RelayThreadMessage> messages = threadMessageRepository
					.findByProductIdOrderByCreatedAtAscIdAsc(productId);
			return productMapper.toDto(product, sources, profile, pockets, sections, citations, messages);
		});
	}
}

