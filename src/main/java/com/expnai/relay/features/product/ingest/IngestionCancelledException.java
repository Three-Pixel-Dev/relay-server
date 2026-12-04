package com.expnai.relay.features.product.ingest;

/**
 * Internal control-flow exception raised when a user cancels/pauses a product
 * mid-ingestion (e.g. during a multi-video YouTube channel transcription run).
 */
public class IngestionCancelledException extends RuntimeException {

	public IngestionCancelledException() {
		super("Source ingestion cancelled");
	}
}
