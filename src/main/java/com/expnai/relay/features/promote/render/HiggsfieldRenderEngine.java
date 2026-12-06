package com.expnai.relay.features.promote.render;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.util.function.Consumer;

import org.springframework.stereotype.Component;

import com.expnai.relay.common.exception.BusinessRuleException;
import com.expnai.relay.features.promote.higgsfield.HiggsfieldClient;
import com.expnai.relay.features.promote.higgsfield.HiggsfieldClient.Credentials;
import com.expnai.relay.features.promote.higgsfield.HiggsfieldClient.StatusResult;
import com.expnai.relay.features.promote.higgsfield.HiggsfieldClient.SubmitResult;
import com.expnai.relay.features.promote.higgsfield.RelayHiggsfieldCredentialService;
import com.expnai.relay.features.promote.service.PromoteMediaSelector;

import lombok.RequiredArgsConstructor;

/**
 * Existing Higgsfield Wan 3.0 render engine implementation.
 */
@Component
@RequiredArgsConstructor
public class HiggsfieldRenderEngine implements PromoteRenderEngine {

	public static final String ENGINE_ID = "higgsfield";
	private static final Duration GENERATION_TIMEOUT = Duration.ofMinutes(12);

	private final RelayHiggsfieldCredentialService credentialService;
	private final HiggsfieldClient higgsfieldClient;

	@Override
	public String engineId() {
		return ENGINE_ID;
	}

	@Override
	public RenderResult render(RenderRequest request, Consumer<RenderProgress> onProgress) {
		Credentials credentials = credentialService.requireCredentials(request.userId());
		String prompt = PromoteMediaSelector.buildGroundedPrompt(request.media(), request.clipTitle());

		SubmitResult submit = higgsfieldClient.submitGroundedVideo(
				credentials,
				prompt,
				HiggsfieldClient.DEFAULT_DURATION_SECONDS,
				request.media().coverPublicUrl(),
				request.media().pagePublicUrls());

		if (onProgress != null) {
			onProgress.accept(new RenderProgress(submit.requestId(), "queued"));
		}

		StatusResult done = higgsfieldClient.waitForCompletion(
				credentials,
				submit.statusUrl(),
				GENERATION_TIMEOUT,
				providerStatus -> {
					if (onProgress != null) {
						onProgress.accept(new RenderProgress(submit.requestId(), providerStatus));
					}
				});

		if (!HiggsfieldClient.isPlayableHttpsUrl(done.videoUrl())) {
			throw new BusinessRuleException("Higgsfield completed without returning a playable HTTPS video URL.");
		}

		BigDecimal charge = HiggsfieldClient.USD_PER_SECOND_480P
				.multiply(BigDecimal.valueOf(HiggsfieldClient.DEFAULT_DURATION_SECONDS))
				.setScale(2, RoundingMode.HALF_UP);
		String note = request.firstVideoGate()
				? "First promo Short is ready for approval (grounded in " + request.media().summary() + ")."
				: "Promo Short ready: " + (request.clipTitle() != null ? request.clipTitle() : "video");

		return new RenderResult(ENGINE_ID, submit.requestId(), done.videoUrl().trim(), charge, note);
	}
}
