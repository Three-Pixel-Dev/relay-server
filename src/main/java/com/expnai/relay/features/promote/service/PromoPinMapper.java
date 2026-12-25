package com.expnai.relay.features.promote.service;

import java.util.Comparator;
import java.util.List;
import java.util.Locale;

import com.expnai.relay.domain.entity.RelayPromoAsset;
import com.expnai.relay.domain.enums.RelayPromoAssetStatus;
import com.expnai.relay.domain.enums.RelayPromoAssetType;
import com.expnai.relay.features.product.dto.response.RelayProductResponse.PromoPinDto;

/**
 * Shared pin DTO mapping and legacy UTM caption stripping used by Promote, Product reader, and
 * Pinterest scheduling.
 */
public final class PromoPinMapper {

	private PromoPinMapper() {
	}

	/** Removes legacy utm query/hashtag junk from pin captions and normalizes whitespace. */
	public static String stripOldUtm(String caption) {
		if (caption == null) {
			return "";
		}
		return caption
				.replaceAll("(?i)\\s*#?utm_source=[^\\s]+", "")
				.replaceAll("(?i)\\s*#?utm_medium=[^\\s]+", "")
				.replaceAll("(?i)\\s*#utm[^\\s]*", "")
				.replaceAll("\\s+", " ")
				.trim();
	}

	/** True when an IMAGE asset is DONE or SCHEDULED with an id and non-blank storage url. */
	public static boolean isReadyPin(RelayPromoAsset asset) {
		if (asset == null || asset.getId() == null) {
			return false;
		}
		if (asset.getAssetType() != null && asset.getAssetType() != RelayPromoAssetType.IMAGE) {
			return false;
		}
		if (asset.getStatus() != RelayPromoAssetStatus.DONE
				&& asset.getStatus() != RelayPromoAssetStatus.SCHEDULED) {
			return false;
		}
		return asset.getUrl() != null && !asset.getUrl().isBlank();
	}

	public static PromoPinDto toDto(Long productId, RelayPromoAsset asset) {
		String rawCaption = asset.getCaption();
		return new PromoPinDto(
				String.valueOf(asset.getId()),
				asset.getTitle() != null ? asset.getTitle() : "Pin graphic",
				"/api/products/" + productId + "/promote/pins/" + asset.getId(),
				rawCaption == null ? null : stripOldUtm(rawCaption),
				statusCode(asset.getStatus()));
	}

	public static List<PromoPinDto> toReadyDtos(Long productId, List<RelayPromoAsset> assets) {
		if (assets == null || assets.isEmpty()) {
			return List.of();
		}
		return assets.stream()
				.filter(PromoPinMapper::isReadyPin)
				.sorted(Comparator.comparingLong(RelayPromoAsset::getId))
				.map(asset -> toDto(productId, asset))
				.toList();
	}

	private static String statusCode(RelayPromoAssetStatus status) {
		if (status == null) {
			return "todo";
		}
		if (status == RelayPromoAssetStatus.GATE || status == RelayPromoAssetStatus.REVIEW) {
			return "review";
		}
		return status.getCode().toLowerCase(Locale.ROOT);
	}
}
