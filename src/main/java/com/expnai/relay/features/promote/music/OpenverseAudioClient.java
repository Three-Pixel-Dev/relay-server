package com.expnai.relay.features.promote.music;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

/**
 * Abstraction over the Openverse audio API for testability without network access.
 */
public interface OpenverseAudioClient {

	record AudioResult(
			String id,
			String title,
			String creator,
			String license,
			String licenseVersion,
			String source,
			long durationMs,
			String filetype,
			String url,
			String foreignLandingUrl,
			List<String> tags,
			String category) {
	}

	record SearchResponse(List<AudioResult> results, int resultCount) {
	}

	SearchResponse search(String query, int page) throws IOException;

	void download(String url, Path target) throws IOException;
}