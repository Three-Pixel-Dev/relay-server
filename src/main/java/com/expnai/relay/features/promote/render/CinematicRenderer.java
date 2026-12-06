package com.expnai.relay.features.promote.render;

import com.expnai.relay.features.promote.render.CinematicScenePlanner.StoryboardPlan;

/**
 * In-process renderer contract for cinematic promo Shorts inside {@code relay-server}.
 */
public interface CinematicRenderer {

	record RenderOutput(String jobId, String videoUrl) {
	}

	RenderOutput renderComposition(
			Long productId,
			Long assetId,
			String productTitle,
			String clipTitle,
			StoryboardPlan storyboard,
			String voiceStatus);
}
