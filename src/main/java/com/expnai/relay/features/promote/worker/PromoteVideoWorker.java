package com.expnai.relay.features.promote.worker;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import com.expnai.relay.common.exception.BusinessRuleException;
import com.expnai.relay.common.logging.RelayTrace;
import com.expnai.relay.common.persistence.AuditUserContext;
import com.expnai.relay.domain.entity.RelayListing;
import com.expnai.relay.domain.entity.RelayProduct;
import com.expnai.relay.domain.entity.RelayProductFile;
import com.expnai.relay.domain.entity.RelayPromoAsset;
import com.expnai.relay.domain.entity.RelayThreadMessage;
import com.expnai.relay.domain.enums.RelayPromoAssetStatus;
import com.expnai.relay.domain.enums.RelayPromoAssetType;
import com.expnai.relay.domain.enums.RelayThreadWho;
import com.expnai.relay.domain.repository.RelayListingRepository;
import com.expnai.relay.domain.repository.RelayProductFileRepository;
import com.expnai.relay.domain.repository.RelayProductRepository;
import com.expnai.relay.domain.repository.RelayPromoAssetRepository;
import com.expnai.relay.domain.repository.RelayThreadMessageRepository;
import com.expnai.relay.features.ai.BrandingLlmService.BrandPalette;
import com.expnai.relay.features.product.sse.ProductSseHub;
import com.expnai.relay.features.promote.higgsfield.HiggsfieldClient;
import com.expnai.relay.features.promote.render.FlipThroughRenderEngine;
import com.expnai.relay.features.promote.render.PromoteRenderEngine.RenderProgress;
import com.expnai.relay.features.promote.render.PromoteRenderEngine.RenderRequest;
import com.expnai.relay.features.promote.render.PromoteRenderEngine.RenderResult;
import com.expnai.relay.features.promote.render.PromoteRenderEngineSelector;
import com.expnai.relay.features.promote.render.runtime.BrandVisualTheme;
import com.expnai.relay.features.promote.render.runtime.ProductPdfPageExtractor;
import com.expnai.relay.features.promote.service.PromoPromiseResolver;
import com.expnai.relay.features.promote.service.PromoteMediaSelector;
import com.expnai.relay.features.promote.service.PromoteMediaSelector.GroundedMedia;
import com.expnai.relay.features.promote.service.PromoteMediaSelector.PageMedia;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

/**
 * Async render worker for one grounded promo Short. First video -> GATE; rest -> DONE.
 * Delegates rendering to {@link PromoteRenderEngineSelector} (Higgsfield or Cinematic/Remotion)
 * while preserving Promote status transitions, spend accounting, thread notes, and SSE updates.
 */
@Service
public class PromoteVideoWorker {

	private static final Logger log = LoggerFactory.getLogger(PromoteVideoWorker.class);
	private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

	private final RelayProductRepository productRepository;
	private final RelayPromoAssetRepository promoAssetRepository;
	private final RelayThreadMessageRepository threadMessageRepository;
	private final PromoteMediaSelector mediaSelector;
	private final PromoteRenderEngineSelector renderEngineSelector;
	private final ProductSseHub productSseHub;
	private final TransactionTemplate transactionTemplate;
	private final RelayProductFileRepository productFileRepository;
	private final RelayListingRepository listingRepository;
	private final PromoPromiseResolver promiseResolver;
	private final Set<Long> inFlightAssetIds = ConcurrentHashMap.newKeySet();
	private volatile boolean shuttingDown;

	@EventListener(ContextClosedEvent.class)
	public void onContextClosed(ContextClosedEvent event) {
		shuttingDown = true;
	}

	public boolean isShuttingDown() {
		return shuttingDown;
	}

	public boolean isInFlight(Long assetId) {
		return assetId != null && inFlightAssetIds.contains(assetId);
	}

	/** Adds before handing to the executor; returns false when already queued or rendering. */
	public boolean tryMarkInFlight(Long assetId) {
		return assetId != null && inFlightAssetIds.add(assetId);
	}

	public void unmarkInFlight(Long assetId) {
		if (assetId != null) {
			inFlightAssetIds.remove(assetId);
		}
	}

	@Autowired
	public PromoteVideoWorker(
			RelayProductRepository productRepository,
			RelayPromoAssetRepository promoAssetRepository,
			RelayThreadMessageRepository threadMessageRepository,
			PromoteMediaSelector mediaSelector,
			PromoteRenderEngineSelector renderEngineSelector,
			ProductSseHub productSseHub,
			TransactionTemplate transactionTemplate,
			RelayProductFileRepository productFileRepository,
			RelayListingRepository listingRepository,
			PromoPromiseResolver promiseResolver) {
		this.productRepository = productRepository;
		this.promoAssetRepository = promoAssetRepository;
		this.threadMessageRepository = threadMessageRepository;
		this.mediaSelector = mediaSelector;
		this.renderEngineSelector = renderEngineSelector;
		this.productSseHub = productSseHub;
		this.transactionTemplate = transactionTemplate;
		this.productFileRepository = productFileRepository;
		this.listingRepository = listingRepository;
		this.promiseResolver = promiseResolver;
	}

	/** Backward-compatible constructor for unit tests that do not supply export/listing repositories. */
	public PromoteVideoWorker(
			RelayProductRepository productRepository,
			RelayPromoAssetRepository promoAssetRepository,
			RelayThreadMessageRepository threadMessageRepository,
			PromoteMediaSelector mediaSelector,
			PromoteRenderEngineSelector renderEngineSelector,
			ProductSseHub productSseHub,
			TransactionTemplate transactionTemplate) {
		this(productRepository, promoAssetRepository, threadMessageRepository, mediaSelector,
				renderEngineSelector, productSseHub, transactionTemplate, null, null, null);
	}

	/** Backward-compatible constructor for unit tests that do not supply a promise resolver. */
	public PromoteVideoWorker(
			RelayProductRepository productRepository,
			RelayPromoAssetRepository promoAssetRepository,
			RelayThreadMessageRepository threadMessageRepository,
			PromoteMediaSelector mediaSelector,
			PromoteRenderEngineSelector renderEngineSelector,
			ProductSseHub productSseHub,
			TransactionTemplate transactionTemplate,
			RelayProductFileRepository productFileRepository,
			RelayListingRepository listingRepository) {
		this(productRepository, promoAssetRepository, threadMessageRepository, mediaSelector,
				renderEngineSelector, productSseHub, transactionTemplate, productFileRepository, listingRepository, null);
	}

	@Async("promoRenderTaskExecutor")
	public void generateAsync(Long productId, Long userId, Long assetId, boolean firstVideoGate) {
		generateSync(productId, userId, assetId, firstVideoGate);
	}

	/** True only when this asset is the product's single live VIDEO asset. */
	public boolean isFirstVideoGate(Long productId, Long assetId) {
		List<RelayPromoAsset> videos = promoAssetRepository
				.findByProductIdAndAssetTypeOrderByIdAsc(productId, RelayPromoAssetType.VIDEO);
		return videos != null && videos.size() == 1 && assetId != null && assetId.equals(videos.get(0).getId());
	}

	public static boolean isLocalEngine(String engineId) {
		return FlipThroughRenderEngine.ENGINE_ID.equals(engineId)
				|| "cinematic".equals(engineId);
	}

	/** Synchronous execution path (also used by unit/service tests). */
	public void generateSync(Long productId, Long userId, Long assetId, boolean firstVideoGate) {
		AuditUserContext.setCurrentUserId(userId);
		RelayTrace.step("promote-video start product={} asset={} firstGate={}", productId, assetId, firstVideoGate);
		try {
			RenderContext ctx = loadRenderContext(productId, assetId, firstVideoGate);
			if (ctx == null) {
				return;
			}
			if (shuttingDown) {
				return;
			}
			// Count the attempt in a committed transaction before rendering, so a crash still counts.
			// Only count when still RUNNING; the fourth start (attempts already 3) fails.
			Integer attempts = transactionTemplate.execute(status -> promoAssetRepository.findById(assetId)
					.filter(a -> a.getStatus() == RelayPromoAssetStatus.RUNNING)
					.map(a -> {
						int next = (a.getRenderAttempts() == null ? 0 : a.getRenderAttempts()) + 1;
						a.setRenderAttempts(next);
						promoAssetRepository.save(a);
						return next;
					}).orElse(null));
			if (attempts == null) {
				return;
			}
			if (attempts > 3) {
				failAsset(productId, assetId, "failed", "This video could not be finished. Try again.");
				return;
			}

			transactionTemplate.executeWithoutResult(status -> promoAssetRepository.findById(assetId).ifPresent(asset -> {
				asset.setSourceMediaJson(ctx.media().sourceMediaJson());
				asset.setErrorMessage(null);
				promoAssetRepository.save(asset);
			}));

			RenderRequest req = new RenderRequest(
					productId, userId, assetId, ctx.clipTitle(), ctx.media(), firstVideoGate, ctx.variantIndex(),
					ctx.brandPalette(), ctx.pdfStorageKey(), ctx.sectionTitles(), ctx.priceDisplay(), ctx.promise());
			RenderResult result = renderEngineSelector.execute(
					req, progress -> updateProviderProgressQuietly(assetId, progress));

			if (!HiggsfieldClient.isPlayableHttpsUrl(result.videoUrl())) {
				throw new BusinessRuleException("Promo render engine completed without a playable HTTPS video URL.");
			}
			completeSuccess(productId, assetId, result, firstVideoGate);
			RelayTrace.step("promote-video done product={} asset={} engine={}", productId, assetId, result.engineId());
		}
		catch (Exception ex) {
			if (shuttingDown) {
				log.info("Promote video interrupted by shutdown product={} asset={}", productId, assetId);
				return;
			}
			log.error("Promote video failed product={} asset={}: {}", productId, assetId, ex.getMessage(), ex);
			String msg = ex.getMessage() != null && !ex.getMessage().isBlank()
					? ex.getMessage()
					: "Could not generate the promo video. Try again.";
			failAsset(productId, assetId, inferFailureStatus(msg), msg);
		}
		finally {
			unmarkInFlight(assetId);
			AuditUserContext.clear();
		}
	}

	static final int FLIP_POOL_INTERIOR_PAGES = 24;

	private RenderContext loadRenderContext(Long productId, Long assetId, boolean firstVideoGate) {
		return transactionTemplate.execute(status -> {
			RelayProduct product = productRepository.findById(productId).orElse(null);
			RelayPromoAsset asset = promoAssetRepository.findById(assetId).orElse(null);
			if (product == null || asset == null || asset.getStatus() != RelayPromoAssetStatus.RUNNING) {
				return null;
			}
			boolean isFlipThrough = FlipThroughRenderEngine.ENGINE_ID.equals(
					renderEngineSelector.engineIdFor(firstVideoGate));
			GroundedMedia media = isFlipThrough
					? mediaSelector.selectForProduct(productId, FLIP_POOL_INTERIOR_PAGES)
					: mediaSelector.selectForProduct(productId);
			int variantIndex = resolveVariantIndex(productId, assetId);
			String clipTitle = asset.getTitle() != null && !asset.getTitle().isBlank()
					? asset.getTitle().trim()
					: "Product flip-through";

			BrandPalette brandPalette = media != null ? media.brandPalette() : null;
			List<String> sectionTitles = resolveSectionTitles(media);
			String pdfStorageKey = null;
			String priceDisplay = null;
			if (isFlipThrough) {
				if (productFileRepository != null) {
					List<RelayProductFile> files = productFileRepository.findByProductIdOrderByIdAsc(productId);
					pdfStorageKey = ProductPdfPageExtractor.findLatestLetterPdfKey(files);
				}
				if (listingRepository != null) {
					RelayListing whopListing = listingRepository
							.findFirstByProductIdAndPlatformIgnoreCase(productId, "whop")
							.orElse(null);
					if (whopListing != null) {
						priceDisplay = BrandVisualTheme.formatPrice(whopListing.getPrice(), null);
					}
				}
			}
			String promise = null;
			if (isFlipThrough && promiseResolver != null) {
				String bookTitle = media != null && media.productTitle() != null && !media.productTitle().isBlank()
						? media.productTitle() : null;
				promise = promiseResolver.resolve(product, bookTitle);
			}
			return new RenderContext(
					clipTitle, media, variantIndex, brandPalette, pdfStorageKey, sectionTitles, priceDisplay, promise);
		});
	}

	private static List<String> resolveSectionTitles(GroundedMedia media) {
		if (media == null) {
			return List.of();
		}
		if (media.sectionTitles() != null && !media.sectionTitles().isEmpty()) {
			return media.sectionTitles();
		}
		if (media.pages() != null && !media.pages().isEmpty()) {
			return media.pages().stream()
					.map(PageMedia::title)
					.filter(t -> t != null && !t.isBlank())
					.toList();
		}
		return List.of();
	}

	private int resolveVariantIndex(Long productId, Long assetId) {
		List<RelayPromoAsset> videos = promoAssetRepository
				.findByProductIdAndAssetTypeOrderByIdAsc(productId, RelayPromoAssetType.VIDEO);
		if (videos == null || videos.isEmpty()) {
			return 0;
		}
		for (int i = 0; i < videos.size(); i++) {
			RelayPromoAsset candidate = videos.get(i);
			if (candidate != null && assetId.equals(candidate.getId())) {
				return i;
			}
		}
		return 0;
	}

	private void updateProviderProgressQuietly(Long assetId, RenderProgress progress) {
		if (progress == null) {
			return;
		}
		try {
			transactionTemplate.executeWithoutResult(status -> promoAssetRepository.findById(assetId).ifPresent(asset -> {
				if (progress.providerRequestId() != null && !progress.providerRequestId().isBlank()) {
					asset.setProviderRequestId(progress.providerRequestId());
				}
				if (progress.providerStatus() != null && !progress.providerStatus().isBlank()) {
					asset.setProviderStatus(progress.providerStatus());
				}
				promoAssetRepository.save(asset);
			}));
		}
		catch (RuntimeException ex) {
			log.debug("Could not persist provider progress {} for asset {}", progress.providerStatus(), assetId);
		}
	}

	private void completeSuccess(
			Long productId,
			Long assetId,
			RenderResult result,
			boolean firstVideoGate) {
		transactionTemplate.executeWithoutResult(status -> {
			RelayPromoAsset asset = promoAssetRepository.findById(assetId).orElse(null);
			RelayProduct product = productRepository.findById(productId).orElse(null);
			if (asset == null || product == null) {
				return;
			}
			asset.setUrl(result.videoUrl().trim());
			if (result.providerRequestId() != null && !result.providerRequestId().isBlank()) {
				asset.setProviderRequestId(result.providerRequestId());
			}
			asset.setProviderStatus("completed");
			asset.setErrorMessage(null);
			asset.setStatus(firstVideoGate ? RelayPromoAssetStatus.GATE : RelayPromoAssetStatus.DONE);
			if (asset.getDuration() == null || asset.getDuration().isBlank()) {
				int durSeconds = result.durationSeconds() != null
						? result.durationSeconds()
						: HiggsfieldClient.DEFAULT_DURATION_SECONDS;
				asset.setDuration(formatDuration(durSeconds));
			}
			if (result.coverVariant() != null) {
				asset.setSourceMediaJson(withCoverVariant(asset.getSourceMediaJson(), result.coverVariant()));
				log.info("asset {} used cover variant {}", assetId, result.coverVariant());
			}
			promoAssetRepository.save(asset);

			BigDecimal charge = result.spendUsd() != null ? result.spendUsd() : BigDecimal.ZERO;
			if (charge.signum() > 0) {
				BigDecimal current = product.getSpend() != null ? product.getSpend() : BigDecimal.ZERO;
				product.setSpend(current.add(charge).setScale(6, RoundingMode.HALF_UP));
				productRepository.save(product);
			}

			String note = result.threadNote() != null && !result.threadNote().isBlank()
					? result.threadNote()
					: (firstVideoGate ? "First promo Short is ready for approval." : "Promo Short ready.");
			saveThread(product, note);
		});
		productSseHub.publish(productId, "promote", java.util.Map.of(
				"assetId", String.valueOf(assetId),
				"status", firstVideoGate ? "gate" : "done"), false);
	}

	public void failAsset(Long productId, Long assetId, String message) {
		failAsset(productId, assetId, "failed", message);
	}

	private void failAsset(Long productId, Long assetId, String providerStatus, String message) {
		transactionTemplate.executeWithoutResult(status -> {
			promoAssetRepository.findById(assetId).ifPresent(asset -> {
				asset.setProviderStatus(providerStatus);
				asset.setErrorMessage(truncate(message, 500));
				asset.setUrl(null);
				asset.delete();
				promoAssetRepository.save(asset);
			});
			productRepository.findById(productId).ifPresent(product -> saveThread(product, message));
		});
		productSseHub.publish(productId, "promote", java.util.Map.of(
				"assetId", String.valueOf(assetId),
				"status", "failed",
				"message", message), false);
	}

	private static String inferFailureStatus(String message) {
		String lower = message == null ? "" : message.toLowerCase(Locale.ROOT);
		if (lower.contains("nsfw") || lower.contains("content safety")) {
			return "nsfw";
		}
		if (lower.contains("canceled") || lower.contains("cancelled")) {
			return "canceled";
		}
		if (lower.contains("timed out") || lower.contains("timeout")) {
			return "timeout";
		}
		return "failed";
	}

	private void saveThread(RelayProduct product, String text) {
		RelayThreadMessage msg = new RelayThreadMessage();
		msg.setProduct(product);
		msg.setWho(RelayThreadWho.RELAY);
		msg.setText(text);
		threadMessageRepository.save(msg);
	}

	private static String formatDuration(int seconds) {
		int m = seconds / 60;
		int s = seconds % 60;
		return String.format(Locale.ROOT, "%d:%02d", m, s);
	}

	private static String truncate(String value, int max) {
		if (value == null) {
			return "";
		}
		return value.length() <= max ? value : value.substring(0, max) + "…";
	}

	private static String withCoverVariant(String sourceMediaJson, int coverVariant) {
		try {
			ObjectNode node;
			if (sourceMediaJson != null && !sourceMediaJson.isBlank()) {
				JsonNode parsed = OBJECT_MAPPER.readTree(sourceMediaJson);
				node = parsed != null && parsed.isObject()
						? (ObjectNode) parsed
						: OBJECT_MAPPER.createObjectNode();
			}
			else {
				node = OBJECT_MAPPER.createObjectNode();
			}
			node.put("coverVariant", coverVariant);
			return OBJECT_MAPPER.writeValueAsString(node);
		}
		catch (Exception ex) {
			return sourceMediaJson;
		}
	}

	private record RenderContext(
			String clipTitle,
			GroundedMedia media,
			int variantIndex,
			BrandPalette brandPalette,
			String pdfStorageKey,
			List<String> sectionTitles,
			String priceDisplay,
			String promise
	) {
	}

	/** Kick several remaining videos after gate approve. */
	@Async("promoRenderTaskExecutor")
	public void generateRemainingAsync(Long productId, Long userId, List<Long> assetIds) {
		if (assetIds == null) {
			return;
		}
		for (Long assetId : assetIds) {
			tryMarkInFlight(assetId);
			try {
				generateSync(productId, userId, assetId, false);
			}
			finally {
				unmarkInFlight(assetId);
			}
		}
	}
}
