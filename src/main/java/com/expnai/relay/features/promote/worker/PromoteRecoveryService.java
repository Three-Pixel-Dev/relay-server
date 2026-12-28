package com.expnai.relay.features.promote.worker;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import com.expnai.relay.domain.entity.RelayPromoAsset;
import com.expnai.relay.domain.enums.RelayPromoAssetStatus;
import com.expnai.relay.domain.enums.RelayPromoAssetType;
import com.expnai.relay.domain.repository.RelayPromoAssetRepository;
import com.expnai.relay.features.promote.render.PromoteRenderEngineSelector;

import lombok.RequiredArgsConstructor;

/** Re-queues promo work left RUNNING by a restart; the in-memory sets are empty after a restart. */
@Service
@RequiredArgsConstructor
public class PromoteRecoveryService {

	private static final Logger log = LoggerFactory.getLogger(PromoteRecoveryService.class);
	private static final int MAX_ATTEMPTS = 3;
	private static final Duration FRESH = Duration.ofMinutes(1);

	private final RelayPromoAssetRepository promoAssetRepository;
	private final PromoteVideoWorker videoWorker;
	private final PromotePinWorker pinWorker;
	private final PromoteRenderEngineSelector renderEngineSelector;
	private final TransactionTemplate transactionTemplate;
	private final PromoteQueue promoteQueue;

	@EventListener(ApplicationReadyEvent.class)
	public void onApplicationReady() {
		try {
			recover(true);
		}
		catch (RuntimeException ex) {
			log.warn("Promo startup recovery failed: {}", ex.getMessage(), ex);
		}
	}

	/** Periodic run: skips rows updated less than a minute ago (afterCommit may not have queued them yet). */
	public void recover() {
		recover(false);
	}

	public void recover(boolean startup) {
		List<Long> videos = recoverVideos(startup);
		List<Long> pins = recoverPins(startup);
		if (!videos.isEmpty() || !pins.isEmpty()) {
			log.info("Promo recovery queued {} video(s) {} and {} pin product(s) {}", videos.size(), videos,
					pins.size(), pins);
		}
	}

	private List<Long> recoverVideos(boolean startup) {
		List<RelayPromoAsset> running = promoAssetRepository
				.findRunningByTypeOrderByIdAsc(RelayPromoAssetType.VIDEO, RelayPromoAssetStatus.RUNNING);
		List<Long> queued = new ArrayList<>();
		for (RelayPromoAsset asset : running) {
			try {
				if (asset.getId() == null || videoWorker.isInFlight(asset.getId())) {
					continue;
				}
				if (!startup && asset.getUpdatedAt() != null
						&& asset.getUpdatedAt().isAfter(Instant.now().minus(FRESH))) {
					continue;
				}
				Loaded loaded = transactionTemplate.execute(status -> {
					RelayPromoAsset fresh = promoAssetRepository.findById(asset.getId()).orElse(null);
					if (fresh == null
							|| fresh.getStatus() != RelayPromoAssetStatus.RUNNING
							|| fresh.getProduct() == null
							|| fresh.getProduct().getId() == null) {
						return null;
					}
					return new Loaded(
							fresh.getProduct().getId(),
							resolveUserId(fresh),
							fresh.getProviderRequestId(),
							fresh.getRenderAttempts());
				});
				if (loaded == null || loaded.userId() == null) {
					continue;
				}
				boolean gate = videoWorker.isFirstVideoGate(loaded.productId(), asset.getId());
				String engineId = renderEngineSelector != null ? renderEngineSelector.engineIdFor(gate) : null;
				if (!PromoteVideoWorker.isLocalEngine(engineId)
						&& loaded.providerRequestId() != null
						&& !loaded.providerRequestId().isBlank()) {
					videoWorker.failAsset(loaded.productId(), asset.getId(),
							"The server restarted while this video was being made. Try again.");
					continue;
				}
				promoteQueue.queueVideo(loaded.productId(), loaded.userId(), asset.getId(), gate);
				queued.add(asset.getId());
			}
			catch (RuntimeException ex) {
				log.warn("Promo recovery failed for video {}: {}", asset.getId(), ex.getMessage());
			}
		}
		return queued;
	}

	private List<Long> recoverPins(boolean startup) {
		List<RelayPromoAsset> markers = promoAssetRepository
				.findRunningByTypeOrderByIdAsc(RelayPromoAssetType.IMAGE, RelayPromoAssetStatus.RUNNING);
		List<Long> queued = new ArrayList<>();
		for (RelayPromoAsset marker : markers) {
			try {
				if (marker.getId() == null
						|| marker.getProduct() == null
						|| marker.getProduct().getId() == null
						|| pinWorker.isInFlight(marker.getProduct().getId())) {
					continue;
				}
				if (!startup && marker.getUpdatedAt() != null
						&& marker.getUpdatedAt().isAfter(Instant.now().minus(FRESH))) {
					continue;
				}
				Loaded loaded = transactionTemplate.execute(status -> {
					RelayPromoAsset fresh = promoAssetRepository.findById(marker.getId()).orElse(null);
					if (fresh == null
							|| fresh.getStatus() != RelayPromoAssetStatus.RUNNING
							|| fresh.getProduct() == null
							|| fresh.getProduct().getId() == null) {
						return null;
					}
					return new Loaded(
							fresh.getProduct().getId(),
							resolveUserId(fresh),
							fresh.getProviderRequestId(),
							fresh.getRenderAttempts());
				});
				if (loaded == null || loaded.userId() == null) {
					continue;
				}
				int attempts = loaded.renderAttempts() != null ? loaded.renderAttempts() : 0;
				if (attempts >= MAX_ATTEMPTS) {
					pinWorker.failPins(loaded.productId());
					continue;
				}
				List<RelayPromoAsset> existing = transactionTemplate.execute(status -> promoAssetRepository
						.findByProductIdAndAssetTypeOrderByIdAsc(loaded.productId(), RelayPromoAssetType.IMAGE));
				boolean hasDone = existing != null && existing.stream()
						.anyMatch(a -> a.getStatus() == RelayPromoAssetStatus.DONE
								|| a.getStatus() == RelayPromoAssetStatus.SCHEDULED);
				promoteQueue.queuePins(loaded.productId(), loaded.userId(), hasDone);
				queued.add(loaded.productId());
			}
			catch (RuntimeException ex) {
				log.warn("Promo recovery failed for pins {}: {}", marker.getId(), ex.getMessage());
			}
		}
		return queued;
	}

	private static Long resolveUserId(RelayPromoAsset asset) {
		if (asset.getCreatedBy() != null) {
			return asset.getCreatedBy();
		}
		if (asset.getProduct() == null) {
			return null;
		}
		if (asset.getProduct().getCreatedBy() != null) {
			return asset.getProduct().getCreatedBy();
		}
		return asset.getProduct().getUser() != null ? asset.getProduct().getUser().getId() : null;
	}

	private record Loaded(Long productId, Long userId, String providerRequestId, Integer renderAttempts) {
	}
}
