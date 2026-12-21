package com.expnai.relay.features.distribute.growth;

import java.util.List;

import org.springframework.stereotype.Component;

import com.expnai.relay.domain.entity.RelayBrand;
import com.expnai.relay.domain.entity.RelayChannel;
import com.expnai.relay.domain.entity.RelayProduct;
import com.expnai.relay.domain.entity.RelaySection;
import com.expnai.relay.domain.entity.RelayWhopProduct;
import com.expnai.relay.domain.repository.RelayBrandRepository;
import com.expnai.relay.domain.repository.RelayChannelRepository;
import com.expnai.relay.domain.repository.RelaySectionRepository;
import com.expnai.relay.domain.repository.RelayWhopProductRepository;

import lombok.RequiredArgsConstructor;

/** The parts of a product that public pages and emails may show. */
@Component
@RequiredArgsConstructor
public class DistributeProductReader {

	private final RelayBrandRepository brands;
	private final RelaySectionRepository sections;
	private final RelayWhopProductRepository whopProducts;
	private final RelayChannelRepository channels;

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
