package com.expnai.relay.features.promote.worker;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import javax.imageio.ImageIO;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import com.expnai.relay.common.logging.RelayTrace;
import com.expnai.relay.common.persistence.AuditUserContext;
import com.expnai.relay.domain.entity.RelayBrand;
import com.expnai.relay.domain.entity.RelayProduct;
import com.expnai.relay.domain.entity.RelayProductFile;
import com.expnai.relay.domain.entity.RelayPromoAsset;
import com.expnai.relay.domain.entity.RelaySection;
import com.expnai.relay.domain.entity.RelayThreadMessage;
import com.expnai.relay.domain.enums.RelayPromoAssetStatus;
import com.expnai.relay.domain.enums.RelayPromoAssetType;
import com.expnai.relay.domain.enums.RelayThreadWho;
import com.expnai.relay.domain.repository.RelayBrandRepository;
import com.expnai.relay.domain.repository.RelayProductFileRepository;
import com.expnai.relay.domain.repository.RelayProductRepository;
import com.expnai.relay.domain.repository.RelayPromoAssetRepository;
import com.expnai.relay.domain.repository.RelaySectionRepository;
import com.expnai.relay.domain.repository.RelayThreadMessageRepository;
import com.expnai.relay.features.ai.BrandingLlmService;
import com.expnai.relay.features.ai.BrandingLlmService.BrandPalette;
import com.expnai.relay.features.product.sse.ProductSseHub;
import com.expnai.relay.features.product.storage.FileStorageService;
import com.expnai.relay.features.promote.render.runtime.ProductPdfPageExtractor;
import com.expnai.relay.features.promote.render.runtime.ProductPdfPageExtractor.ExtractedPage;
import com.expnai.relay.features.promote.worker.PinDraftBuilder.Draft;
import com.expnai.relay.features.promote.worker.PinDraftBuilder.Style;
import com.fasterxml.jackson.databind.ObjectMapper;

import lombok.RequiredArgsConstructor;

/** Generates 40 vertical 1000x1500 Pinterest pins grounded in real sections, pages and covers. */
@Service
@RequiredArgsConstructor
public class PromotePinWorker {

	public static final int TARGET_PIN_COUNT = 40;
	public static final int MAX_DISTINCT_PAGES = 12;
	private static final Logger log = LoggerFactory.getLogger(PromotePinWorker.class);
	private static final Duration MARKER_TTL = Duration.ofMinutes(30);

	private final RelayProductRepository productRepository;
	private final RelayBrandRepository brandRepository;
	private final RelaySectionRepository sectionRepository;
	private final RelayPromoAssetRepository promoAssetRepository;
	private final RelayThreadMessageRepository threadMessageRepository;
	private final FileStorageService fileStorageService;
	private final ProductSseHub productSseHub;
	private final TransactionTemplate transactionTemplate;
	private final RelayProductFileRepository productFileRepository;
	private final ObjectMapper objectMapper;
	private final Set<Long> inFlightProducts = ConcurrentHashMap.newKeySet();
	private final Set<Long> runningProducts = ConcurrentHashMap.newKeySet();
	private volatile boolean shuttingDown;

	@EventListener(ContextClosedEvent.class)
	public void onContextClosed(ContextClosedEvent event) {
		shuttingDown = true;
	}

	public boolean isShuttingDown() {
		return shuttingDown;
	}

	public boolean isInFlight(Long productId) {
		return productId != null && (inFlightProducts.contains(productId) || runningProducts.contains(productId));
	}

	/** Queue-side mark only; the worker adds its own running mark. */
	public boolean tryMarkInFlight(Long productId) {
		return productId != null && !runningProducts.contains(productId) && inFlightProducts.add(productId);
	}

	public void unmarkInFlight(Long productId) {
		if (productId != null) {
			inFlightProducts.remove(productId);
		}
	}

	public boolean reserveGenerationSlot(RelayProduct product) {
		return reserveGenerationSlot(product, false);
	}

	public boolean reserveGenerationSlot(RelayProduct product, boolean regenerate) {
		List<RelayPromoAsset> existing = promoAssetRepository
				.findByProductIdAndAssetTypeOrderByIdAsc(product.getId(), RelayPromoAssetType.IMAGE);
		boolean hasDone = existing.stream().anyMatch(a -> a.getStatus() == RelayPromoAssetStatus.DONE
				|| a.getStatus() == RelayPromoAssetStatus.SCHEDULED);
		if (!regenerate && hasDone) {
			return false;
		}
		Instant now = Instant.now();
		for (RelayPromoAsset a : existing) {
			if (a.getStatus() == RelayPromoAssetStatus.RUNNING
					&& (a.getCreatedAt() == null || a.getCreatedAt().isAfter(now.minus(MARKER_TTL)))) {
				return false;
			}
		}
		for (RelayPromoAsset a : existing) {
			if (a.getStatus() == RelayPromoAssetStatus.RUNNING) {
				a.delete();
				promoAssetRepository.save(a);
			}
		}
		RelayPromoAsset marker = new RelayPromoAsset();
		marker.setProduct(product);
		marker.setAssetType(RelayPromoAssetType.IMAGE);
		marker.setStatus(RelayPromoAssetStatus.RUNNING);
		marker.setTitle("Generating pin graphics…");
		marker.setProviderStatus("in_progress");
		promoAssetRepository.saveAndFlush(marker);
		return true;
	}

	@Async("relayIngestionTaskExecutor")
	public void generatePinsAsync(Long productId, Long userId) {
		generatePinsSync(productId, userId, false);
	}

	@Async("relayIngestionTaskExecutor")
	public void generatePinsAsync(Long productId, Long userId, boolean regenerate) {
		generatePinsSync(productId, userId, regenerate);
	}

	public int generatePinsSync(Long productId, Long userId) {
		return generatePinsSync(productId, userId, false);
	}
	public int generatePinsSync(Long productId, Long userId, boolean regenerate) {
		if (productId == null || !runningProducts.add(productId)) {
			return 0;
		}
		AuditUserContext.setCurrentUserId(userId);
		RelayTrace.step("promote-pins start product={} regenerate={}", productId, regenerate);
		try {
			if (shuttingDown) {
				return 0;
			}
			PinContext ctx = loadContext(productId);
			if (ctx == null) {
				return 0;
			}
			if (!regenerate && ctx.hasDone()) {
				return 0;
			}
			if (shuttingDown) {
				return 0;
			}
			// Count the attempt on the RUNNING marker in its own committed transaction when generation really starts.
			// Three starts allowed; the next start (attempts > 3) fails.
			Integer attempts = transactionTemplate.execute(status -> {
				List<RelayPromoAsset> existing = promoAssetRepository
						.findByProductIdAndAssetTypeOrderByIdAsc(productId, RelayPromoAssetType.IMAGE);
				for (RelayPromoAsset a : existing) {
					if (a.getStatus() == RelayPromoAssetStatus.RUNNING) {
						int next = (a.getRenderAttempts() == null ? 0 : a.getRenderAttempts()) + 1;
						a.setRenderAttempts(next);
						promoAssetRepository.save(a);
						return next;
					}
				}
				return null;
			});
			if (attempts != null && attempts > 3) {
				failPins(productId);
				return 0;
			}
			int coverCount = ctx.covers() != null ? ctx.covers().size() : 0;
			List<Draft> drafts = PinDraftBuilder.build(ctx.productTitle(), ctx.sections(),
					ctx.pages(), coverCount, TARGET_PIN_COUNT, ctx.coverHeadline());
			List<RenderedPin> rendered = new ArrayList<>();
			for (int i = 0; i < drafts.size(); i++) {
				Draft draft = drafts.get(i);
				byte[] png = PinGraphicRenderer.render(draft, ctx.palette(), i,
						pageFor(draft, ctx), coverFor(draft, ctx));
				if (png == null || png.length == 0) {
					log.warn("Pin render failed product={} index={} style={}", productId, i, draft.style());
					continue;
				}
				String key = fileStorageService.storeGraphicBytes(productId, "pin-" + (i + 1) + ".png", png);
				rendered.add(new RenderedPin(i + 1, draft, key));
			}
			if (rendered.size() < TARGET_PIN_COUNT) {
				if (!shuttingDown) {
					removeMarkers(productId);
				}
				log.warn("Pin generation short product={} rendered={} (need {})", productId, rendered.size(), TARGET_PIN_COUNT);
				return 0;
			}
			int created = transactionTemplate.execute(status -> {
				RelayProduct product = productRepository.findById(productId).orElse(null);
				if (product == null) {
					return 0;
				}
				List<RelayPromoAsset> existing = promoAssetRepository
						.findByProductIdAndAssetTypeOrderByIdAsc(productId, RelayPromoAssetType.IMAGE);
				for (RelayPromoAsset a : existing) {
					if (a.getStatus() == RelayPromoAssetStatus.RUNNING) {
						a.delete();
						promoAssetRepository.save(a);
					}
				}
				if (regenerate) {
					for (RelayPromoAsset a : existing) {
						if (a.getStatus() == RelayPromoAssetStatus.DONE
								|| a.getStatus() == RelayPromoAssetStatus.SCHEDULED) {
							a.delete();
							promoAssetRepository.save(a);
						}
					}
				}
				int saved = 0;
				for (RenderedPin item : rendered) {
					RelayPromoAsset asset = new RelayPromoAsset();
					asset.setProduct(product);
					asset.setAssetType(RelayPromoAssetType.IMAGE);
					asset.setStatus(RelayPromoAssetStatus.DONE);
					asset.setTitle(PinDraftBuilder.clampTitle(item.draft().title(), 95));
					asset.setCaption(item.draft().caption());
					asset.setProviderStatus("completed");
					asset.setSourceMediaJson("{\"pinIndex\":" + item.pinIndex()
							+ ",\"style\":\"" + item.draft().style().name()
							+ "\",\"sectionTitle\":\"" + escapeJson(item.draft().sectionTitle()) + "\"}");
					asset.setUrl(item.storageKey());
					promoAssetRepository.save(asset);
					saved++;
				}
				RelayThreadMessage msg = new RelayThreadMessage();
				msg.setProduct(product);
				msg.setWho(RelayThreadWho.RELAY);
				msg.setText(saved + " Pinterest pin graphics generated from your product pages.");
				threadMessageRepository.save(msg);
				return saved;
			});
			productSseHub.publish(productId, "promote", java.util.Map.of(
					"pinsReady", String.valueOf(created), "status", "pins_done"), false);
			RelayTrace.step("promote-pins done product={} count={}", productId, created);
			return created;
		} catch (Exception ex) {
			if (shuttingDown) {
				log.info("Pin graphics interrupted by shutdown product={}", productId);
				return 0;
			}
			log.error("Pin graphics generation failed product={}: {}", productId, ex.getMessage(), ex);
			removeMarkers(productId);
			transactionTemplate.executeWithoutResult(status -> productRepository.findById(productId).ifPresent(p -> {
				RelayThreadMessage msg = new RelayThreadMessage();
				msg.setProduct(p);
				msg.setWho(RelayThreadWho.RELAY);
				msg.setText("Pin graphics generation failed: " + (ex.getMessage() != null ? ex.getMessage() : "unexpected error"));
				threadMessageRepository.save(msg);
			}));
			return 0;
		} finally {
			runningProducts.remove(productId);
			inFlightProducts.remove(productId);
			AuditUserContext.clear();
		}
	}

	public void failPins(Long productId) {
		transactionTemplate.executeWithoutResult(status -> {
			for (RelayPromoAsset a : promoAssetRepository
					.findByProductIdAndAssetTypeOrderByIdAsc(productId, RelayPromoAssetType.IMAGE)) {
				if (a.getStatus() == RelayPromoAssetStatus.RUNNING) {
					a.delete();
					promoAssetRepository.save(a);
				}
			}
		});
		transactionTemplate.executeWithoutResult(status -> productRepository.findById(productId).ifPresent(p -> {
			RelayThreadMessage msg = new RelayThreadMessage();
			msg.setProduct(p);
			msg.setWho(RelayThreadWho.RELAY);
			msg.setText("Pin graphics generation failed: The server restarted while pin graphics were being made. Try again.");
			threadMessageRepository.save(msg);
		}));
		productSseHub.publish(productId, "promote", java.util.Map.of(
				"pinsReady", "0", "status", "pins_failed"), false);
	}

	private void removeMarkers(Long productId) {
		transactionTemplate.executeWithoutResult(status -> {
			for (RelayPromoAsset a : promoAssetRepository
					.findByProductIdAndAssetTypeOrderByIdAsc(productId, RelayPromoAssetType.IMAGE)) {
				if (a.getStatus() == RelayPromoAssetStatus.RUNNING) {
					a.delete();
					promoAssetRepository.save(a);
				}
			}
		});
	}

	private BufferedImage pageFor(Draft draft, PinContext ctx) {
		if (draft.style() == Style.PAGE && draft.pageIndex() >= 0
				&& ctx.pages() != null && draft.pageIndex() < ctx.pages().size()) {
			return ctx.pages().get(draft.pageIndex()).page();
		}
		if (draft.style() == Style.COVER && ctx.pages() != null && !ctx.pages().isEmpty()) {
			return ctx.pages().get(0).page();
		}
		return null;
	}

	private BufferedImage coverFor(Draft draft, PinContext ctx) {
		if (draft.style() != Style.COVER || ctx.covers() == null || ctx.covers().isEmpty()) {
			return null;
		}
		if (draft.coverIndex() >= 0 && draft.coverIndex() < ctx.covers().size()) {
			return ctx.covers().get(draft.coverIndex());
		}
		return ctx.covers().get(0);
	}

	private PinContext loadContext(Long productId) {
		RawContext raw = transactionTemplate.execute(status -> {
			RelayProduct product = productRepository.findById(productId).orElse(null);
			if (product == null) {
				return null;
			}
			List<RelayPromoAsset> existing = promoAssetRepository
					.findByProductIdAndAssetTypeOrderByIdAsc(productId, RelayPromoAssetType.IMAGE);
			boolean hasDone = existing.stream().anyMatch(a -> a.getStatus() == RelayPromoAssetStatus.DONE
					|| a.getStatus() == RelayPromoAssetStatus.SCHEDULED);
			RelayBrand brand = brandRepository.findByProductId(productId).orElse(null);
			String title = (brand != null && brand.getTitle() != null && !brand.getTitle().isBlank())
					? brand.getTitle().trim()
					: (product.getName() != null && !product.getName().isBlank() ? product.getName().trim() : "Digital Guide");
			List<RelaySection> sections = sectionRepository.findByProductIdOrderBySortOrderAscIdAsc(productId);
			List<RelayProductFile> files = productFileRepository.findByProductIdOrderByIdAsc(productId);
			String coverHeadline = null;
			if (product.getChosenPocket() != null && product.getChosenPocket().getHeadline() != null
					&& !product.getChosenPocket().getHeadline().isBlank()) {
				coverHeadline = product.getChosenPocket().getHeadline().trim();
			}
			return new RawContext(hasDone, title, sections != null ? sections : List.of(), brand, files, coverHeadline);
		});
		if (raw == null) {
			return null;
		}
		BrandPalette palette = resolvePalette(raw.brand());
		List<ExtractedPage> pages = loadPages(raw.files(), raw.sections());
		List<BufferedImage> covers = loadCovers(raw.brand());
		return new PinContext(raw.hasDone(), raw.title(), raw.sections(), palette, pages, covers, raw.coverHeadline());
	}

	private BrandPalette resolvePalette(RelayBrand brand) {
		if (brand != null && brand.getPaletteJson() != null && !brand.getPaletteJson().isBlank()) {
			try {
				BrandPalette parsed = objectMapper.readValue(brand.getPaletteJson(), BrandPalette.class);
				if (parsed != null && parsed.cols() != null && parsed.cols().size() >= 5) {
					return parsed;
				}
			} catch (Exception ex) {
				log.warn("Pin palette parse failed: {}", ex.getMessage());
			}
		}
		return BrandingLlmService.housePalette(brand != null ? brand.getPaletteIndex() : null);
	}

	private List<ExtractedPage> loadPages(List<RelayProductFile> files, List<RelaySection> sections) {
		try {
			String key = ProductPdfPageExtractor.findLatestLetterPdfKey(files);
			if (key == null) {
				return List.of();
			}
			Path path = fileStorageService.resolvePath(key);
			if (!Files.exists(path)) {
				log.warn("Pin PDF missing key={}", key);
				return List.of();
			}
			List<String> titles = sections.stream().map(RelaySection::getTitle)
					.filter(t -> t != null && !t.isBlank()).toList();
			return ProductPdfPageExtractor.extractPages(path, titles, ProductPdfPageExtractor.DEFAULT_MAX_PAGES);
		} catch (Exception ex) {
			log.warn("Pin PDF pages failed: {}", ex.getMessage(), ex);
			return List.of();
		}
	}

	private List<BufferedImage> loadCovers(RelayBrand brand) {
		if (brand == null || brand.getCoverImageKeysJson() == null || brand.getCoverImageKeysJson().isBlank()) {
			return List.of();
		}
		try {
			Object parsed = objectMapper.readValue(brand.getCoverImageKeysJson(), Object.class);
			Iterable<?> values = parsed instanceof java.util.Map<?, ?> map ? map.values()
					: parsed instanceof List<?> list ? list : List.of();
			List<BufferedImage> covers = new ArrayList<>();
			for (Object v : values) {
				if (!(v instanceof String key) || !key.startsWith("products/")) {
					continue;
				}
				try {
					Path p = fileStorageService.resolvePath(key);
					if (Files.exists(p)) {
						BufferedImage img = ImageIO.read(p.toFile());
						if (img != null) {
							covers.add(img);
						}
					}
				} catch (Exception ex) {
					log.warn("Pin cover read failed key={}: {}", key, ex.getMessage());
				}
			}
			return covers;
		} catch (Exception ex) {
			log.warn("Pin cover keys parse failed: {}", ex.getMessage());
			return List.of();
		}
	}

	private static String escapeJson(String raw) {
		return raw == null ? "" : raw.replace("\\", "\\\\").replace("\"", "\\\"");
	}

	private record PinContext(boolean hasDone, String productTitle, List<RelaySection> sections,
			BrandPalette palette, List<ExtractedPage> pages, List<BufferedImage> covers, String coverHeadline) {
	}

	private record RawContext(boolean hasDone, String title, List<RelaySection> sections,
			RelayBrand brand, List<RelayProductFile> files, String coverHeadline) {
	}

	private record RenderedPin(int pinIndex, Draft draft, String storageKey) {
	}
}
