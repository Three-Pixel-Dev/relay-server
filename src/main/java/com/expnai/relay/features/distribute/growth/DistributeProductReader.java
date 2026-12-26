package com.expnai.relay.features.distribute.growth;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;

import org.springframework.stereotype.Component;

import com.expnai.relay.common.exception.BusinessRuleException;
import com.expnai.relay.domain.entity.RelayBrand;
import com.expnai.relay.domain.entity.RelayChannel;
import com.expnai.relay.domain.entity.RelayProduct;
import com.expnai.relay.domain.entity.RelaySection;
import com.expnai.relay.domain.entity.RelayWhopProduct;
import com.expnai.relay.domain.repository.RelayBrandRepository;
import com.expnai.relay.domain.repository.RelayChannelRepository;
import com.expnai.relay.domain.repository.RelaySectionRepository;
import com.expnai.relay.domain.repository.RelayWhopProductRepository;
import com.expnai.relay.features.product.storage.FileStorageService;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

import lombok.RequiredArgsConstructor;

/** The parts of a product that public pages and emails may show. */
@Component
@RequiredArgsConstructor
public class DistributeProductReader {

	private final RelayBrandRepository brands;
	private final RelaySectionRepository sections;
	private final RelayWhopProductRepository whopProducts;
	private final RelayChannelRepository channels;
	private final FileStorageService storage;
	private final ObjectMapper json;

	public String title(RelayProduct product) {
		return brands.findByProductId(product.getId())
				.map(RelayBrand::getTitle)
				.filter(t -> t != null && !t.isBlank())
				.orElse(product.getName() != null && !product.getName().isBlank() ? product.getName() : "Product");
	}

	public String author(RelayProduct product) {
		String name = product.getUser() != null ? product.getUser().getName() : null;
		return name != null && !name.isBlank() ? name : "The author";
	}

	public String checkoutUrl(Long productId) {
		return whopProducts.findByProductId(productId)
				.map(RelayWhopProduct::getCheckoutUrl)
				.filter(u -> u != null && !u.isBlank())
				.orElse(null);
	}

	/** The cover the seller picked, or the first one on disk; null when there is none. */
	public Path cover(Long productId) {
		RelayBrand brand = brands.findByProductId(productId).orElse(null);
		if (brand == null || brand.getCoverImageKeysJson() == null || brand.getCoverImageKeysJson().isBlank()) {
			return null;
		}
		List<String> keys;
		try {
			keys = json.readValue(brand.getCoverImageKeysJson(), new TypeReference<List<String>>() {
			});
		}
		catch (Exception ex) {
			return null;
		}
		if (keys == null) {
			return null;
		}
		int picked = brand.getCoverVariant() != null ? brand.getCoverVariant() : 0;
		Path chosen = picked >= 0 && picked < keys.size() ? coverFile(keys.get(picked)) : null;
		return chosen != null
				? chosen
				: keys.stream().map(this::coverFile).filter(Objects::nonNull).findFirst().orElse(null);
	}

	private Path coverFile(String key) {
		if (key == null || key.isBlank()) {
			return null;
		}
		try {
			Path path = storage.resolvePath(key);
			return Files.isRegularFile(path) ? path : null;
		}
		catch (BusinessRuleException ex) {
			return null;
		}
	}

	/** Sections that have written text, in reading order. */
	public List<RelaySection> writtenSections(Long productId) {
		return sections.findByProductIdOrderBySortOrderAscIdAsc(productId).stream()
				.filter(s -> s.getText() != null && !s.getText().isBlank())
				.toList();
	}

	public RelayChannel channel(Long productId, String type) {
		return channels.findByProductIdAndChannelTypeIgnoreCase(productId, type)
				.filter(RelayChannel::isEnabled)
				.orElse(null);
	}

	/** A product has a public page while at least one channel is on. */
	public boolean isPublic(Long productId) {
		return !channels.findByProductIdAndEnabledTrueOrderByIdAsc(productId).isEmpty();
	}

	/** Plain opening words of a section, without markdown marks. */
	public static String excerpt(String markdown, int max) {
		if (markdown == null) {
			return "";
		}
		String plain = markdown
				.replaceAll("(?m)^\\s{0,3}#{1,6}\\s+.*$", "")
				.replaceAll("!\\[[^\\]]*\\]\\([^)]*\\)", "")
				.replaceAll("\\[([^\\]]*)\\]\\([^)]*\\)", "$1")
				.replaceAll("[*_`>|]", "")
				.replaceAll("\\s+", " ")
				.trim();
		if (plain.length() <= max) {
			return plain;
		}
		int cut = plain.lastIndexOf(' ', max);
		return plain.substring(0, cut > 0 ? cut : max) + "…";
	}
}
