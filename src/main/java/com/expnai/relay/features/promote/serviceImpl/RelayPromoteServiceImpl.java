package com.expnai.relay.features.promote.serviceImpl;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import com.expnai.relay.common.exception.BusinessRuleException;
import com.expnai.relay.common.exception.InvalidSessionException;
import com.expnai.relay.common.exception.ResourceNotFoundException;
import com.expnai.relay.common.web.ApiResponse;
import com.expnai.relay.domain.entity.RelayAuditEvent;
import com.expnai.relay.domain.entity.RelayProduct;
import com.expnai.relay.domain.entity.RelayPromoAsset;
import com.expnai.relay.domain.entity.RelayUser;
import com.expnai.relay.domain.entity.RelayWhopProduct;
import com.expnai.relay.domain.enums.RelayProductStage;
import com.expnai.relay.domain.enums.RelayPromoAssetStatus;
import com.expnai.relay.domain.enums.RelayPromoAssetType;
import com.expnai.relay.domain.enums.RelayServiceStatus;
import com.expnai.relay.domain.repository.RelayAuditEventRepository;
import com.expnai.relay.domain.repository.RelayProductRepository;
import com.expnai.relay.domain.repository.RelayPromoAssetRepository;
import com.expnai.relay.domain.repository.RelayServiceConnectionRepository;
import com.expnai.relay.domain.repository.RelayUserRepository;
import com.expnai.relay.domain.repository.RelayWhopProductRepository;
import com.expnai.relay.features.auth.security.RelayUserPrincipal;
import com.expnai.relay.features.distribute.catalog.DistributeChannelDef;
import com.expnai.relay.features.product.dto.response.RelayProductResponse;
import com.expnai.relay.features.product.service.RelayDistributePromoteReader;
import com.expnai.relay.features.product.service.RelayProductService;
import com.expnai.relay.features.product.storage.FileStorageService;
import com.expnai.relay.features.promote.higgsfield.HiggsfieldClient;
import com.expnai.relay.features.promote.higgsfield.RelayHiggsfieldCredentialService;
import com.expnai.relay.features.promote.render.PromoteRenderEngineSelector;
import com.expnai.relay.features.promote.render.PromoteRenderProperties;
import com.expnai.relay.features.promote.service.PromoteMediaSelector;
import com.expnai.relay.features.promote.service.PromoteMediaSelector.GroundedMedia;
import com.expnai.relay.features.promote.service.RelayPromoteService;
import com.expnai.relay.features.promote.worker.PromotePinWorker;
import com.expnai.relay.features.promote.worker.PromoteVideoWorker;

import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
public class RelayPromoteServiceImpl implements RelayPromoteService {

	private static final int REQUIRED_SCHEDULE_VIDEOS = 10;
	private static final List<String> REACH_SERVICES = List.of("youtube", "tiktok", "instagram");
	private static final List<String> REST_TITLES = List.of(
			"The one decision first",
			"Set the distance",
			"Read the light",
			"Ask for space",
			"Leave early",
			"Recover the walk",
			"14-day plan",
			"Decision sheet",
			"Worksheet tour");

	private final RelayProductRepository productRepository;
	private final RelayUserRepository userRepository;
	private final RelayPromoAssetRepository promoAssetRepository;
	private final RelayServiceConnectionRepository connectionRepository;
	private final RelayWhopProductRepository whopProductRepository;
	private final RelayAuditEventRepository auditEventRepository;
	private final RelayProductService productService;
	private final RelayHiggsfieldCredentialService higgsfieldCredentialService;
	private final PromoteMediaSelector mediaSelector;
	private final PromoteVideoWorker promoteVideoWorker;
	private final PromotePinWorker promotePinWorker;
	private final FileStorageService fileStorageService;

	@Autowired(required = false)
	private PromoteRenderEngineSelector renderEngineSelector;

	@Autowired(required = false)
	private PromoteRenderProperties renderProperties;

	@Override
	@Transactional
	public ApiResponse<RelayProductResponse> start(Long productId) {
		RelayProduct product = requirePromoteUnlocked(productId);
		requireRenderEngineReady(product.getUser().getId(), true);

		List<RelayPromoAsset> existing = videos(productId);
		if (!existing.isEmpty()) {
			throw new BusinessRuleException(
					"Promo already started. Approve, regenerate, or schedule from the current videos.");
		}

		// Validate grounded media upfront so missing cover/pages fail explicitly before enqueuing.
		GroundedMedia media = mediaSelector.selectForProduct(productId);

		RelayUser user = requireCurrentUser();
		boolean freeEngine = renderEngineSelector != null && !renderEngineSelector.requiresHiggsfieldFor(true);
		String startDetail = freeEngine
				? "Start first promo video via free flip-through (" + media.summary() + ")"
				: "Start first promo video via Higgsfield (" + media.summary() + "; estimate $"
						+ RelayDistributePromoteReader.PROMOTE_FIRST_VIDEO_USD
						+ " of ~$"
						+ RelayDistributePromoteReader.PROMOTE_TOTAL_ESTIMATE_USD
						+ ")";
		recordAudit(user, product, "PROMOTE_START", startDetail);

		RelayPromoAsset first = newVideo(
				product, "3 things inside", "0:20", RelayPromoAssetStatus.RUNNING, media.sourceMediaJson());
		promoAssetRepository.save(first);

		Long uid = user.getId();
		Long pid = product.getId();
		Long assetId = first.getId();
		runAfterCommit(() -> promoteVideoWorker.generateAsync(pid, uid, assetId, true));

		return productService.getProduct(productId);
	}

	@Override
	@Transactional
	public ApiResponse<RelayProductResponse> approve(Long productId) {
		RelayProduct product = requirePromoteUnlocked(productId);
		List<RelayPromoAsset> existing = videos(productId);
		RelayPromoAsset first = requireGateVideo(existing);
		requireRenderEngineReady(product.getUser().getId(), false);
		GroundedMedia media = mediaSelector.selectForProduct(productId);

		RelayUser user = requireCurrentUser();
		boolean freeApprove = renderEngineSelector != null && !renderEngineSelector.requiresHiggsfieldFor(false);
		String approveDetail = freeApprove
				? "Approved first promo video; enqueue remaining 9 via free flip-through (" + media.summary() + ")"
				: "Approved first promo video; enqueue remaining 9 via Higgsfield (" + media.summary()
						+ "; estimate $" + RelayDistributePromoteReader.PROMOTE_REMAINING_USD + ")";
		recordAudit(user, product, "PROMOTE_APPROVE", approveDetail);

		first.setStatus(RelayPromoAssetStatus.DONE);
		promoAssetRepository.save(first);

		List<Long> restIds = new ArrayList<>();
		int i = 0;
		for (String title : REST_TITLES) {
			int seconds = 18 + (i % 10);
			RelayPromoAsset rest = newVideo(
					product,
					title,
					"0:" + String.format(Locale.ROOT, "%02d", seconds),
					RelayPromoAssetStatus.RUNNING,
					media.sourceMediaJson());
			promoAssetRepository.save(rest);
			restIds.add(rest.getId());
			i++;
		}

		Long uid = user.getId();
		Long pid = product.getId();
		runAfterCommit(() -> {
			for (Long assetId : restIds) {
				promoteVideoWorker.generateAsync(pid, uid, assetId, false);
			}
		});

		return productService.getProduct(productId);
	}

	@Override
	@Transactional
	public ApiResponse<RelayProductResponse> redo(Long productId) {
		RelayProduct product = requirePromoteUnlocked(productId);
		requireRenderEngineReady(product.getUser().getId(), true);
		List<RelayPromoAsset> existing = videos(productId);
		requireGateVideo(existing);
		GroundedMedia media = mediaSelector.selectForProduct(productId);

		RelayUser user = requireCurrentUser();
		boolean freeRedo = renderEngineSelector != null && !renderEngineSelector.requiresHiggsfieldFor(true);
		String redoDetail = freeRedo
				? "Regenerate first promo video via free flip-through (" + media.summary() + ")"
				: "Regenerate first promo video via Higgsfield (" + media.summary() + ")";
		recordAudit(user, product, "PROMOTE_REDO", redoDetail);

		for (RelayPromoAsset asset : existing) {
			asset.delete();
			promoAssetRepository.save(asset);
		}

		RelayPromoAsset first = newVideo(
				product, "3 things inside", "0:20", RelayPromoAssetStatus.RUNNING, media.sourceMediaJson());
		promoAssetRepository.save(first);

		Long uid = user.getId();
		Long pid = product.getId();
		Long assetId = first.getId();
		runAfterCommit(() -> promoteVideoWorker.generateAsync(pid, uid, assetId, true));

		return productService.getProduct(productId);
	}

	@Override
	@Transactional
	public ApiResponse<RelayProductResponse> retryFailed(Long productId) {
		RelayProduct product = requirePromoteUnlocked(productId);
		requireRenderEngineReady(product.getUser().getId(), false);
		List<RelayPromoAsset> existing = videos(productId);
		if (existing.isEmpty()) {
			throw new BusinessRuleException("Start and approve the first Short before retrying failed ones.");
		}
		boolean hasGate = existing.stream().anyMatch(a -> a.getStatus() == RelayPromoAssetStatus.GATE
				|| a.getStatus() == RelayPromoAssetStatus.REVIEW);
		if (hasGate) {
			throw new BusinessRuleException("Approve the first Short before retrying failed ones.");
		}
		boolean hasRunning = existing.stream().anyMatch(a -> a.getStatus() == RelayPromoAssetStatus.RUNNING);
		if (hasRunning) {
			throw new BusinessRuleException("Wait until the current Shorts finish rendering before retrying.");
		}

		int missing = REQUIRED_SCHEDULE_VIDEOS - existing.size();
		if (missing <= 0) {
			throw new BusinessRuleException("Nothing to retry — all 10 Shorts are there.");
		}

		GroundedMedia media = mediaSelector.selectForProduct(productId);
		RelayUser user = requireCurrentUser();
		recordAudit(user, product, "PROMOTE_RETRY_FAILED",
				"Retry " + missing + (missing == 1 ? " failed Short" : " failed Shorts")
						+ " (" + media.summary() + ")");

		Set<String> usedTitles = existing.stream()
				.map(RelayPromoAsset::getTitle)
				.filter(t -> t != null && !t.isBlank())
				.collect(Collectors.toSet());
		List<String> availableTitles = REST_TITLES.stream()
				.filter(t -> !usedTitles.contains(t))
				.toList();

		List<Long> retryIds = new ArrayList<>();
		for (int i = 0; i < missing; i++) {
			String title = i < availableTitles.size()
					? availableTitles.get(i)
					: "Short " + (existing.size() + i + 1);
			int seconds = 18 + ((existing.size() + i) % 10);
			RelayPromoAsset retry = newVideo(
					product,
					title,
					"0:" + String.format(Locale.ROOT, "%02d", seconds),
					RelayPromoAssetStatus.RUNNING,
					media.sourceMediaJson());
			promoAssetRepository.save(retry);
			retryIds.add(retry.getId());
		}

		Long uid = user.getId();
		Long pid = product.getId();
		runAfterCommit(() -> {
			for (Long assetId : retryIds) {
				promoteVideoWorker.generateAsync(pid, uid, assetId, false);
			}
		});

		return productService.getProduct(productId);
	}

	@Override
	@Transactional
	public ApiResponse<RelayProductResponse> schedule(Long productId) {
		RelayProduct product = requirePromoteUnlocked(productId);
		List<RelayPromoAsset> existing = videos(productId);
		if (existing.isEmpty()) {
			throw new BusinessRuleException("No finished Shorts to schedule yet.");
		}
		boolean anyScheduled = existing.stream().anyMatch(a -> a.getStatus() == RelayPromoAssetStatus.SCHEDULED);
		if (anyScheduled) {
			return productService.getProduct(productId);
		}
		boolean busy = existing.stream().anyMatch(a -> a.getStatus() == RelayPromoAssetStatus.RUNNING
				|| a.getStatus() == RelayPromoAssetStatus.GATE
				|| a.getStatus() == RelayPromoAssetStatus.REVIEW);
		if (busy) {
			throw new BusinessRuleException("Wait until generation finishes before scheduling.");
		}
		List<RelayPromoAsset> ready = existing.stream()
				.filter(a -> a.getStatus() == RelayPromoAssetStatus.DONE
						&& HiggsfieldClient.isPlayableHttpsUrl(a.getUrl()))
				.toList();
		if (ready.isEmpty()) {
			throw new BusinessRuleException("No finished Shorts to schedule yet.");
		}
		List<String> platforms = requireReachAccount(product.getUser().getId());

		RelayUser user = requireCurrentUser();
		int count = ready.size();
		recordAudit(user, product, "PROMOTE_SCHEDULE",
				"Schedule " + count + (count == 1 ? " Short" : " Shorts") + " one per day to "
						+ String.join(", ", platforms)
						+ " (nothing posts without this Schedule action)");

		Instant start = Instant.now().truncatedTo(ChronoUnit.DAYS);
		int day = 0;
		for (RelayPromoAsset asset : ready) {
			asset.setStatus(RelayPromoAssetStatus.SCHEDULED);
			asset.setScheduledFor(start.plus(day, ChronoUnit.DAYS));
			asset.setPostedAt(null);
			asset.setPostResultsJson(null);
			promoAssetRepository.save(asset);
			day++;
		}

		return productService.getProduct(productId);
	}

	@Override
	@Transactional
	public ApiResponse<RelayProductResponse> generatePins(Long productId) {
		RelayProduct product = requirePromoteUnlocked(productId);
		if (!promotePinWorker.reserveGenerationSlot(product)) {
			return productService.getProduct(productId);
		}
		RelayUser user = requireCurrentUser();
		recordAudit(user, product, "PROMOTE_PINS_GENERATE", "Generate Pinterest pin graphics from product pages");
		Long uid = user.getId();
		Long pid = product.getId();
		runAfterCommit(() -> promotePinWorker.generatePinsAsync(pid, uid));
		return productService.getProduct(productId);
	}

	@Override
	@Transactional(readOnly = true)
	public ResponseEntity<Resource> getPinImage(Long productId, Long assetId) {
		productRepository.findByIdAndUserId(productId, currentUserId())
				.orElseThrow(() -> new ResourceNotFoundException("Product not found"));
		RelayPromoAsset asset = promoAssetRepository.findById(assetId)
				.filter(a -> a.getProduct() != null && productId.equals(a.getProduct().getId()))
				.filter(a -> a.getAssetType() == RelayPromoAssetType.IMAGE)
				.orElseThrow(() -> new ResourceNotFoundException("Pin graphic not found"));
		if (asset.getUrl() == null || asset.getUrl().isBlank()) {
			throw new ResourceNotFoundException("Pin graphic file not found");
		}
		Path path = fileStorageService.resolvePath(asset.getUrl());
		if (!Files.exists(path) || !Files.isRegularFile(path)) {
			throw new ResourceNotFoundException("Pin graphic file not found");
		}
		return ResponseEntity.ok()
				.contentType(MediaType.IMAGE_PNG)
				.header(HttpHeaders.CACHE_CONTROL, "private, max-age=3600")
				.body(new FileSystemResource(path));
	}

	private void requireRenderEngineReady(Long userId, boolean firstVideoGate) {
		if (renderEngineSelector != null && !renderEngineSelector.requiresHiggsfieldFor(firstVideoGate)) {
			// Local engines (cinematic, flipthrough, gemini) run inside relay-server; no Higgsfield key needed.
			return;
		}
		requireHiggsfield(userId);
	}

	private void requireHiggsfield(Long userId) {
		if (DistributeChannelDef.isComingSoon("higgsfield")) {
			throw new BusinessRuleException(
					"Higgsfield is coming soon in Connections. You can't make promo videos yet.");
		}
		boolean connected = connectionRepository
				.findFirstByUserIdAndServiceIdIgnoreCaseAndStatusOrderByCreatedAtDesc(
						userId, "higgsfield", RelayServiceStatus.CONNECTED)
				.isPresent();
		if (!connected) {
			try {
				higgsfieldCredentialService.requireCredentials(userId);
			}
			catch (BusinessRuleException ex) {
				throw new BusinessRuleException("Add your Higgsfield key in Connections first.");
			}
		}
	}

	private List<String> requireReachAccount(Long userId) {
		List<String> connected = REACH_SERVICES.stream()
				.filter(serviceId -> !DistributeChannelDef.isComingSoon(serviceId))
				.filter(serviceId -> connectionRepository
						.findFirstByUserIdAndServiceIdIgnoreCaseAndStatusOrderByCreatedAtDesc(
								userId, serviceId, RelayServiceStatus.CONNECTED)
						.isPresent())
				.collect(Collectors.toList());
		if (!connected.isEmpty()) {
			return connected;
		}
		boolean anyComingSoonOnly = REACH_SERVICES.stream().allMatch(DistributeChannelDef::isComingSoon);
		if (anyComingSoonOnly) {
			throw new BusinessRuleException(
					"YouTube, TikTok and Instagram are coming soon in Connections. You can't schedule yet.");
		}
		throw new BusinessRuleException(
				"Connect YouTube, TikTok or Instagram in Connections before scheduling.");
	}

	private List<RelayPromoAsset> videos(Long productId) {
		return promoAssetRepository.findByProductIdAndAssetTypeOrderByIdAsc(productId, RelayPromoAssetType.VIDEO);
	}

	private static RelayPromoAsset requireGateVideo(List<RelayPromoAsset> existing) {
		if (existing.isEmpty()) {
			throw new BusinessRuleException("Start the first promo video before approving or regenerating.");
		}
		if (existing.size() != 1) {
			throw new BusinessRuleException("The rest of the videos are already queued. Nothing to approve.");
		}
		RelayPromoAsset first = existing.get(0);
		if (first.getStatus() != RelayPromoAssetStatus.GATE && first.getStatus() != RelayPromoAssetStatus.REVIEW) {
			throw new BusinessRuleException(
					"The first video is not waiting for approval. Promote is past the gate.");
		}
		return first;
	}

	private static RelayPromoAsset newVideo(
			RelayProduct product,
			String title,
			String duration,
			RelayPromoAssetStatus status,
			String sourceMediaJson) {
		RelayPromoAsset asset = new RelayPromoAsset();
		asset.setProduct(product);
		asset.setAssetType(RelayPromoAssetType.VIDEO);
		asset.setTitle(title);
		asset.setDuration(duration);
		asset.setStatus(status);
		asset.setUrl(null);
		asset.setSourceMediaJson(sourceMediaJson);
		return asset;
	}

	private RelayProduct requirePromoteUnlocked(Long productId) {
		RelayProduct product = productRepository.findByIdAndUserIdForUpdate(productId, currentUserId())
				.orElseThrow(() -> new ResourceNotFoundException("Product not found"));
		if (isPromoteUnlocked(product)) {
			return product;
		}
		throw new BusinessRuleException(
				"Promote unlocks after the product is built and listed (or stage is distribute).");
	}

	private boolean isPromoteUnlocked(RelayProduct product) {
		RelayProductStage stage = product.getStage();
		if (stage == RelayProductStage.DISTRIBUTE || stage == RelayProductStage.PUBLISH) {
			return true;
		}
		return whopProductRepository.findByProductId(product.getId())
				.map(RelayWhopProduct::getCheckoutUrl)
				.filter(url -> url != null && !url.isBlank())
				.isPresent();
	}

	private void recordAudit(RelayUser user, RelayProduct product, String action, String detail) {
		RelayAuditEvent event = new RelayAuditEvent();
		event.setUser(user);
		event.setProduct(product);
		event.setAction(action);
		event.setDetail(detail);
		auditEventRepository.save(event);
	}

	private static void runAfterCommit(Runnable action) {
		if (TransactionSynchronizationManager.isSynchronizationActive()) {
			TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
				@Override
				public void afterCommit() {
					action.run();
				}
			});
		}
		else {
			action.run();
		}
	}

	private RelayUser requireCurrentUser() {
		return userRepository.findById(currentUserId())
				.orElseThrow(() -> new ResourceNotFoundException("User not found"));
	}

	private Long currentUserId() {
		Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
		if (authentication == null || !(authentication.getPrincipal() instanceof RelayUserPrincipal principal)) {
			throw new InvalidSessionException("Not authenticated");
		}
		return principal.getId();
	}
}
