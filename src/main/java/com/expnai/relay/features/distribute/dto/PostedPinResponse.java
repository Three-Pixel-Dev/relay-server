package com.expnai.relay.features.distribute.dto;

import java.time.Instant;

/** A pin RelayGuy already posted to Pinterest for a product. */
public record PostedPinResponse(
		/** The Pinterest pin id. */
		String id,
		/** The title the pin was posted with, or the product title when none was kept. */
		String title,
		/** The public Pinterest page for the pin. */
		String url,
		/** When the pin job finished; null when the job has no timestamp. */
		Instant postedAt) {
}
