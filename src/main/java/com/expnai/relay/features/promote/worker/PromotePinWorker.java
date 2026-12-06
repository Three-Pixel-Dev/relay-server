package com.expnai.relay.features.promote.worker;

import java.awt.Color;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import javax.imageio.ImageIO;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import com.expnai.relay.common.logging.RelayTrace;
import com.expnai.relay.common.persistence.AuditUserContext;
import com.expnai.relay.domain.entity.RelayBrand;
import com.expnai.relay.domain.entity.RelayProduct;
import com.expnai.relay.domain.entity.RelayPromoAsset;
import com.expnai.relay.domain.entity.RelaySection;
import com.expnai.relay.domain.entity.RelayThreadMessage;
import com.expnai.relay.domain.enums.RelayPromoAssetStatus;
import com.expnai.relay.domain.enums.RelayPromoAssetType;
import com.expnai.relay.domain.enums.RelayThreadWho;
import com.expnai.relay.domain.repository.RelayBrandRepository;
import com.expnai.relay.domain.repository.RelayProductRepository;
import com.expnai.relay.domain.repository.RelayPromoAssetRepository;
import com.expnai.relay.domain.repository.RelaySectionRepository;
import com.expnai.relay.domain.repository.RelayThreadMessageRepository;
import com.expnai.relay.features.product.sse.ProductSseHub;
import com.expnai.relay.features.product.storage.FileStorageService;

import lombok.RequiredArgsConstructor;

/**
 * Generates vertical 2:3 Pinterest pin graphics (1000x1500 PNG) grounded in real product sections
 * and persists them as {@link RelayPromoAssetType#IMAGE} promo assets.
 */
@Service
@RequiredArgsConstructor
public class PromotePinWorker {

	public static final int TARGET_PIN_COUNT = 40;
	private static final Logger log = LoggerFactory.getLogger(PromotePinWorker.class);
	private static final List<String> PIN_ANGLES = List.of(
			"Inside the guide",
			"Quick takeaway",
			"Step-by-step checklist",
			"What to do first",
			"Common mistake to avoid",
			"Save for later",
			"Actionable framework",
			"Page highlight");
	private static final Color[] BACKGROUNDS = {
			new Color(0xF7, 0xF4, 0xEE),
			new Color(0xEE, 0xF3, 0xF0),
			new Color(0xF3, 0xF1, 0xF7),
			new Color(0xFA, 0xF2, 0xEC)
	};
	private static final Color[] ACCENTS = {
			new Color(0x1E, 0x29, 0x3B),
			new Color(0x1B, 0x43, 0x32),
			new Color(0x3B, 0x28, 0x52),
			new Color(0x7C, 0x2D, 0x12)
	};

	private final RelayProductRepository productRepository;
	private final RelayBrandRepository brandRepository;
	private final RelaySectionRepository sectionRepository;
	private final RelayPromoAssetRepository promoAssetRepository;
	private final RelayThreadMessageRepository threadMessageRepository;
	private final FileStorageService fileStorageService;
	private final ProductSseHub productSseHub;
	private final TransactionTemplate transactionTemplate;
	private final Set<Long> inFlightProducts = ConcurrentHashMap.newKeySet();

	/**
	 * Reserves an in-progress {@code RUNNING} IMAGE marker row inside the caller's locked product
	 * transaction so concurrent triggers (Pinterest turn-on + explicit generatePins) cannot enqueue
	 * duplicate workers. Returns true if this caller won the reservation and should enqueue the worker.
	 */
	public boolean reserveGenerationSlot(RelayProduct product) {
		List<RelayPromoAsset> existing = promoAssetRepository
				.findByProductIdAndAssetTypeOrderByIdAsc(product.getId(), RelayPromoAssetType.IMAGE);
		if (!existing.isEmpty()) {
			return false;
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
		generatePinsSync(productId, userId);
	}

	/** Synchronous entrypoint (also used in tests) — idempotent and concurrency-safe per product. */
	public int generatePinsSync(Long productId, Long userId) {
		if (productId == null || !inFlightProducts.add(productId)) {
			return 0;
		}
		AuditUserContext.setCurrentUserId(userId);
		RelayTrace.step("promote-pins start product={}", productId);
		try {
			PinContext ctx = loadContext(productId);
			if (ctx == null || ctx.alreadyGenerated()) {
				return 0;
			}
			List<PinDraft> drafts = buildPinDrafts(ctx.productTitle(), ctx.sections(), TARGET_PIN_COUNT);
			List<RenderedPin> rendered = new ArrayList<>(drafts.size());
			for (int i = 0; i < drafts.size(); i++) {
				PinDraft draft = drafts.get(i);
				byte[] png = renderPinPng(ctx.productTitle(), draft, i);
				if (png == null || png.length == 0) {
					continue;
				}
				String storageKey = fileStorageService.storeGraphicBytes(
						productId, "pin-" + (i + 1) + ".png", png);
				rendered.add(new RenderedPin(i + 1, draft, storageKey));
			}

			int created = transactionTemplate.execute(status -> {
				RelayProduct product = productRepository.findById(productId).orElse(null);
				if (product == null) {
					return 0;
				}
				List<RelayPromoAsset> existing = promoAssetRepository
						.findByProductIdAndAssetTypeOrderByIdAsc(productId, RelayPromoAssetType.IMAGE);
				boolean hasDone = existing.stream()
						.anyMatch(a -> a.getStatus() == RelayPromoAssetStatus.DONE
								|| a.getStatus() == RelayPromoAssetStatus.SCHEDULED);
				if (hasDone) {
					return 0;
				}
				for (RelayPromoAsset marker : existing) {
					if (marker.getStatus() == RelayPromoAssetStatus.RUNNING) {
						marker.delete();
						promoAssetRepository.save(marker);
					}
				}
				int saved = 0;
				for (RenderedPin item : rendered) {
					RelayPromoAsset asset = new RelayPromoAsset();
					asset.setProduct(product);
					asset.setAssetType(RelayPromoAssetType.IMAGE);
					asset.setStatus(RelayPromoAssetStatus.DONE);
					asset.setTitle(item.draft().title());
					asset.setCaption(item.draft().caption());
					asset.setProviderStatus("completed");
					asset.setSourceMediaJson("{\"pinIndex\":" + item.pinIndex() + ",\"sectionTitle\":\""
							+ escapeJson(item.draft().sectionTitle()) + "\"}");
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

			productSseHub.publish(productId, "promote", Map.of(
					"pinsReady", String.valueOf(created),
					"status", "pins_done"), false);
			RelayTrace.step("promote-pins done product={} count={}", productId, created);
			return created;
		}
		catch (Exception ex) {
			log.error("Pin graphics generation failed product={}: {}", productId, ex.getMessage(), ex);
			transactionTemplate.executeWithoutResult(status -> {
				List<RelayPromoAsset> existing = promoAssetRepository
						.findByProductIdAndAssetTypeOrderByIdAsc(productId, RelayPromoAssetType.IMAGE);
				for (RelayPromoAsset marker : existing) {
					if (marker.getStatus() == RelayPromoAssetStatus.RUNNING) {
						marker.delete();
						promoAssetRepository.save(marker);
					}
				}
				productRepository.findById(productId).ifPresent(p -> {
					RelayThreadMessage msg = new RelayThreadMessage();
					msg.setProduct(p);
					msg.setWho(RelayThreadWho.RELAY);
					msg.setText("Pin graphics generation failed: "
							+ (ex.getMessage() != null ? ex.getMessage() : "unexpected error"));
					threadMessageRepository.save(msg);
				});
			});
			return 0;
		}
		finally {
			inFlightProducts.remove(productId);
			AuditUserContext.clear();
		}
	}

	private PinContext loadContext(Long productId) {
		return transactionTemplate.execute(status -> {
			RelayProduct product = productRepository.findById(productId).orElse(null);
			if (product == null) {
				return null;
			}
			List<RelayPromoAsset> existing = promoAssetRepository
					.findByProductIdAndAssetTypeOrderByIdAsc(productId, RelayPromoAssetType.IMAGE);
			boolean alreadyDone = existing.stream()
					.anyMatch(a -> a.getStatus() == RelayPromoAssetStatus.DONE
							|| a.getStatus() == RelayPromoAssetStatus.SCHEDULED);
			if (alreadyDone) {
				return new PinContext(true, "", List.of());
			}
			RelayBrand brand = brandRepository.findByProductId(productId).orElse(null);
			String title = (brand != null && brand.getTitle() != null && !brand.getTitle().isBlank())
					? brand.getTitle().trim()
					: (product.getName() != null && !product.getName().isBlank()
							? product.getName().trim()
							: "Digital Guide");
			List<RelaySection> sections = sectionRepository.findByProductIdOrderBySortOrderAscIdAsc(productId);
			return new PinContext(false, title, sections != null ? sections : List.of());
		});
	}

	static List<PinDraft> buildPinDrafts(String productTitle, List<RelaySection> sections, int count) {
		List<SectionSnippet> snippets = new ArrayList<>();
		if (sections != null) {
			for (RelaySection s : sections) {
				if (s == null) {
					continue;
				}
				String t = s.getTitle() != null ? s.getTitle().replaceAll("\\s+", " ").trim() : "";
				String body = cleanExcerpt(s.getText(), 180);
				if (!t.isEmpty() || !body.isEmpty()) {
					snippets.add(new SectionSnippet(t.isEmpty() ? productTitle : t, body));
				}
			}
		}
		if (snippets.isEmpty()) {
			snippets.add(new SectionSnippet(productTitle, "Practical step-by-step guide ready to download."));
		}

		List<PinDraft> drafts = new ArrayList<>(count);
		for (int i = 0; i < count; i++) {
			SectionSnippet snippet = snippets.get(i % snippets.size());
			String angle = PIN_ANGLES.get((i / Math.max(1, snippets.size())) % PIN_ANGLES.size());
			String pinTitle = clamp(angle + ": " + snippet.title(), 95);
			String caption = clamp(snippet.title() + " — from " + productTitle
					+ (snippet.excerpt().isBlank() ? "" : ". " + snippet.excerpt()), 360)
					+ " #utm_source=relay&utm_medium=pinterest";
			drafts.add(new PinDraft(pinTitle, angle, snippet.title(), snippet.excerpt(), caption));
		}
		return drafts;
	}

	public static byte[] renderPinPng(String productTitle, PinDraft draft, int variantIndex) {
		int width = 1000;
		int height = 1500;
		BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
		Graphics2D g = image.createGraphics();
		try {
			g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
			g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);

			Color bg = BACKGROUNDS[variantIndex % BACKGROUNDS.length];
			Color accent = ACCENTS[variantIndex % ACCENTS.length];
			g.setColor(bg);
			g.fillRect(0, 0, width, height);

			g.setColor(Color.WHITE);
			g.fillRoundRect(70, 90, width - 140, height - 180, 36, 36);
			g.setColor(accent);
			g.fillRoundRect(70, 90, width - 140, 18, 12, 12);

			int x = 130;
			int maxWidth = width - 260;
			int y = 210;

			g.setColor(accent);
			g.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 28));
			g.drawString(draft.angle().toUpperCase(), x, y);
			y += 74;

			g.setColor(new Color(0x18, 0x18, 0x1B));
			g.setFont(new Font(Font.SERIF, Font.BOLD, 56));
			y = drawWrapped(g, clamp(draft.sectionTitle(), 90), x, y, maxWidth, 70, 4);
			y += 40;

			if (!draft.excerpt().isBlank()) {
				g.setColor(new Color(0x3F, 0x3F, 0x46));
				g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 32));
				drawWrapped(g, draft.excerpt(), x, y, maxWidth, 48, 8);
			}

			g.setColor(new Color(0xE4, 0xE4, 0xE7));
			g.fillRect(x, height - 250, maxWidth, 2);

			g.setColor(accent);
			g.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 28));
			drawWrapped(g, clamp(productTitle, 64), x, height - 190, maxWidth, 38, 2);
		}
		finally {
			g.dispose();
		}

		try (ByteArrayOutputStream baos = new ByteArrayOutputStream()) {
			ImageIO.write(image, "png", baos);
			return baos.toByteArray();
		}
		catch (IOException ex) {
			return null;
		}
	}

	private static int drawWrapped(
			Graphics2D g, String text, int x, int startY, int maxWidth, int lineHeight, int maxLines) {
		if (text == null || text.isBlank()) {
			return startY;
		}
		FontMetrics fm = g.getFontMetrics();
		String[] words = text.split("\\s+");
		StringBuilder line = new StringBuilder();
		int y = startY;
		int lines = 0;
		for (String word : words) {
			String candidate = line.isEmpty() ? word : line + " " + word;
			if (fm.stringWidth(candidate) <= maxWidth) {
				line = new StringBuilder(candidate);
			}
			else {
				if (lines + 1 >= maxLines) {
					String out = line.toString();
					g.drawString(out.endsWith("…") ? out : out + "…", x, y);
					return y + lineHeight;
				}
				g.drawString(line.toString(), x, y);
				y += lineHeight;
				lines++;
				line = new StringBuilder(word);
			}
		}
		if (!line.isEmpty() && lines < maxLines) {
			g.drawString(line.toString(), x, y);
			y += lineHeight;
		}
		return y;
	}

	private static String cleanExcerpt(String raw, int max) {
		if (raw == null || raw.isBlank()) {
			return "";
		}
		String clean = raw.replaceAll("(?m)^#{1,6}\\s+", "")
				.replaceAll("[*_`~>]", "")
				.replaceAll("\\s+", " ")
				.trim();
		return clamp(clean, max);
	}

	private static String clamp(String raw, int max) {
		if (raw == null) {
			return "";
		}
		String trimmed = raw.trim();
		return trimmed.length() <= max ? trimmed : trimmed.substring(0, Math.max(1, max - 1)).trim() + "…";
	}

	private static String escapeJson(String raw) {
		return raw == null ? "" : raw.replace("\\", "\\\\").replace("\"", "\\\"");
	}

	private record PinContext(boolean alreadyGenerated, String productTitle, List<RelaySection> sections) {
	}

	private record RenderedPin(int pinIndex, PinDraft draft, String storageKey) {
	}

	private record SectionSnippet(String title, String excerpt) {
	}

	public record PinDraft(String title, String angle, String sectionTitle, String excerpt, String caption) {
	}
}
