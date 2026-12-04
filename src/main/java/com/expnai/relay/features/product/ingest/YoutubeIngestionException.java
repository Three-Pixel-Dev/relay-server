package com.expnai.relay.features.product.ingest;

/**
 * Thrown when a YouTube source yields zero usable captions or audio transcripts.
 * Carries the structured coverage report so the worker can persist exact counts and missing videos.
 */
public class YoutubeIngestionException extends IllegalArgumentException {

	private final YoutubeSourceCoverage coverage;

	public YoutubeIngestionException(String message, YoutubeSourceCoverage coverage) {
		super(message);
		this.coverage = coverage;
	}

	public YoutubeSourceCoverage getCoverage() {
		return coverage;
	}
}
