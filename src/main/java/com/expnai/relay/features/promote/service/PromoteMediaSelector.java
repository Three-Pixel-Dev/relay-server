package com.expnai.relay.features.promote.service;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import com.expnai.relay.common.exception.BusinessRuleException;
import com.expnai.relay.domain.entity.RelayBrand;
import com.expnai.relay.domain.entity.RelayProduct;
import com.expnai.relay.domain.entity.RelaySection;
import com.expnai.relay.domain.repository.RelayBrandRepository;
import com.expnai.relay.domain.repository.RelayProductRepository;
import com.expnai.relay.domain.repository.RelaySectionRepository;
import com.expnai.relay.features.ai.BrandingLlmService;
import com.expnai.relay.features.ai.BrandingLlmService.BrandPalette;
import com.expnai.relay.features.product.storage.FileStorageService;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

import lombok.RequiredArgsConstructor;

/**
 * Selects real product media (selected cover image + up to 3 representative interior pages)
 * to ground Higgsfield promo video generation, emits short-lived (10-minute) signed public URLs
 * for provider fetch, and persists non-sensitive traceability metadata per promo asset.
 */
@Service
@RequiredArgsConstructor
public class PromoteMediaSelector {

	public static final int TARGET_INTERIOR_PAGES = 3;
	public static final String SIGNED_MEDIA_PATH_PREFIX = "/api/public/promote/media/";

	private final RelayProductRepository productRepository;
	private final RelayBrandRepository brandRepository;
	private final RelaySectionRepository sectionRepository;
	private final FileStorageService fileStorageService;
	private final PromoteMediaTokenService mediaTokenService;
	private final ObjectMapper objectMapper;

	@Value("${relay.public-api-url:}")
	private String publicApiUrl;

	public record PageMedia(
			Long sectionId,
			String title,
			String excerpt,
			String graphicStorageKey,
			String ownerPagePath,
			String graphicPublicUrl
	) {
	}

	public record CoverMedia(
			int variantIndex,
			String storageKey,
			String ownerPath
	) {
	}

	public record GroundedMedia(
			String productTitle,
			String productTopic,
			String coverStorageKey,
			String ownerCoverPath,
			String coverPublicUrl,
			List<PageMedia> pages,
			String summary,
			String sourceMediaJson,
			List<CoverMedia> covers,
			BrandPalette brandPalette,
			List<String> sectionTitles
	) {
		public GroundedMedia(
				String productTitle,
				String productTopic,
				String coverStorageKey,
				String ownerCoverPath,
				String coverPublicUrl,
				List<PageMedia> pages,
				String summary,
				String sourceMediaJson) {
			this(
					productTitle,
					productTopic,
					coverStorageKey,
					ownerCoverPath,
					coverPublicUrl,
					pages,
					summary,
					sourceMediaJson,
					coverStorageKey != null && !coverStorageKey.isBlank()
							? List.of(new CoverMedia(0, coverStorageKey, ownerCoverPath))
							: List.of(),
					null,
					null);
		}

		public GroundedMedia(
				String productTitle,
				String productTopic,
				String coverStorageKey,
				String ownerCoverPath,
				String coverPublicUrl,
				List<PageMedia> pages,
				String summary,
				String sourceMediaJson,
				List<CoverMedia> covers) {
			this(
					productTitle,
					productTopic,
					coverStorageKey,
					ownerCoverPath,
					coverPublicUrl,
					pages,
					summary,
					sourceMediaJson,
					covers,
					null,
					null);
		}

		public List<String> pagePublicUrls() {
			List<String> urls = new ArrayList<>();
			if (pages != null) {
				for (PageMedia page : pages) {
					if (page.graphicPublicUrl() != null && !page.graphicPublicUrl().isBlank()) {
						urls.add(page.graphicPublicUrl());
					}
				}
			}
			return List.copyOf(urls);
		}
	}

	/** Owner-authenticated route for a cover image (matches {@code RelayProductController#getCoverImage}). */
	public static String ownerCoverPath(Long productId, int variantIndex) {
		return "/api/products/" + productId + "/brand/covers/" + variantIndex;
	}

	/** Owner-authenticated route for an interior page graphic (matches {@code RelayProductController#getPageGraphic}). */
	public static String ownerPagePath(Long productId, Long sectionId) {
		return "/api/products/" + productId + "/brand/pages/" + sectionId;
	}

	/**
	 * Resolves and validates the product's cover + up to 3 representative interior pages,
	 * emitting short-lived signed public HTTPS URLs for Higgsfield fetch.
	 * Throws {@link BusinessRuleException} if required source media or {@code relay.public-api-url} is missing.
	 */
	public GroundedMedia selectForProduct(Long productId) {
		return selectForProduct(productId, TARGET_INTERIOR_PAGES);
	}

	/**
	 * Overload allowing callers to request a different number of interior pages
	 * (e.g. flip-through renderer uses 8 for longer videos).
	 */
	public GroundedMedia selectForProduct(Long productId, int maxInteriorPages) {
		RelayProduct product = productRepository.findById(productId)
				.orElseThrow(() -> new BusinessRuleException("Product not found for promo media grounding."));
		String baseHttpsUrl = requireHttpsPublicApiUrl();

		RelayBrand brand = brandRepository.findByProductId(productId).orElse(null);
		List<RelaySection> sections = sectionRepository.findByProductIdOrderBySortOrderAscIdAsc(productId);

		String productTitle = (brand != null && brand.getTitle() != null && !brand.getTitle().isBlank())
				? brand.getTitle().trim()
				: (product.getName() != null && !product.getName().isBlank()
						? product.getName().trim()
						: "Digital product");
		String topic = (product.getInput() != null && !product.getInput().isBlank())
				? product.getInput().trim()
				: productTitle;
		if (topic.length() > 280) {
			topic = topic.substring(0, 280) + "…";
		}

		ResolvedCovers resolvedCovers = resolveReadableCovers(productId, brand, baseHttpsUrl);
		if (resolvedCovers == null) {
			throw new BusinessRuleException(
					"A readable product cover image is required before generating grounded promo videos. "
							+ "Generate or select a cover in Build -> Brand first.");
		}
		CoverSelection cover = resolvedCovers.chosen();

		Map<String, String> pageGraphics = parsePageGraphics(brand);
		List<RelaySection> usableSections = sections == null
				? List.of()
				: sections.stream()
						.filter(s -> s != null && ((s.getTitle() != null && !s.getTitle().isBlank())
								|| (s.getText() != null && !s.getText().isBlank())))
						.toList();

		if (usableSections.isEmpty()) {
			throw new BusinessRuleException(
					"At least one finished product section/page is required to ground promo videos. "
							+ "Complete the manuscript in Build first.");
		}

		List<RelaySection> picked = pickRepresentativeSections(usableSections, maxInteriorPages);
		List<PageMedia> pages = new ArrayList<>();
		for (RelaySection section : picked) {
			Long sectionId = section.getId();
			String key = sectionId != null ? pageGraphics.get(String.valueOf(sectionId)) : null;
			boolean readableGraphic = key != null && isReadable(key);
			String ownerPath = (readableGraphic && sectionId != null) ? ownerPagePath(productId, sectionId) : null;
			String signedPublicUrl = (readableGraphic && sectionId != null)
					? baseHttpsUrl + SIGNED_MEDIA_PATH_PREFIX + mediaTokenService.signPageToken(productId, sectionId)
					: null;
			pages.add(new PageMedia(
					sectionId,
					cleanText(section.getTitle(), 80),
					cleanExcerpt(section.getText(), 160),
					readableGraphic ? key : null,
					ownerPath,
					signedPublicUrl));
		}

		String summary = "cover + " + pages.size() + (pages.size() == 1 ? " page" : " pages");
		String json = serializeSourceMedia(cover, pages, summary);
		BrandPalette brandPalette = resolveBrandPalette(brand);
		List<String> allSectionTitles = usableSections.stream()
				.map(RelaySection::getTitle)
				.filter(t -> t != null && !t.isBlank())
				.map(t -> t.replaceAll("\\s+", " ").trim())
				.toList();

		return new GroundedMedia(
				productTitle,
				topic,
				cover.storageKey(),
				cover.ownerPath(),
				cover.signedPublicUrl(),
				List.copyOf(pages),
				summary,
				json,
				resolvedCovers.allReadable(),
				brandPalette,
				allSectionTitles);
	}

	/**
	 * Builds a safe, grounded Higgsfield prompt (9:16, ~20s, no third-party branding/watermarks)
	 * referencing the product cover and selected representative interior pages.
	 */
	public static String buildGroundedPrompt(GroundedMedia media, String clipTitle) {
		String safeClip = (clipTitle != null && !clipTitle.isBlank()) ? clipTitle.trim() : "Product flip-through";
		StringBuilder pageList = new StringBuilder();
		if (media.pages() != null) {
			int idx = 1;
			for (PageMedia page : media.pages()) {
				pageList.append("\nPage ").append(idx).append(": \"").append(page.title()).append("\"");
				if (page.excerpt() != null && !page.excerpt().isBlank()) {
					pageList.append(" — ").append(page.excerpt());
				}
				idx++;
			}
		}
		return """
				Vertical 9:16 short-form promo video, 20 seconds, captions on.
				Product title on cover: "%s".
				Clip focus: "%s".
				Grounded product showcase (%s): open on the product cover, then flip cleanly through these interior pages:%s
				Visual style: modern editorial digital-product flip-through, soft motion, readable text overlays, clean typography.
				Strict constraints: no watermarks, no third-party logos or brand marks, no invented statistics or income claims.
				Topic context: %s.
				""".formatted(
				media.productTitle(),
				safeClip,
				media.summary(),
				pageList,
				media.productTopic()).trim();
	}

	private record CoverSelection(int variantIndex, String storageKey, String ownerPath, String signedPublicUrl) {
	}

	private record ResolvedCovers(CoverSelection chosen, List<CoverMedia> allReadable) {
	}

	private ResolvedCovers resolveReadableCovers(Long productId, RelayBrand brand, String baseHttpsUrl) {
		if (brand == null || brand.getCoverImageKeysJson() == null || brand.getCoverImageKeysJson().isBlank()) {
			return null;
		}
		try {
			List<String> keys = objectMapper.readValue(
					brand.getCoverImageKeysJson(), new TypeReference<List<String>>() {
					});
			if (keys == null || keys.isEmpty()) {
				return null;
			}
			List<CoverMedia> readable = new ArrayList<>();
			for (int i = 0; i < keys.size(); i++) {
				if (isReadable(keys.get(i))) {
					readable.add(new CoverMedia(i, keys.get(i), ownerCoverPath(productId, i)));
				}
			}
			if (readable.isEmpty()) {
				return null;
			}
			int preferred = brand.getCoverVariant() != null ? brand.getCoverVariant() : 0;
			CoverMedia chosenMedia = readable.get(0);
			for (CoverMedia candidate : readable) {
				if (candidate.variantIndex() == preferred) {
					chosenMedia = candidate;
					break;
				}
			}
			CoverSelection chosen = new CoverSelection(
					chosenMedia.variantIndex(),
					chosenMedia.storageKey(),
					chosenMedia.ownerPath(),
					baseHttpsUrl + SIGNED_MEDIA_PATH_PREFIX
							+ mediaTokenService.signCoverToken(productId, chosenMedia.variantIndex()));
			return new ResolvedCovers(chosen, List.copyOf(readable));
		}
		catch (Exception ignored) {
		}
		return null;
	}

	private String requireHttpsPublicApiUrl() {
		String trimmed = publicApiUrl == null ? "" : publicApiUrl.trim();
		if (!trimmed.startsWith("https://")) {
			throw new BusinessRuleException(
					"RELAY_PUBLIC_API_URL must be configured with an HTTPS base URL so Higgsfield can fetch grounded product media.");
		}
		return trimmed.endsWith("/") ? trimmed.substring(0, trimmed.length() - 1) : trimmed;
	}

	private BrandPalette resolveBrandPalette(RelayBrand brand) {
		if (brand != null && brand.getPaletteJson() != null && !brand.getPaletteJson().isBlank()) {
			try {
				BrandPalette parsed = objectMapper.readValue(brand.getPaletteJson(), BrandPalette.class);
				if (parsed != null && parsed.cols() != null && parsed.cols().size() >= 5) {
					return parsed;
				}
			}
			catch (Exception ignored) {
			}
		}
		Integer paletteIndex = brand != null ? brand.getPaletteIndex() : null;
		return BrandingLlmService.housePalette(paletteIndex);
	}

	private Map<String, String> parsePageGraphics(RelayBrand brand) {
		if (brand == null || brand.getPageGraphicsJson() == null || brand.getPageGraphicsJson().isBlank()) {
			return Map.of();
		}
		try {
			Map<String, String> map = objectMapper.readValue(
					brand.getPageGraphicsJson(), new TypeReference<Map<String, String>>() {
					});
			return map != null ? map : Map.of();
		}
		catch (Exception ignored) {
			return Map.of();
		}
	}

	public static List<RelaySection> pickRepresentativeSections(List<RelaySection> sections, int count) {
		if (sections.size() <= count) {
			return sections;
		}
		if (count <= 3) {
			List<RelaySection> picked = new ArrayList<>(count);
			int lastIdx = sections.size() - 1;
			int midIdx = lastIdx / 2;
			picked.add(sections.get(0));
			if (count >= 2) {
				picked.add(sections.get(midIdx));
			}
			if (count >= 3) {
				int thirdIdx = lastIdx > midIdx ? lastIdx : Math.min(2, lastIdx);
				picked.add(sections.get(thirdIdx));
			}
			return picked;
		}
		// count > 3: evenly spaced indices including first and last, deduped in order.
		List<Integer> indices = new ArrayList<>(count);
		int size = sections.size();
		for (int i = 0; i < count; i++) {
			int idx = (int) Math.round((double) i * (size - 1) / (count - 1));
			if (indices.isEmpty() || indices.get(indices.size() - 1) != idx) {
				indices.add(idx);
			}
		}
		List<RelaySection> picked = new ArrayList<>(indices.size());
		for (int idx : indices) {
			picked.add(sections.get(idx));
		}
		return picked;
	}

	private boolean isReadable(String storageKey) {
		if (storageKey == null || storageKey.isBlank() || fileStorageService == null) {
			return false;
		}
		try {
			Path path = fileStorageService.resolvePath(storageKey);
			return path != null && Files.exists(path) && Files.isRegularFile(path) && Files.size(path) > 0;
		}
		catch (Exception ex) {
			return false;
		}
	}

	private String serializeSourceMedia(CoverSelection cover, List<PageMedia> pages, String summary) {
		try {
			// Persist only non-sensitive metadata and owner paths (never store signed tokens in DB).
			Map<String, Object> payload = new LinkedHashMap<>();
			payload.put("summary", summary);
			payload.put("coverVariant", cover.variantIndex());
			payload.put("coverKey", cover.storageKey());
			payload.put("ownerCoverPath", cover.ownerPath());
			List<Map<String, Object>> pageEntries = new ArrayList<>();
			for (PageMedia page : pages) {
				Map<String, Object> item = new LinkedHashMap<>();
				if (page.sectionId() != null) {
					item.put("sectionId", page.sectionId());
				}
				item.put("title", page.title());
				if (page.graphicStorageKey() != null) {
					item.put("graphicKey", page.graphicStorageKey());
				}
				if (page.ownerPagePath() != null) {
					item.put("ownerPagePath", page.ownerPagePath());
				}
				pageEntries.add(item);
			}
			payload.put("pages", pageEntries);
			return objectMapper.writeValueAsString(payload);
		}
		catch (Exception ex) {
			return "{\"summary\":\"" + summary + "\"}";
		}
	}

	private static String cleanText(String raw, int max) {
		if (raw == null || raw.isBlank()) {
			return "Interior page";
		}
		String clean = raw.replaceAll("\\s+", " ").trim();
		return clean.length() <= max ? clean : clean.substring(0, max - 1).trim() + "…";
	}

	private static String cleanExcerpt(String raw, int max) {
		if (raw == null || raw.isBlank()) {
			return "";
		}
		String clean = raw.replaceAll("(?m)^#{1,6}\\s+", "")
				.replaceAll("[*_`~>]", "")
				.replaceAll("\\s+", " ")
				.trim();
		return clean.length() <= max ? clean : clean.substring(0, max - 1).trim() + "…";
	}
}
