package com.expnai.relay.features.product.ingest;

import java.util.List;

import com.expnai.relay.domain.entity.RelaySource;
import com.expnai.relay.domain.enums.RelaySourceKind;
import com.expnai.relay.domain.enums.RelaySourceStatus;
import com.expnai.relay.features.product.dto.response.RelayProductResponse.InstagramCoverageDto;

/**
 * Aggregates persisted per-source Instagram post-page caption counts across READY Instagram sources.
 * Never invents counts for legacy sources ({@code instagramPostCaptionsCount == null}) and
 * explicitly distinguishes complete counts (including a known 0), partial mixtures, and unknown legacy state.
 */
public final class InstagramCoverageAggregator {

	public static final String STATUS_COMPLETE = "complete";
	public static final String STATUS_PARTIAL = "partial";
	public static final String STATUS_UNKNOWN = "unknown";

	private InstagramCoverageAggregator() {
	}

	public static InstagramCoverageDto aggregate(List<RelaySource> sources) {
		if (sources == null || sources.isEmpty()) {
			return null;
		}
		List<RelaySource> readyIg = sources.stream()
				.filter(s -> s != null
						&& s.getKind() == RelaySourceKind.INSTAGRAM
						&& s.getStatus() == RelaySourceStatus.READY)
				.toList();
		if (readyIg.isEmpty()) {
			return null;
		}

		int knownSources = 0;
		int knownSum = 0;
		for (RelaySource source : readyIg) {
			Integer count = source.getInstagramPostCaptionsCount();
			if (count != null) {
				knownSources++;
				knownSum += Math.max(0, count);
			}
		}

		int readyCount = readyIg.size();
		boolean multiple = readyCount > 1;
		if (knownSources == readyCount) {
			return new InstagramCoverageDto(STATUS_COMPLETE, knownSum, knownSum, readyCount, knownSources, multiple);
		}
		if (knownSources > 0) {
			return new InstagramCoverageDto(STATUS_PARTIAL, null, knownSum, readyCount, knownSources, multiple);
		}
		return new InstagramCoverageDto(STATUS_UNKNOWN, null, null, readyCount, 0, multiple);
	}

	/**
	 * Returns the complete post-page caption count when all READY Instagram sources have known counts,
	 * or {@code null} when coverage is partial, unknown, or no READY Instagram sources exist.
	 */
	public static Integer completePostPageCaptionsCount(List<RelaySource> sources) {
		InstagramCoverageDto agg = aggregate(sources);
		return (agg != null && STATUS_COMPLETE.equals(agg.status())) ? agg.postPageCaptionsRead() : null;
	}
}
