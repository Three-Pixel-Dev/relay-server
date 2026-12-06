package com.expnai.relay.features.promote.render.runtime;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;

import org.springframework.stereotype.Component;

import com.expnai.relay.common.exception.BusinessRuleException;

@Component
public class DefaultLocalRenderProcessExecutor implements LocalRenderProcessExecutor {

	@Override
	public ProcessResult execute(List<String> command, Path workingDir, Duration timeout) {
		ProcessBuilder pb = new ProcessBuilder(command);
		if (workingDir != null) {
			pb.directory(workingDir.toFile());
		}
		pb.redirectErrorStream(true);
		try {
			Process process = pb.start();
			boolean finished = process.waitFor(Math.max(5L, timeout.toSeconds()), TimeUnit.SECONDS);
			if (!finished) {
				process.destroyForcibly();
				throw new BusinessRuleException(
						"Local cinematic render timed out after " + timeout.toSeconds() + "s.");
			}
			String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
			if (output.length() > 600) {
				output = output.substring(output.length() - 600);
			}
			return new ProcessResult(process.exitValue(), output.trim());
		}
		catch (BusinessRuleException ex) {
			throw ex;
		}
		catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			throw new BusinessRuleException("Local cinematic render was interrupted.");
		}
		catch (IOException ex) {
			throw new BusinessRuleException(
					"Local cinematic render binary could not be started (" + command.get(0) + "): " + ex.getMessage());
		}
	}
}
