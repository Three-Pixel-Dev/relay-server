package com.expnai.relay.features.product.ingest;

import java.text.NumberFormat;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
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
import com.expnai.relay.domain.entity.RelayPassage;
import com.expnai.relay.domain.entity.RelayPocket;
import com.expnai.relay.domain.entity.RelayProduct;
import com.expnai.relay.domain.entity.RelaySection;
import com.expnai.relay.domain.entity.RelaySource;
import com.expnai.relay.domain.entity.RelaySourceProfile;
import com.expnai.relay.domain.entity.RelayThreadMessage;
import com.expnai.relay.domain.enums.RelaySourceKind;
import com.expnai.relay.domain.enums.RelaySourceStatus;
import com.expnai.relay.domain.enums.RelayThreadWho;
import com.expnai.relay.domain.repository.RelayPassageRepository;
import com.expnai.relay.domain.repository.RelayPocketRepository;
import com.expnai.relay.domain.repository.RelayProductRepository;
import com.expnai.relay.domain.repository.RelaySectionRepository;
import com.expnai.relay.domain.repository.RelaySourceProfileRepository;
import com.expnai.relay.domain.repository.RelaySourceRepository;
import com.expnai.relay.domain.repository.RelayThreadMessageRepository;
import com.expnai.relay.features.ai.AiPricingService;
import com.expnai.relay.features.ai.AiProviderException;
import com.expnai.relay.features.ai.GeminiEmbeddingService;
import com.expnai.relay.features.ai.SellableGapAdvisor;
import com.expnai.relay.features.ai.SourceSummaryLlmService;
import com.expnai.relay.features.ai.SourceSummaryLlmService.GeneratedSourceProfile;
import com.expnai.relay.features.ai.SourceSummaryLlmService.ThemeItem;
import com.expnai.relay.features.product.dto.response.RelayProductResponse;
import com.expnai.relay.features.product.event.BuildStepReadyEvent;
import com.expnai.relay.features.product.ingest.SourceParserService.ParseResult;
import com.expnai.relay.features.product.ingest.SourceParserService.PassageChunk;
import com.expnai.relay.features.product.ingest.SourceQualityService.QualityCheckResult;
import com.expnai.relay.features.product.mapper.RelayProductMapper;
import com.expnai.relay.features.product.sse.ProductSseHub;
import com.expnai.relay.features.retrieval.PassageRetrievalService;
import com.expnai.relay.features.retrieval.RetrievedPassage;
import com.fasterxml.jackson.databind.ObjectMapper;

import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
public class SourceIngestionWorker {

	private static final Logger log = LoggerFactory.getLogger(SourceIngestionWorker.class);
	private static final int THEME_RETRIEVAL_TOP_K = 8;
	private static final double THEME_HIT_MIN_SCORE = 0.35;
	private static final int THEME_QUERY_MAX_CHARS = 400;

	private final RelayProductRepository productRepository;
	private final RelaySourceRepository sourceRepository;
	private final RelayPassageRepository passageRepository;
	private final RelaySourceProfileRepository sourceProfileRepository;
	private final RelayPocketRepository pocketRepository;
	private final RelaySectionRepository sectionRepository;
	private final RelayThreadMessageRepository threadMessageRepository;
	private final SourceParserService sourceParserService;
	private final SourceQualityService sourceQualityService;
	private final SellableGapAdvisor sellableGapAdvisor;
	private final GeminiEmbeddingService geminiEmbeddingService;
	private final PassageRetrievalService passageRetrievalService;
	private final SourceSummaryLlmService sourceSummaryLlmService;
	private final AiPricingService aiPricingService;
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
	public void ingestAndSummarizeAsync(
			Long productId,
			Long userId,
			String embedApiKey,
			String chatApiKey) {
		AuditUserContext.setCurrentUserId(userId);
		RelayTrace.step("start product={} step=0(Sources) mode=ingestAndSummarize", productId);
		try {
			runPipeline(productId, userId, embedApiKey, chatApiKey);
			RelayTrace.step("done product={} step=0(Sources) mode=ingestAndSummarize", productId);
		}
		catch (Exception ex) {
			log.error("Unexpected failure in ingestion pipeline for product {}: {}", productId, ex.getMessage(), ex);
			String code = ex instanceof AiProviderException aiEx ? aiEx.getErrorCode() : "STEP_ERROR";
			String msg = ex instanceof AiProviderException
					? ex.getMessage()
					: "Source reading encountered an unexpected error. Press Retry.";
			failStepGracefully(productId, code, msg);
		}
		finally {
			AuditUserContext.clear();
		}
	}

	@Async("relayIngestionTaskExecutor")
	public void summarizeExistingPassagesAsync(
			Long productId,
			Long userId,
			String embedApiKey,
			String chatApiKey) {
		AuditUserContext.setCurrentUserId(userId);
		try {
			List<RelaySource> sources = sourceRepository.findByProductIdOrderByCreatedAtAsc(productId);
			long totalPassages = passageRepository.countByProductId(productId);
			if (totalPassages == 0) {
				failStepGracefully(productId,
						"No indexed passages found to summarize. Press Proceed to read your sources.");
				return;
			}
			RelaySourceProfile existingProfile = sourceProfileRepository.findByProductId(productId).orElse(null);
			YoutubeAggregate ytAgg = aggregateYoutubeCoverageFromSources(sources, existingProfile);
			int videosRead = ytAgg.videosWithText();
			int docsRead = (int) sources.stream()
					.filter(s -> s.getStatus() == RelaySourceStatus.READY
							&& (s.getKind() == RelaySourceKind.FILE || s.getKind() == RelaySourceKind.WEB))
					.count();
			Integer postsRead = InstagramCoverageAggregator.completePostPageCaptionsCount(sources);
			List<String> progressLines = new ArrayList<>();
			summarizeAndSaveProfile(
					productId,
					sources,
					videosRead,
					ytAgg.videosChecked(),
					ytAgg.videosCaptioned(),
					ytAgg.videosTranscribed(),
					docsRead,
					postsRead,
					(int) totalPassages,
					embedApiKey,
					chatApiKey,
					progressLines);
		}
		catch (Exception ex) {
			log.error("Unexpected failure summarizing existing passages for product {}: {}",
					productId, ex.getMessage(), ex);
			String code = ex instanceof AiProviderException aiEx ? aiEx.getErrorCode() : "STEP_ERROR";
			String msg = ex instanceof AiProviderException
					? ex.getMessage()
					: "Source summary encountered an unexpected error. Press Retry.";
			failStepGracefully(productId, code, msg);
		}
		finally {
			AuditUserContext.clear();
		}
	}

	private void runPipeline(Long productId, Long userId, String embedApiKey, String chatApiKey) {
		List<RelaySource> sources = sourceRepository.findByProductIdOrderByCreatedAtAsc(productId);
		List<String> progressLines = new ArrayList<>();

		long ytCount = sources.stream().filter(s -> s.getKind() == RelaySourceKind.YOUTUBE).count();
		long fileCount = sources.stream().filter(s -> s.getKind() == RelaySourceKind.FILE).count();
		long webCount = sources.stream().filter(s -> s.getKind() == RelaySourceKind.WEB).count();
		long igCount = sources.stream().filter(s -> s.getKind() == RelaySourceKind.INSTAGRAM).count();

		if (ytCount > 0) {
			long ytSingleCount = sources.stream()
					.filter(s -> s.getKind() == RelaySourceKind.YOUTUBE)
					.filter(s -> SourceParserService.isYoutubeSingleVideoUrl(
							s.getUrl() != null && !s.getUrl().isBlank() ? s.getUrl() : s.getName()))
					.count();
			long ytChannelCount = ytCount - ytSingleCount;
			if (ytChannelCount > 0 && ytSingleCount > 0) {
				addProgress(productId, progressLines, "YouTube: reading channel and linked videos");
			}
			else if (ytChannelCount > 0) {
				addProgress(productId, progressLines, "YouTube: reading up to 30 videos");
			}
			else {
				addProgress(productId, progressLines,
						"YouTube: reading " + (ytSingleCount == 1 ? "this video" : ytSingleCount + " videos"));
			}
		}
		if (fileCount > 0) {
			long mediaCount = sources.stream()
					.filter(s -> s.getKind() == RelaySourceKind.FILE)
					.filter(s -> FfmpegAudioService.isMediaFilename(s.getName()))
					.count();
			long videoCount = sources.stream()
					.filter(s -> s.getKind() == RelaySourceKind.FILE)
					.filter(s -> FfmpegAudioService.isVideoFilename(s.getName()))
					.count();
			if (videoCount > 0 && videoCount == fileCount) {
				addProgress(productId, progressLines,
						"Transcribing audio and selecting unique scenes from "
								+ videoCount + " video" + (videoCount > 1 ? "s" : ""));
			}
			else if (mediaCount > 0 && mediaCount == fileCount) {
				addProgress(productId, progressLines,
						"Transcribing " + mediaCount + " audio file" + (mediaCount > 1 ? "s" : "")
								+ " and splitting into passages");
			}
			else if (mediaCount > 0) {
				addProgress(productId, progressLines,
						"Reading documents, transcribing audio, and splitting into passages");
			}
			else {
				addProgress(productId, progressLines,
						"Reading " + fileCount + " document" + (fileCount > 1 ? "s" : "")
								+ " and splitting into passages");
			}
		}
		if (webCount > 0) {
			addProgress(productId, progressLines, "Reading the linked page");
		}
		if (igCount > 0) {
			addProgress(productId, progressLines, "Instagram: reading public profile bio and post captions");
		}

		int totalVideosRead = 0;
		int totalVideosChecked = 0;
		int totalVideosCaptioned = 0;
		int totalVideosTranscribed = 0;
		boolean hasYoutubeCoverage = false;
		int totalDocsRead = 0;
		int totalPostsRead = 0;
		boolean addedIndexingProgress = false;
		List<String> youtubeFailureMessages = new ArrayList<>();

		for (RelaySource source : sources) {
			if (isProductCancelled(productId)) {
				return;
			}
			markSourceReading(source.getId(), productId);
			RelayTrace.step("product={} source={}({}) state=READING name={}",
					productId, source.getId(), source.getKind(), RelayTrace.truncate(source.getName(), 80));
			try {
				ParseResult parsed = sourceParserService.parseSource(
						source,
						chatApiKey,
						line -> addProgress(productId, progressLines, line),
						productId,
						() -> isProductCancelled(productId));
				if (parsed.chunks() == null || parsed.chunks().isEmpty()) {
					throw new IllegalArgumentException(
							"No readable text content found in " + source.getName() + ".");
				}
				if (!addedIndexingProgress) {
					addProgress(productId, progressLines, "Indexing passages so every section can cite them");
					addedIndexingProgress = true;
				}
				List<EmbeddedChunk> embeddedChunks = new ArrayList<>(parsed.chunks().size());
				for (PassageChunk chunk : parsed.chunks()) {
					if (isProductCancelled(productId)) {
						return;
					}
					String vectorLiteral = geminiEmbeddingService.embedDocumentAsVectorLiteral(
							embedApiKey,
							source.getName(),
							chunk.text(),
							productId,
							0);
					embeddedChunks.add(new EmbeddedChunk(
							chunk.text(), chunk.locator(), chunk.contentOrigin(), vectorLiteral));
				}

				if (isProductCancelled(productId)) {
					resetSourcePending(source.getId());
					return;
				}

				YoutubeSourceCoverage ytCoverage = parsed.youtubeCoverage();
				String ytCoverageJson = serializeYoutubeCoverage(ytCoverage);
				Integer igPostCaptionsCount = source.getKind() == RelaySourceKind.INSTAGRAM
						? parsed.instagramPostCaptionsRead()
						: null;

				// Atomic unit: insert all passages AND transition source to READY with persisted coverage
				transactionTemplate.executeWithoutResult(status -> {
					for (EmbeddedChunk ec : embeddedChunks) {
						passageRetrievalService.insertPassage(
								productId,
								source.getId(),
								userId,
								ec.text(),
								ec.locator(),
								ec.contentOrigin(),
								ec.vectorLiteral());
					}
					sourceRepository.findById(source.getId()).ifPresent(persisted -> {
						persisted.setStatus(RelaySourceStatus.READY);
						persisted.setErrorMessage(null);
						if (parsed.durationSeconds() != null && parsed.durationSeconds() > 0) {
							persisted.setDurationSeconds(parsed.durationSeconds());
						}
						if (ytCoverageJson != null) {
							persisted.setYoutubeCoverageJson(ytCoverageJson);
						}
						persisted.setInstagramPostCaptionsCount(igPostCaptionsCount);
						sourceRepository.save(persisted);
					});
				});

				totalVideosRead += parsed.videosRead();
				totalDocsRead += parsed.docsRead();
				totalPostsRead += parsed.postsRead();
				if (ytCoverage != null) {
					hasYoutubeCoverage = true;
					totalVideosChecked += ytCoverage.videosChecked();
					totalVideosCaptioned += ytCoverage.captionedVideos();
					totalVideosTranscribed += ytCoverage.transcribedVideos();
				}
				if (parsed.durationSeconds() != null && parsed.durationSeconds() > 0) {
					source.setDurationSeconds(parsed.durationSeconds());
				}
				if (ytCoverageJson != null) {
					source.setYoutubeCoverageJson(ytCoverageJson);
				}
				source.setInstagramPostCaptionsCount(igPostCaptionsCount);
				source.setStatus(RelaySourceStatus.READY);
				RelayTrace.step("product={} source={}({}) state=READY chunks={}",
						productId, source.getId(), source.getKind(), embeddedChunks.size());

				if (ytCoverage != null && (!ytCoverage.missingVideos().isEmpty() || !ytCoverage.warnings().isEmpty())) {
					appendThreadMessage(productId, RelayThreadWho.RELAY,
							buildYoutubePartialNotice(source.getName(), ytCoverage));
				}
			}
			catch (IngestionCancelledException cancelledEx) {
				resetSourcePending(source.getId());
				return;
			}
			catch (Exception sourceEx) {
				if (sourceEx instanceof AiProviderException aiEx) {
					resetSourcePending(source.getId());
					throw aiEx;
				}
				log.warn("Source {} ({}) failed during ingestion: {}",
						source.getId(), source.getName(), sourceEx.getMessage());
				String ytCoverageJson = null;
				if (sourceEx instanceof YoutubeIngestionException ytEx && ytEx.getCoverage() != null) {
					YoutubeSourceCoverage ytCoverage = ytEx.getCoverage();
					ytCoverageJson = serializeYoutubeCoverage(ytCoverage);
					hasYoutubeCoverage = true;
					totalVideosChecked += ytCoverage.videosChecked();
					totalVideosCaptioned += ytCoverage.captionedVideos();
					totalVideosTranscribed += ytCoverage.transcribedVideos();
				}
				String friendlyErr;
				if (source.getKind() == RelaySourceKind.YOUTUBE) {
					friendlyErr = (sourceEx.getMessage() != null && !sourceEx.getMessage().isBlank())
							? sourceEx.getMessage().trim()
							: "We couldn't read captions or audio from this YouTube link. Upload the video, audio, or transcript file instead.";
					youtubeFailureMessages.add(friendlyErr);
				}
				else if (source.getKind() == RelaySourceKind.WEB || source.getKind() == RelaySourceKind.INSTAGRAM) {
					friendlyErr = "We couldn't read this link";
				}
				else {
					friendlyErr = (sourceEx.getMessage() != null && !sourceEx.getMessage().isBlank())
							? sourceEx.getMessage()
							: "We couldn't read this source";
				}
				markSourceFailed(source.getId(), productId, friendlyErr, ytCoverageJson);
				RelayTrace.step("product={} source={}({}) state=FAILED reason={}",
						productId, source.getId(), source.getKind(), RelayTrace.truncate(friendlyErr, 120));
				if (source.getKind() == RelaySourceKind.YOUTUBE) {
					appendThreadMessage(productId, RelayThreadWho.RELAY, friendlyErr);
				}
				else {
					appendThreadMessage(productId, RelayThreadWho.RELAY,
							friendlyErr + " (**" + source.getName() + "**).");
				}
			}
		}

		if (isProductCancelled(productId)) {
			return;
		}

		long totalPassages = passageRepository.countByProductId(productId);
		if (totalPassages == 0) {
			String failMsg;
			if (!youtubeFailureMessages.isEmpty()) {
				failMsg = youtubeFailureMessages.get(0);
			}
			else {
				boolean anyLink = webCount > 0 || ytCount > 0 || igCount > 0;
				failMsg = anyLink
						? "We couldn't read this link. Replace or remove it and press Proceed again."
						: "No passages could be indexed from the sources. Replace or remove the failed source and press Proceed again.";
			}
			failStepGracefully(productId, failMsg);
			return;
		}

		RelayProduct snapshot = productRepository.findById(productId).orElse(null);
		if (snapshot == null || snapshot.isCancelled()) {
			return;
		}

		List<RelaySource> latestSources = sourceRepository.findByProductIdOrderByCreatedAtAsc(productId);
		List<RelayPassage> indexedPassages = passageRepository.findByProductIdOrderByIdAsc(productId);
		Integer aggregatedPostsRead = InstagramCoverageAggregator.completePostPageCaptionsCount(latestSources);
		int advisorPostsCount = aggregatedPostsRead != null ? aggregatedPostsRead : totalPostsRead;
		QualityCheckResult quality = sourceQualityService.evaluate(chatApiKey, snapshot, latestSources, indexedPassages);
		if (quality.failsGate() && !snapshot.isQualityOverride()) {
			String warningText = quality.warningMessage();
			String threadText;
			if (quality.nonTeachable()) {
				threadText = "Sources are not suitable for a paid digital product.";
			}
			else {
				threadText = quality.instagramOnly()
						? "Instagram alone is not enough to write the product yet."
						: "Sources look thin.";
				if (sellableGapAdvisor != null) {
					SellableGapAdvisor.GapAdvice advice = sellableGapAdvisor.advise(
							chatApiKey,
							snapshot,
							latestSources,
							indexedPassages,
							sourceQualityService.measureMass(latestSources, indexedPassages),
							quality.thin(),
							quality.instagramOnly(),
							totalVideosRead,
							totalDocsRead,
							advisorPostsCount,
							quality.warningMessage());
					if (advice != null && advice.advisory() != null && !advice.advisory().isBlank()) {
						warningText = advice.advisory();
					}
				}
			}
			warningText = SourceQualityService.ensureInstagramOnlyGuidance(warningText, quality.instagramOnly());
			final String finalWarningText = warningText;
			transactionTemplate.executeWithoutResult(status -> {
				RelayProduct product = productRepository.findById(productId).orElse(null);
				if (product == null) {
					return;
				}
				sourceProfileRepository.deleteHardByProductId(productId);
				product.setStepProgress(null);
				product.setStepStatus("quality_gate");
				product.setQualityWarning(finalWarningText);
				productRepository.save(product);
				saveThreadMessage(product, RelayThreadWho.RELAY, threadText);
			});
			publishTerminalProduct(productId);
			return;
		}

		summarizeAndSaveProfile(
				productId,
				latestSources,
				totalVideosRead,
				hasYoutubeCoverage ? totalVideosChecked : null,
				hasYoutubeCoverage ? totalVideosCaptioned : null,
				hasYoutubeCoverage ? totalVideosTranscribed : null,
				totalDocsRead,
				aggregatedPostsRead,
				(int) totalPassages,
				embedApiKey,
				chatApiKey,
				progressLines);
	}

	private void summarizeAndSaveProfile(
			Long productId,
			List<RelaySource> sources,
			int totalVideosRead,
			Integer totalVideosChecked,
			Integer totalVideosCaptioned,
			Integer totalVideosTranscribed,
			int totalDocsRead,
			Integer totalPostsRead,
			int totalPassages,
			String embedApiKey,
			String chatApiKey,
			List<String> progressLines) {
		addProgress(productId, progressLines, "Summarising niche, themes, voice and audience");

		RelayProduct snapshot = productRepository.findById(productId).orElse(null);
		if (snapshot == null || snapshot.isCancelled()) {
			return;
		}

		String queryText = buildSummarySearchQuery(snapshot, sources);
		List<RetrievedPassage> topPassages = passageRetrievalService.retrieveWithApiKey(
				productId,
				queryText,
				25,
				embedApiKey,
				0);
		if (topPassages == null || topPassages.isEmpty()) {
			failStepGracefully(productId, "We couldn't read enough content from these sources to summarize them.");
			return;
		}

		GeneratedSourceProfile generated = sourceSummaryLlmService.summarizePassages(
				chatApiKey,
				snapshot,
				topPassages,
				totalPassages);

		List<ThemeItem> scoredThemes = generated.viable()
				? scoreThemesFromRetrieval(
						productId,
						generated.themes(),
						totalPassages,
						snapshot.isQualityOverride(),
						embedApiKey)
				: List.of();

		final int finalVideos = totalVideosRead;
		final Integer finalVideosChecked = totalVideosChecked;
		final Integer finalVideosCaptioned = totalVideosCaptioned;
		final Integer finalVideosTranscribed = totalVideosTranscribed;
		final int finalDocs = totalDocsRead;
		final Integer finalPosts = totalPostsRead;
		final int finalPassages = totalPassages;
		final String sanitizedNiche = sanitizeNiche(generated.niche(), sources);
		final boolean isViable = generated.viable();

		transactionTemplate.executeWithoutResult(status -> {
			RelayProduct product = productRepository.findById(productId).orElse(null);
			if (product == null) {
				return;
			}
			sourceProfileRepository.deleteHardByProductId(productId);
			RelaySourceProfile profile = new RelaySourceProfile();
			profile.setProduct(product);
			profile.setNiche(sanitizedNiche);
			profile.setTransformation(generated.transformation());
			try {
				profile.setThemesJson(objectMapper.writeValueAsString(scoredThemes));
			}
			catch (Exception ex) {
				profile.setThemesJson("[]");
			}
			profile.setVerdict(generated.verdict());
			profile.setAudience(generated.audience());
			profile.setVoice(generated.voice());
			profile.setVideosCount(finalVideos);
			profile.setVideosCheckedCount(finalVideosChecked);
			profile.setVideosCaptionedCount(finalVideosCaptioned);
			profile.setVideosTranscribedCount(finalVideosTranscribed);
			profile.setDocsCount(finalDocs);
			profile.setPostsCount(finalPosts);
			profile.setPassagesCount(finalPassages);
			profile.setViable(isViable);
			sourceProfileRepository.save(profile);

			if (product.isAutoNamed() && !sanitizedNiche.isBlank()) {
				String nextName = sanitizedNiche.length() > 120
						? sanitizedNiche.substring(0, 120).trim()
						: sanitizedNiche;
				product.setName(nextName);
				product.setAutoNamed(false);
			}

			product.setStepProgress(null);
			boolean igOnly = SourceQualityService.instagramOnly(sources);
			if (!product.isQualityOverride() && !igOnly) {
				product.setQualityWarning(null);
			}
			else {
				String nextWarning = product.getQualityWarning();
				if (nextWarning == null || nextWarning.isBlank()) {
					if (generated.advisory() != null && !generated.advisory().isBlank()) {
						nextWarning = generated.advisory().trim();
					}
					else if (igOnly) {
						nextWarning = SourceQualityService.INSTAGRAM_ONLY_FALLBACK;
					}
					else {
						nextWarning = sourceQualityService.formatThinChip(
								sources,
								passageRepository.findByProductIdOrderByIdAsc(productId));
					}
				}
				product.setQualityWarning(SourceQualityService.ensureInstagramOnlyGuidance(nextWarning, igOnly));
			}
			product.setStepStatus("review");
			productRepository.save(product);

			String summaryMsg = buildSummaryReadyMessage(
					finalVideos,
					finalVideosChecked,
					finalVideosCaptioned,
					finalVideosTranscribed,
					finalDocs,
					finalPosts,
					finalPassages,
					isViable);
			saveThreadMessage(product, RelayThreadWho.RELAY, summaryMsg);
		});

		publishTerminalProduct(productId);
		eventPublisher.publishEvent(new BuildStepReadyEvent(productId, 0));
	}

	private List<ThemeItem> scoreThemesFromRetrieval(
			Long productId,
			List<ThemeItem> rawThemes,
			int totalPassages,
			boolean thin,
			String embedApiKey) {
		if (rawThemes == null || rawThemes.isEmpty()) {
			return List.of();
		}
		int topK = Math.min(THEME_RETRIEVAL_TOP_K, Math.max(3, totalPassages));
		double minScore = thin ? 0.45 : THEME_HIT_MIN_SCORE;

		List<ThemeItem> scored = new ArrayList<>(rawThemes.size());
		for (ThemeItem theme : rawThemes) {
			String themeQuery = buildThemeQuery(theme.t(), theme.d());
			int hits = 0;
			try {
				List<RetrievedPassage> matches = passageRetrievalService.retrieveWithApiKey(
						productId,
						themeQuery,
						topK,
						embedApiKey,
						0);
				hits = (int) matches.stream()
						.filter(p -> p.score() >= minScore)
						.count();
			}
			catch (Exception ex) {
				log.warn("Per-theme retrieval scoring failed for product {} theme '{}': {}",
						productId, theme.t(), ex.getMessage());
			}
			String hitLevel = SourceSummaryLlmService.levelFromHits(hits);
			String clampedLevel = SourceSummaryLlmService.clampLevel(hitLevel, thin);
			scored.add(new ThemeItem(theme.t(), theme.d(), clampedLevel, hits));
		}
		return scored;
	}

	private String buildThemeQuery(String title, String description) {
		String t = title != null ? title.trim() : "";
		String d = description != null ? description.trim() : "";
		String combined = (t + " " + d).trim();
		if (combined.isEmpty()) {
			return "core method theme";
		}
		return combined.length() > THEME_QUERY_MAX_CHARS
				? combined.substring(0, THEME_QUERY_MAX_CHARS)
				: combined;
	}

	private String buildSummarySearchQuery(RelayProduct product, List<RelaySource> sources) {
		StringBuilder sb = new StringBuilder();
		if (product.getName() != null && !product.getName().isBlank()) {
			sb.append(product.getName().trim()).append(' ');
		}
		if (product.getInput() != null && !product.getInput().isBlank()) {
			sb.append(product.getInput().trim()).append(' ');
		}
		if (product.getStepNote() != null && !product.getStepNote().isBlank()) {
			sb.append(product.getStepNote().trim()).append(' ');
		}
		sb.append("core method niche transformation themes audience voice");
		return sb.toString().trim();
	}

	String sanitizeNiche(String rawNiche, List<RelaySource> sources) {
		if (rawNiche == null || rawNiche.isBlank()) {
			return "";
		}
		String trimmed = rawNiche.trim();
		String normalized = stripFileExtension(trimmed).toLowerCase(Locale.ROOT);
		if (normalized.equals("invoice")
				|| normalized.equals("receipt")
				|| normalized.equals("statement")
				|| normalized.equals("billing statement")
				|| normalized.equals("bank statement")
				|| normalized.equals("purchase order")
				|| normalized.equals("cv")
				|| normalized.equals("resume")
				|| normalized.equals("curriculum vitae")
				|| normalized.equals("tax form")
				|| normalized.equals("document")
				|| normalized.equals("untitled")
				|| normalized.equals("untitled product")) {
			return "";
		}
		if (sources != null) {
			for (RelaySource s : sources) {
				if (s.getName() != null && !s.getName().isBlank()) {
					String sourceBase = stripFileExtension(s.getName().trim()).toLowerCase(Locale.ROOT);
					if (!sourceBase.isEmpty() && (normalized.equals(sourceBase)
							|| normalized.equals(s.getName().trim().toLowerCase(Locale.ROOT)))) {
						return "";
					}
				}
			}
		}
		return trimmed;
	}

	private String stripFileExtension(String name) {
		int dot = name.lastIndexOf('.');
		return (dot > 0) ? name.substring(0, dot).trim() : name;
	}

	static String buildSummaryReadyMessage(
			int videos,
			Integer videosChecked,
			Integer videosCaptioned,
			Integer videosTranscribed,
			int docs,
			Integer posts,
			int passages,
			boolean viable) {
		List<String> parts = new ArrayList<>();
		if (videosChecked != null && videosChecked > 0) {
			int cap = videosCaptioned != null ? videosCaptioned : 0;
			int tr = videosTranscribed != null ? videosTranscribed : 0;
			parts.add("Videos with text: " + videos + " / " + videosChecked
					+ " (YouTube captions: " + cap + " · Audio transcribed: " + tr + ")");
		}
		else if (videos > 0) {
			parts.add(videos + " video" + (videos > 1 ? "s" : ""));
		}
		if (docs > 0) {
			parts.add(docs + " document" + (docs > 1 ? "s" : ""));
		}
		if (posts != null) {
			parts.add(posts + " Instagram post-page caption" + (posts == 1 ? "" : "s"));
		}
		String readPart;
		if (parts.isEmpty()) {
			readPart = "sources";
		}
		else if (parts.size() == 1) {
			readPart = parts.get(0);
		}
		else if (parts.size() == 2) {
			readPart = parts.get(0) + " and " + parts.get(1);
		}
		else {
			readPart = parts.get(0) + ", " + parts.get(1) + ", and " + parts.get(2);
		}
		String formattedPassages = NumberFormat.getIntegerInstance(Locale.US).format(passages);
		if (!viable) {
			return "Read " + readPart + "; " + formattedPassages
					+ (passages == 1 ? " passage" : " passages")
					+ " indexed. These sources don't contain enough real teaching content for a paid product. Add a course, transcript, or document and I'll re-check.";
		}
		return "Read " + readPart + "; " + formattedPassages
				+ (passages == 1 ? " passage" : " passages")
				+ " indexed. Here is what the sources say. If it matches, I use it to find the pockets and to write in this voice. Uploaded documents take priority over what I infer.";
	}

	private record YoutubeAggregate(
			int videosWithText,
			Integer videosChecked,
			Integer videosCaptioned,
			Integer videosTranscribed
	) {
	}

	YoutubeAggregate aggregateYoutubeCoverageFromSources(
			List<RelaySource> sources,
			RelaySourceProfile existingProfile) {
		List<RelaySource> ytSources = sources.stream()
				.filter(s -> s.getKind() == RelaySourceKind.YOUTUBE)
				.toList();
		if (ytSources.isEmpty()) {
			return new YoutubeAggregate(0, null, null, null);
		}

		int checked = 0;
		int withText = 0;
		int captioned = 0;
		int transcribed = 0;
		boolean allHaveCoverage = true;

		for (RelaySource s : ytSources) {
			if (s.getStatus() != RelaySourceStatus.READY && s.getStatus() != RelaySourceStatus.FAILED) {
				continue;
			}
			YoutubeSourceCoverage cov = parseYoutubeCoverage(s.getYoutubeCoverageJson());
			if (cov == null) {
				allHaveCoverage = false;
				break;
			}
			checked += cov.videosChecked();
			withText += cov.videosWithText();
			captioned += cov.captionedVideos();
			transcribed += cov.transcribedVideos();
		}

		if (allHaveCoverage && checked > 0) {
			return new YoutubeAggregate(withText, checked, captioned, transcribed);
		}

		// Legacy records without persisted coverage: preserve prior videosCount without inventing breakdown.
		int fallbackVideos = (existingProfile != null && existingProfile.getVideosCount() != null)
				? existingProfile.getVideosCount()
				: (int) ytSources.stream().filter(s -> s.getStatus() == RelaySourceStatus.READY).count();
		return new YoutubeAggregate(fallbackVideos, null, null, null);
	}

	private String serializeYoutubeCoverage(YoutubeSourceCoverage coverage) {
		if (coverage == null) {
			return null;
		}
		try {
			return objectMapper.writeValueAsString(coverage);
		}
		catch (Exception ex) {
			log.warn("Failed to serialize YouTube coverage: {}", ex.getMessage());
			return null;
		}
	}

	private YoutubeSourceCoverage parseYoutubeCoverage(String json) {
		if (json == null || json.isBlank()) {
			return null;
		}
		try {
			return objectMapper.readValue(json, YoutubeSourceCoverage.class);
		}
		catch (Exception ex) {
			return null;
		}
	}

	static String buildYoutubePartialNotice(String sourceName, YoutubeSourceCoverage coverage) {
		String label = (sourceName != null && !sourceName.isBlank()) ? sourceName : "YouTube";
		StringBuilder sb = new StringBuilder();
		sb.append("**").append(label).append("**\n")
				.append("Videos with text: ").append(coverage.videosWithText()).append(" / ").append(coverage.videosChecked())
				.append(" · YouTube captions: ").append(coverage.captionedVideos())
				.append(" · Audio transcribed: ").append(coverage.transcribedVideos());

		if (!coverage.missingVideos().isEmpty()) {
			int missingCount = coverage.missingVideos().size();
			sb.append("\n\nSkipped ").append(missingCount)
					.append(missingCount == 1 ? " video" : " videos")
					.append(" (no usable captions or audio transcript):");
			int shown = Math.min(5, missingCount);
			for (int i = 0; i < shown; i++) {
				YoutubeSourceCoverage.MissingVideo mv = coverage.missingVideos().get(i);
				String reason = mv.reason() != null
						? mv.reason().replaceFirst("(?i)^Captions unavailable;\\s*", "").trim()
						: "Unavailable";
				sb.append("\n- **").append(mv.title()).append("** — ").append(reason);
			}
			if (missingCount > shown) {
				sb.append("\n- …and ").append(missingCount - shown).append(" more");
			}
			sb.append("\n\nUpload audio, video, or a transcript (.mp3, .mp4, .srt, .txt) via **Add sources** to include them.");
		}

		if (!coverage.warnings().isEmpty()) {
			int warnShown = Math.min(3, coverage.warnings().size());
			sb.append("\n\nNotes:");
			for (int i = 0; i < warnShown; i++) {
				sb.append("\n- ").append(coverage.warnings().get(i));
			}
			if (coverage.warnings().size() > warnShown) {
				sb.append("\n- +").append(coverage.warnings().size() - warnShown).append(" more short-caption warnings");
			}
		}

		return sb.toString();
	}

	private boolean isProductCancelled(Long productId) {
		return productRepository.findById(productId)
				.map(RelayProduct::isCancelled)
				.orElse(true);
	}

	private void addProgress(Long productId, List<String> progressLines, String newLine) {
		if (!progressLines.isEmpty() && isReplaceableProgressLine(progressLines.get(progressLines.size() - 1), newLine)) {
			progressLines.set(progressLines.size() - 1, newLine);
		}
		else {
			progressLines.add(newLine);
		}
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

	private boolean isReplaceableProgressLine(String previous, String next) {
		if (previous == null || next == null) {
			return false;
		}
		if (previous.startsWith("OCR page ") && next.startsWith("OCR page ")) {
			int prevOf = previous.indexOf(" of ");
			int nextOf = next.indexOf(" of ");
			return prevOf > 0 && nextOf > 0 && previous.substring(prevOf).equals(next.substring(nextOf));
		}
		boolean prevVideo = previous.contains(": video ") || previous.startsWith("Transcribing audio from ");
		boolean nextVideo = next.contains(": video ") || next.startsWith("Transcribing audio from ");
		if (prevVideo && nextVideo) {
			if (previous.contains(": video ") && next.contains(": video ")) {
				int prevColon = previous.indexOf(": video ");
				int nextColon = next.indexOf(": video ");
				return previous.substring(0, prevColon).equals(next.substring(0, nextColon));
			}
			return true;
		}
		if (previous.contains(": transcribing audio for video ") && next.contains(": transcribing audio for video ")) {
			int prevColon = previous.indexOf(": transcribing audio for video ");
			int nextColon = next.indexOf(": transcribing audio for video ");
			return previous.substring(0, prevColon).equals(next.substring(0, nextColon));
		}
		if (previous.startsWith("Transcribing audio from ") && next.startsWith("Transcribing audio from ")) {
			return true;
		}
		return false;
	}

	private void markSourceReading(Long sourceId, Long productId) {
		transactionTemplate.executeWithoutResult(status -> {
			passageRepository.deleteHardBySourceIdAndProductId(sourceId, productId);
			sourceRepository.findById(sourceId).ifPresent(source -> {
				source.setStatus(RelaySourceStatus.READING);
				source.setErrorMessage(null);
				source.setYoutubeCoverageJson(null);
				source.setInstagramPostCaptionsCount(null);
				sourceRepository.save(source);
			});
		});
	}

	private void markSourceFailed(Long sourceId, Long productId, String errorMsg, String youtubeCoverageJson) {
		transactionTemplate.executeWithoutResult(status -> {
			passageRepository.deleteHardBySourceIdAndProductId(sourceId, productId);
			sourceRepository.findById(sourceId).ifPresent(source -> {
				source.setStatus(RelaySourceStatus.FAILED);
				source.setErrorMessage(errorMsg != null ? errorMsg : "Failed to read source");
				source.setInstagramPostCaptionsCount(null);
				if (youtubeCoverageJson != null) {
					source.setYoutubeCoverageJson(youtubeCoverageJson);
				}
				sourceRepository.save(source);
			});
		});
	}

	private record EmbeddedChunk(String text, String locator, String contentOrigin, String vectorLiteral) {
	}

	private void appendThreadMessage(Long productId, RelayThreadWho who, String text) {
		transactionTemplate.executeWithoutResult(status -> {
			productRepository.findById(productId).ifPresent(product -> saveThreadMessage(product, who, text));
		});
	}

	private void saveThreadMessage(RelayProduct product, RelayThreadWho who, String text) {
		RelayThreadMessage msg = new RelayThreadMessage();
		msg.setProduct(product);
		msg.setWho(who);
		msg.setText(text);
		threadMessageRepository.save(msg);
	}

	private void resetSourcePending(Long sourceId) {
		transactionTemplate.executeWithoutResult(status -> {
			sourceRepository.findById(sourceId).ifPresent(source -> {
				source.setStatus(RelaySourceStatus.PENDING);
				source.setErrorMessage(null);
				source.setInstagramPostCaptionsCount(null);
				sourceRepository.save(source);
			});
		});
	}

	private void failStepGracefully(Long productId, String message) {
		failStepGracefully(productId, "STEP_ERROR", message);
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

