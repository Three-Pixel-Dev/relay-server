package com.expnai.relay.features.product.ingest;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * Persisted per-source YouTube caption and audio-transcription coverage summary.
 * Count invariant: each discovered video is counted at most once, so
 * {@code videosWithText == captionedVideos + transcribedVideos <= videosChecked}.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record YoutubeSourceCoverage(
		boolean isChannel,
		int videosChecked,
		int videosWithText,
		int captionedVideos,
		int transcribedVideos,
		List<MissingVideo> missingVideos,
		List<String> warnings
) {
	public static final String ORIGIN_YOUTUBE_CAPTIONS = "YOUTUBE_CAPTIONS";
	public static final String ORIGIN_AUDIO_TRANSCRIPT = "AUDIO_TRANSCRIPT";
	public static final String ORIGIN_DOCUMENT = "DOCUMENT";
	public static final String ORIGIN_WEB = "WEB";
	public static final String ORIGIN_INSTAGRAM = "INSTAGRAM";

	public YoutubeSourceCoverage {
		missingVideos = missingVideos != null ? List.copyOf(missingVideos) : List.of();
		warnings = warnings != null ? List.copyOf(warnings) : List.of();
	}

	@JsonIgnoreProperties(ignoreUnknown = true)
	public record MissingVideo(
			String videoId,
			String title,
			String reason
	) {
	}
}
