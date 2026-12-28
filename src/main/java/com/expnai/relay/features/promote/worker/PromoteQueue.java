package com.expnai.relay.features.promote.worker;

import org.springframework.stereotype.Service;

import lombok.RequiredArgsConstructor;

/**
 * Queue entry point for promo renders. Lives in its own bean so the {@code @Async}
 * methods on the workers are invoked through the Spring proxy (a self-call would
 * bypass it and run on the calling thread).
 */
@Service
@RequiredArgsConstructor
public class PromoteQueue {

	private final PromoteVideoWorker videoWorker;
	private final PromotePinWorker pinWorker;

	public void queueVideo(Long productId, Long userId, Long assetId, boolean firstVideoGate) {
		if (!videoWorker.tryMarkInFlight(assetId)) {
			return;
		}
		try {
			videoWorker.generateAsync(productId, userId, assetId, firstVideoGate);
		}
		catch (RuntimeException ex) {
			videoWorker.unmarkInFlight(assetId);
			throw ex;
		}
	}

	public void queuePins(Long productId, Long userId, boolean regenerate) {
		if (!pinWorker.tryMarkInFlight(productId)) {
			return;
		}
		try {
			pinWorker.generatePinsAsync(productId, userId, regenerate);
		}
		catch (RuntimeException ex) {
			pinWorker.unmarkInFlight(productId);
			throw ex;
		}
	}
}
