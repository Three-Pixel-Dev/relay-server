package com.expnai.relay.features.whop.dto.response;

import java.math.BigDecimal;
import java.util.List;

public record RelayWhopDraftResponse(
		String title,
		String headline,
		String description,
		BigDecimal price,
		String currency,
		BigDecimal affiliatePercent,
		boolean hasSavedDraft,
		boolean isLive,
		String checkoutUrl,
		String externalProductId,
		Boolean affiliateVerified,
		boolean incompleteSetup,
		String lastPublishError,
		List<String> sections,
		String sampleTitle,
		String sampleExcerpt,
		String sampleNote,
		String coverImageUrl,
		boolean hasCoverImage,
		String whopDescriptionPreview,
		int whopDescriptionLimit,
		int whopDescriptionMaxIntroLength,
		boolean buyerOAuthConfigured,
		String nativeDeliveryBlockedReason
) {
}
