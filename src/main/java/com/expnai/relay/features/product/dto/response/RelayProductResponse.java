package com.expnai.relay.features.product.dto.response;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.annotation.JsonInclude;

@JsonInclude(JsonInclude.Include.ALWAYS)
public record RelayProductResponse(
		String id,
		String name,
		String input,
		String mode,
		boolean forElse,
		String client,
		String authorName,
		String partnerId,
		List<SourceItemDto> sources,
		SourceProfileDto profile,
		InstagramCoverageDto instagramCoverage,
		List<Object> orders,
		List<PocketDto> pockets,
		PocketDto pocket,
		MarketResearchCoverageDto marketCoverage,
		String type,
		Map<String, TypePriceSuggestionDto> typePriceSuggestions,
		List<SectionDto> structure,
		int words,
		Integer pageCount,
		Integer pageCountA4,
		BrandDto brand,
		List<ProductFileDto> files,
		String stage,
		int cur,
		List<ProductStepDto> steps,
		List<ThreadMessageDto> thread,
		PublishStateDto publish,
		Map<String, ChannelStateDto> distribute,
		PromoteStateDto promote,
		MetricsDto metrics,
		BigDecimal spend,
		BigDecimal remainingEstimate,
		boolean pricingAvailable,
		String pricingMessage,
		String qualityWarning,
		LastErrorDto lastError,
		boolean cancelled,
		String created,
		String updated
) {
	public RelayProductResponse withCommerce(List<Object> newOrders, PublishStateDto newPublish, MetricsDto newMetrics) {
		return new RelayProductResponse(
				id, name, input, mode, forElse, client, authorName, partnerId, sources, profile, instagramCoverage,
				newOrders, pockets, pocket, marketCoverage, type, typePriceSuggestions, structure, words, pageCount, pageCountA4, brand, files, stage, cur, steps, thread,
				newPublish, distribute, promote, newMetrics, spend, remainingEstimate, pricingAvailable,
				pricingMessage, qualityWarning, lastError, cancelled, created, updated);
	}

	public RelayProductResponse withDistributePromote(
			Map<String, ChannelStateDto> newDistribute,
			PromoteStateDto newPromote,
			int leads,
			int visits) {
		MetricsDto base = metrics != null ? metrics : new MetricsDto(0, 0.0, 0, 0);
		MetricsDto merged = new MetricsDto(base.sales(), base.revenue(), leads, visits, base.netRevenue());
		return new RelayProductResponse(
				id, name, input, mode, forElse, client, authorName, partnerId, sources, profile, instagramCoverage,
				orders, pockets, pocket, marketCoverage, type, typePriceSuggestions, structure, words, pageCount, pageCountA4, brand, files, stage, cur, steps, thread,
				publish, newDistribute, newPromote, merged, spend, remainingEstimate, pricingAvailable,
				pricingMessage, qualityWarning, lastError, cancelled, created, updated);
	}

	public record LastErrorDto(String code, String message) {
	}

	public record MarketResearchCoverageDto(
			boolean etsy,
			boolean google,
			boolean trends,
			List<String> unavailable
	) {
	}

	public record OrderDto(String t, double amt, String via, Double net) {
		public OrderDto(String t, double amt, String via) {
			this(t, amt, via, null);
		}
	}
	@JsonInclude(JsonInclude.Include.NON_NULL)
	public record InstagramCoverageDto(
			String status,
			Integer postPageCaptionsRead,
			Integer knownPostPageCaptionsRead,
			int readySourcesCount,
			int knownSourcesCount,
			boolean multipleSources
	) {
	}

	@JsonInclude(JsonInclude.Include.NON_NULL)
	public record YoutubeMissingVideoDto(
			String videoId,
			String title,
			String reason
	) {
	}

	@JsonInclude(JsonInclude.Include.NON_NULL)
	public record YoutubeCoverageDto(
			boolean isChannel,
			int videosChecked,
			int videosWithText,
			int captionedVideos,
			int transcribedVideos,
			List<YoutubeMissingVideoDto> missingVideos,
			List<String> warnings
	) {
	}

	@JsonInclude(JsonInclude.Include.NON_NULL)
	public record SourceItemDto(
			String id,
			String kind,
			String name,
			String url,
			Long size,
			String status,
			String error,
			YoutubeCoverageDto youtubeCoverage
	) {
		public SourceItemDto(
				String id,
				String kind,
				String name,
				String url,
				Long size,
				String status,
				String error) {
			this(id, kind, name, url, size, status, error, null);
		}
	}

	public record SourceProfileDto(
			ReadCountsDto read,
			String niche,
			String transformation,
			List<ThemeDto> themes,
			String verdict,
			String audience,
			String voice,
			boolean viable
	) {
	}

	@JsonInclude(JsonInclude.Include.NON_NULL)
	public record ReadCountsDto(
			int videos,
			int docs,
			Integer posts,
			int passages,
			Integer videosChecked,
			Integer videosCaptioned,
			Integer videosTranscribed
	) {
		public ReadCountsDto(int videos, int docs, Integer posts, int passages) {
			this(videos, docs, posts, passages, null, null, null);
		}
	}

	@JsonInclude(JsonInclude.Include.NON_NULL)
	public record ThemeDto(
			String t,
			String d,
			String level,
			Integer hits
	) {
	}

	@JsonInclude(JsonInclude.Include.NON_NULL)
	public record PocketScoresDto(
			int pain,
			int worse,
			int power,
			int speed,
			String painWhy,
			String worseWhy,
			String powerWhy,
			String speedWhy
	) {
		public PocketScoresDto(int pain, int worse, int power, int speed) {
			this(pain, worse, power, speed, null, null, null, null);
		}
	}

	public record PocketDto(
			String id,
			String h,
			String ind,
			String niche,
			String know,
			String prob,
			PocketScoresDto scores,
			List<String> src,
			boolean rec,
			boolean grounded
	) {
	}

	@JsonInclude(JsonInclude.Include.NON_NULL)
	public record TypePriceSuggestionDto(
			String price,
			BigDecimal median,
			String pages,
			String rationale,
			String source,
			Integer sections,
			Boolean scaledDown,
			Boolean recommended
	) {
		public TypePriceSuggestionDto(
				String price,
				BigDecimal median,
				String pages,
				String rationale,
				String source) {
			this(price, median, pages, rationale, source, null, null, null);
		}

		public TypePriceSuggestionDto(
				String price,
				BigDecimal median,
				String pages,
				String rationale,
				String source,
				Integer sections,
				Boolean scaledDown) {
			this(price, median, pages, rationale, source, sections, scaledDown, null);
		}
	}

	public record SectionDto(
			String id,
			String title,
			String moment,
			int words,
			String text,
			String status,
			List<String> cites
	) {
	}

	public record BrandPaletteDto(
			String name,
			List<String> cols,
			String display,
			String body
	) {
	}

	public record BrandDto(
			String title,
			int palette,
			BrandPaletteDto paletteDetail,
			int cover,
			List<String> coverImageUrls,
			Map<String, String> pageGraphicUrls
	) {
	}

	public record ProductFileDto(
			String id,
			String fileType,
			int version,
			String downloadPath
	) {
	}

	public record ProductStepDto(
			String status,
			String note,
			List<String> progress,
			Boolean gatePassed,
			String qualityWarning
	) {
	}

	public record ThreadMessageDto(
			String who,
			String text,
			String t
	) {
	}

	public record PublishStateDto(
			List<String> platforms,
			Map<String, Object> listings,
			Map<String, String> live,
			Integer step,
			String status,
			String current
	) {
	}

	public record ChannelNumberDto(String label, String value) {
	}

	@JsonInclude(JsonInclude.Include.NON_NULL)
	public record ChannelStateDto(
			Boolean on,
			Boolean setting,
			Integer week,
			Integer clicks,
			String note,
			/** Public track URL for Marketplace SEO ({@code /api/go/{channelId}}); null for other channels. */
			String clickUrl,
			/** Marketplace search title A. */
			String titleA,
			/** Marketplace search title B. */
			String titleB,
			/** A, B, or done. */
			String titlePhase,
			/** When title A ends and Whop switches to title B. */
			String titleSwitchAt,
			/** When the title test ends. */
			String titleEndsAt,
			/** A or B once the test is over. */
			String titleWinner,
			/** What title A got while it was live; null until its half is over. */
			List<ChannelNumberDto> titleANums,
			/** What title B got while it was live; null until its half is over. */
			List<ChannelNumberDto> titleBNums,
			/** When the next weekly approval opens; null when it is open now. */
			String nextApproveAt,
			/** The card's numbers; null while the channel is off. */
			List<ChannelNumberDto> nums,
			Map<String, Object> extras
	) {
		public ChannelStateDto(Boolean on, Boolean setting, Integer week, Integer clicks) {
			this(on, setting, week, clicks, null, null, null, null, null, null, null, null, null, null, null, null, null);
		}

		public ChannelStateDto(Boolean on, Boolean setting, Integer week, Integer clicks, String note) {
			this(on, setting, week, clicks, note, null, null, null, null, null, null, null, null, null, null, null, null);
		}

		public ChannelStateDto(
				Boolean on,
				Boolean setting,
				Integer week,
				Integer clicks,
				String note,
				String clickUrl) {
			this(on, setting, week, clicks, note, clickUrl, null, null, null, null, null, null, null, null, null, null, null);
		}
	}

	@JsonInclude(JsonInclude.Include.ALWAYS)
	public record PromoPostDto(
			String platform,
			String status,
			String url,
			String error,
			String privacy
	) {
		public PromoPostDto(String platform, String status, String url, String error) {
			this(platform, status, url, error, null);
		}
	}

	public record PromoReachDto(
			boolean youtube,
			boolean tiktok
	) {
	}

	@JsonInclude(JsonInclude.Include.NON_NULL)
	public record PromoVideoDto(
			String id,
			String title,
			String dur,
			String status,
			String url,
			String caption,
			String scheduledFor,
			List<String> platforms,
			List<PromoPostDto> posts
	) {
		public PromoVideoDto(String title, String dur, String status) {
			this(null, title, dur, status, null, null, null, null, null);
		}

		public PromoVideoDto(String title, String dur, String status, String url) {
			this(null, title, dur, status, url, null, null, null, null);
		}
	}

	@JsonInclude(JsonInclude.Include.NON_NULL)
	public record PromoPinDto(
			String id,
			String title,
			String url,
			String caption,
			String status
	) {
	}

	@JsonInclude(JsonInclude.Include.NON_NULL)
	public record PromotePinsDto(
			int total,
			int ready,
			int running,
			String status,
			List<PromoPinDto> samples
	) {
	}

	@JsonInclude(JsonInclude.Include.NON_NULL)
	public record PromoteStateDto(
			List<PromoVideoDto> videos,
			String status,
			boolean scheduled,
			BigDecimal estimateUsd,
			BigDecimal nextSpendUsd,
			String groundingSummary,
			String lastError,
			PromotePinsDto pins,
			String engine,
			Boolean requiresHiggsfield,
			Integer total,
			PromoReachDto reach
	) {
		public PromoteStateDto(List<PromoVideoDto> videos, String status, boolean scheduled) {
			this(videos, status, scheduled, null, null, null, null, null, null, null, 10, null);
		}

		public PromoteStateDto(
				List<PromoVideoDto> videos,
				String status,
				boolean scheduled,
				BigDecimal estimateUsd,
				BigDecimal nextSpendUsd) {
			this(videos, status, scheduled, estimateUsd, nextSpendUsd, null, null, null, null, null, 10, null);
		}

		public PromoteStateDto(
				List<PromoVideoDto> videos,
				String status,
				boolean scheduled,
				BigDecimal estimateUsd,
				BigDecimal nextSpendUsd,
				String groundingSummary,
				String lastError,
				PromotePinsDto pins) {
			this(videos, status, scheduled, estimateUsd, nextSpendUsd, groundingSummary, lastError, pins, null, null, 10, null);
		}

		public PromoteStateDto(
				List<PromoVideoDto> videos,
				String status,
				boolean scheduled,
				BigDecimal estimateUsd,
				BigDecimal nextSpendUsd,
				String groundingSummary,
				String lastError,
				PromotePinsDto pins,
				String engine,
				Boolean requiresHiggsfield) {
			this(videos, status, scheduled, estimateUsd, nextSpendUsd, groundingSummary, lastError, pins, engine, requiresHiggsfield, 10, null);
		}

		public PromoteStateDto(
				List<PromoVideoDto> videos,
				String status,
				boolean scheduled,
				BigDecimal estimateUsd,
				BigDecimal nextSpendUsd,
				String groundingSummary,
				String lastError,
				PromotePinsDto pins,
				String engine,
				Boolean requiresHiggsfield,
				Integer total) {
			this(videos, status, scheduled, estimateUsd, nextSpendUsd, groundingSummary, lastError, pins, engine, requiresHiggsfield, total, null);
		}
	}

	public record MetricsDto(
			int sales,
			double revenue,
			int leads,
			int visits,
			/** Sum of Whop {@code amount_after_fees}. Null when any sale is missing that payout. */
			Double netRevenue
	) {
		public MetricsDto(int sales, double revenue, int leads, int visits) {
			this(sales, revenue, leads, visits, null);
		}
	}
}

