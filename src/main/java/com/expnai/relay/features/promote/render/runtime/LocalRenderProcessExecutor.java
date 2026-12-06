package com.expnai.relay.features.promote.render.runtime;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;

/**
 * Executes a bounded local render subprocess (e.g. FFmpeg) with strict timeout and stderr capture.
 */
public interface LocalRenderProcessExecutor {

	record ProcessResult(int exitCode, String stderr) {
		public boolean succeeded() {
			return exitCode == 0;
		}
	}

	ProcessResult execute(List<String> command, Path workingDir, Duration timeout);
}
