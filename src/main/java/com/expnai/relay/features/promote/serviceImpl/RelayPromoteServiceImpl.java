package com.expnai.relay.features.promote.serviceImpl;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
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
import com.expnai.relay.domain.entity.RelayBrand;
import com.expnai.relay.domain.entity.RelayProduct;
import com.expnai.relay.domain.entity.RelayPromoAsset;
import com.expnai.relay.domain.entity.RelayUser;
import com.expnai.relay.domain.entity.RelayWhopProduct;
import com.expnai.relay.domain.enums.RelayProductStage;
import com.expnai.relay.domain.enums.RelayPromoAssetStatus;
import com.expnai.relay.domain.enums.RelayPromoAssetType;
import com.expnai.relay.domain.enums.RelayServiceStatus;
import com.expnai.relay.domain.repository.RelayAuditEventRepository;
import com.expnai.relay.domain.repository.RelayBrandRepository;
import com.expnai.relay.domain.repository.RelayProductRepository;
import com.expnai.relay.domain.repository.RelayPromoAssetRepository;
import com.expnai.relay.domain.repository.RelayServiceConnectionRepository;
import com.expnai.relay.domain.repository.RelayUserRepository;
import com.expnai.relay.domain.repository.RelayWhopProductRepository;
import com.expnai.relay.features.auth.security.RelayUserPrincipal;
import com.expnai.relay.features.distribute.catalog.DistributeChannelDef;
import com.expnai.relay.features.product.dto.response.RelayProductResponse;
import com.expnai.relay.features.product.dto.response.RelayProductResponse.PromoPinDto;
import com.expnai.relay.features.product.service.RelayDistributePromoteReader;
import com.expnai.relay.features.product.service.RelayProductService;
import com.expnai.relay.features.product.storage.FileStorageService;
import com.expnai.relay.features.promote.dto.SchedulePromoteRequest;
import com.expnai.relay.features.promote.dto.UpdatePromoVideoRequest;
import com.expnai.relay.features.promote.higgsfield.HiggsfieldClient;
import com.expnai.relay.features.promote.higgsfield.RelayHiggsfieldCredentialService;
import com.expnai.relay.features.promote.render.PromoteRenderEngineSelector;
import com.expnai.relay.features.promote.render.PromoteRenderProperties;
import com.expnai.relay.features.promote.service.PromoCaptionBuilder;
import com.expnai.relay.features.promote.service.PromoPinMapper;
import com.expnai.relay.features.promote.service.PromoPostResults;
import com.expnai.relay.features.promote.service.PromoPromiseResolver;
import com.expnai.relay.features.promote.service.PromoPostResults.PlatformPostResult;
import com.expnai.relay.features.promote.service.PromoteMediaSelector;
import com.expnai.relay.features.promote.service.PromoteMediaSelector.GroundedMedia;
import com.expnai.relay.features.promote.service.RelayPromoteService;
import com.expnai.relay.features.promote.worker.PromotePinWorker;
import com.expnai.relay.features.promote.worker.PromoteQueue;
import com.expnai.relay.features.promote.worker.PromoteVideoWorker;
import com.fasterxml.jackson.databind.ObjectMapper;

import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
public class RelayPromoteServiceImpl implements RelayPromoteService {

	private static final int REQUIRED_SCHEDULE_VIDEOS = 10;
	private static final int MAX_CAPTION_LENGTH = 1500;
	private static final LocalTime DEFAULT_SCHEDULE_TIME = LocalTime.of(18, 0);
	private static final List<String> REACH_SERVICES = List.of("youtube", "tiktok");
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
	private final RelayBrandRepository brandRepository;
	private final RelayAuditEventRepository auditEventRepository;
	private final RelayProductService productService;
	private final RelayHiggsfieldCredentialService higgsfieldCredentialService;
	private final PromoteMediaSelector mediaSelector;
	private final PromoteVideoWorker promoteVideoWorker;
	private final PromotePinWorker promotePinWorker;
	private final PromoteQueue promoteQueue;
	private final FileStorageService fileStorageService;
	private final ObjectMapper objectMapper;

	@Autowired(required = false)
	private PromoteRenderEngineSelector renderEngineSelector;

	@Autowired(required = false)
	private PromoteRenderProperties renderProperties;

	@Autowired(required = false)
	private PromoPromiseResolver promiseResolver;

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
		runAfterCommit(() -> promoteQueue.queueVideo(pid, uid, assetId, true));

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
				promoteQueue.queueVideo(pid, uid, assetId, false);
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
		runAfterCommit(() -> promoteQueue.queueVideo(pid, uid, assetId, true));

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
				promoteQueue.queueVideo(pid, uid, assetId, false);
			}
		});

		return productService.getProduct(productId);
	}

	@Override
	@Transactional
	public ApiResponse<RelayProductResponse> schedule(Long productId) {
		return schedule(productId, null);
	}

	@Override
	@Transactional
	public ApiResponse<RelayProductResponse> schedule(Long productId, SchedulePromoteRequest request) {
		RelayProduct product = requirePromoteUnlocked(productId);
		List<RelayPromoAsset> existing = videos(productId);
		if (existing.isEmpty()) {
			throw new BusinessRuleException("No finished Shorts to schedule yet.");
		}
		boolean anyPendingScheduled = existing.stream()
				.anyMatch(a -> a.getStatus() == RelayPromoAssetStatus.SCHEDULED && a.getPostedAt() == null);
		if (anyPendingScheduled) {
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
		List<String> platforms = resolveSchedulePlatforms(product.getUser().getId(), request);
		ZoneId zone = parseZone(request != null ? request.timezone() : null);
		LocalDate startDate = parseStartDate(request != null ? request.startDate() : null, zone);
		LocalTime scheduleTime = parseTime(request != null ? request.time() : null);

		RelayUser user = requireCurrentUser();
		int count = ready.size();
		recordAudit(user, product, "PROMOTE_SCHEDULE",
				"Schedule " + count + (count == 1 ? " Short" : " Shorts") + " one per day to "
						+ String.join(", ", platforms)
						+ " starting " + startDate + " " + scheduleTime + " " + zone.getId()
						+ " (nothing posts without this Schedule action)");

		String bookTitle = resolveBookTitle(product);
		String promise = promiseResolver != null ? promiseResolver.resolve(product, bookTitle) : null;
		String platformsCsv = PromoPostResults.joinPlatforms(platforms);
		int day = 0;
		for (RelayPromoAsset asset : ready) {
			int variantIndex = Math.max(0, existing.indexOf(asset));
			if (isDefaultGenericTitle(asset.getTitle())
					|| (promise != null && !promise.isBlank()
							&& PromoCaptionBuilder.isAutoTitle(bookTitle, asset.getTitle()))) {
				asset.setTitle(PromoCaptionBuilder.title(bookTitle, promise, variantIndex));
			}
			if (asset.getCaption() == null || asset.getCaption().isBlank()
					|| (promise != null && !promise.isBlank()
							&& PromoCaptionBuilder.isAutoCaption(bookTitle, asset.getCaption()))) {
				asset.setCaption(PromoCaptionBuilder.baseCaption(bookTitle, promise, variantIndex));
			}
			Instant scheduledFor = ZonedDateTime.of(startDate.plusDays(day), scheduleTime, zone).toInstant();
			asset.setStatus(RelayPromoAssetStatus.SCHEDULED);
			asset.setScheduledFor(scheduledFor);
			asset.setSchedulePlatforms(platformsCsv);
			asset.setPostedAt(null);
			asset.setPostResultsJson(null);
			asset.setErrorMessage(null);
			promoAssetRepository.save(asset);
			day++;
		}

		return productService.getProduct(productId);
	}

	@Override
	@Transactional
	public ApiResponse<RelayProductResponse> updateVideo(
			Long productId,
			Long assetId,
			UpdatePromoVideoRequest request) {
		productRepository.findByIdAndUserIdForUpdate(productId, currentUserId())
				.orElseThrow(() -> new ResourceNotFoundException("Product not found"));
		RelayPromoAsset asset = requireVideoAsset(productId, assetId);
		boolean editable = asset.getStatus() == RelayPromoAssetStatus.DONE
				|| (asset.getStatus() == RelayPromoAssetStatus.SCHEDULED && asset.getPostedAt() == null);
		if (!editable) {
			throw new BusinessRuleException("Only unposted Shorts can be edited.");
		}
		if (request == null) {
			throw new BusinessRuleException("Provide a title or caption to update.");
		}
		if (request.title() != null) {
			String trimmedTitle = request.title().trim();
			if (trimmedTitle.isEmpty() || trimmedTitle.length() > PromoCaptionBuilder.MAX_TITLE_LENGTH) {
				throw new BusinessRuleException("Title must be between 1 and 90 characters.");
			}
			asset.setTitle(trimmedTitle);
		}
		if (request.caption() != null) {
			String trimmedCaption = request.caption().trim();
			if (trimmedCaption.length() > MAX_CAPTION_LENGTH) {
				throw new BusinessRuleException("Caption must be 1500 characters or fewer.");
			}
			asset.setCaption(trimmedCaption.isEmpty() ? null : trimmedCaption);
		}
		promoAssetRepository.save(asset);
		return productService.getProduct(productId);
	}

	@Override
	@Transactional
	public ApiResponse<RelayProductResponse> retryPost(Long productId, Long assetId) {
		RelayProduct product = productRepository.findByIdAndUserIdForUpdate(productId, currentUserId())
				.orElseThrow(() -> new ResourceNotFoundException("Product not found"));
		RelayPromoAsset asset = requireVideoAsset(productId, assetId);
		if (!HiggsfieldClient.isPlayableHttpsUrl(asset.getUrl())) {
			throw new BusinessRuleException("This Short does not have a playable video yet.");
		}

		Map<String, PlatformPostResult> results = PromoPostResults.read(objectMapper, asset.getPostResultsJson());
		boolean anyReset = false;
		for (Map.Entry<String, PlatformPostResult> entry : new ArrayList<>(results.entrySet())) {
			if (entry.getValue() != null && entry.getValue().isRetryableFailure()) {
				results.put(entry.getKey(), PlatformPostResult.scheduled());
				anyReset = true;
			}
		}
		if (!anyReset) {
			throw new BusinessRuleException("No failed platform posts to retry for this Short.");
		}

		asset.setPostResultsJson(PromoPostResults.write(objectMapper, results));
		asset.setPostedAt(null);
		asset.setErrorMessage(null);
		asset.setStatus(RelayPromoAssetStatus.SCHEDULED);
		Instant now = Instant.now();
		if (asset.getScheduledFor() == null || asset.getScheduledFor().isBefore(now)) {
			asset.setScheduledFor(now);
		}
		promoAssetRepository.save(asset);

		recordAudit(requireCurrentUser(), product, "PROMOTE_RETRY_POST",
				"Retry failed platform posts for promo Short " + assetId);
		return productService.getProduct(productId);
	}

	@Override
	@Transactional
	public ApiResponse<RelayProductResponse> cancelSchedule(Long productId) {
		RelayProduct product = productRepository.findByIdAndUserIdForUpdate(productId, currentUserId())
				.orElseThrow(() -> new ResourceNotFoundException("Product not found"));
		List<RelayPromoAsset> existing = videos(productId);
		int resetCount = 0;
		int partialCount = 0;
		List<String> connectedFallback = null;

		for (RelayPromoAsset asset : existing) {
			if (asset.getStatus() != RelayPromoAssetStatus.SCHEDULED || asset.getPostedAt() != null) {
				continue;
			}
			Map<String, PlatformPostResult> results = PromoPostResults.read(objectMapper, asset.getPostResultsJson());
			boolean hasSuccess = results.values().stream().anyMatch(PlatformPostResult::isSuccess);
			if (!hasSuccess) {
				asset.setStatus(RelayPromoAssetStatus.DONE);
				asset.setScheduledFor(null);
				asset.setSchedulePlatforms(null);
				asset.setPostResultsJson(null);
				asset.setErrorMessage(null);
				promoAssetRepository.save(asset);
				resetCount++;
			}
			else {
				List<String> targets = PromoPostResults.parsePlatforms(asset.getSchedulePlatforms());
				if (targets.isEmpty()) {
					if (connectedFallback == null) {
						connectedFallback = connectedReachPlatforms(product.getUser().getId());
					}
					Set<String> merged = new LinkedHashSet<>(connectedFallback);
					for (String k : results.keySet()) {
						if (REACH_SERVICES.contains(k)) {
							merged.add(k);
						}
					}
					targets = new ArrayList<>(merged);
				}
				for (String p : targets) {
					PlatformPostResult existingResult = results.get(p);
					if (existingResult == null || !existingResult.isSuccess()) {
						results.put(p, PlatformPostResult.cancelled());
					}
				}
				asset.setPostResultsJson(PromoPostResults.write(objectMapper, results));
				asset.setPostedAt(Instant.now());
				asset.setErrorMessage(null);
				promoAssetRepository.save(asset);
				partialCount++;
			}
		}

		if (resetCount > 0 || partialCount > 0) {
			recordAudit(requireCurrentUser(), product, "PROMOTE_SCHEDULE_CANCEL",
					"Cancelled scheduled Shorts (" + resetCount + " reset to done, "
							+ partialCount + " partially posted finalized)");
		}
		return productService.getProduct(productId);
	}

	@Override
	@Transactional
	public ApiResponse<RelayProductResponse> generatePins(Long productId) {
		return generatePins(productId, false);
	}

	@Override
	@Transactional
	public ApiResponse<RelayProductResponse> generatePins(Long productId, boolean regenerate) {
		RelayProduct product = requirePromoteUnlocked(productId);
		if (!promotePinWorker.reserveGenerationSlot(product, regenerate)) {
			return productService.getProduct(productId);
		}
		RelayUser user = requireCurrentUser();
		recordAudit(user, product, "PROMOTE_PINS_GENERATE", "Generate Pinterest pin graphics from product pages");
		Long uid = user.getId();
		Long pid = product.getId();
		runAfterCommit(() -> promoteQueue.queuePins(pid, uid, regenerate));
		return productService.getProduct(productId);
	}

	@Override
	@Transactional(readOnly = true)
	public ApiResponse<List<PromoPinDto>> listPins(Long productId) {
		productRepository.findByIdAndUserId(productId, currentUserId())
				.orElseThrow(() -> new ResourceNotFoundException("Product not found"));
		List<PromoPinDto> pins = PromoPinMapper.toReadyDtos(
				productId,
				promoAssetRepository.findByProductIdAndAssetTypeOrderByIdAsc(productId, RelayPromoAssetType.IMAGE));
		return ApiResponse.ok("OK", pins);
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

	private List<String> connectedReachPlatforms(Long userId) {
		return REACH_SERVICES.stream()
				.filter(serviceId -> !DistributeChannelDef.isComingSoon(serviceId))
				.filter(serviceId -> connectionRepository
						.findFirstByUserIdAndServiceIdIgnoreCaseAndStatusOrderByCreatedAtDesc(
								userId, serviceId, RelayServiceStatus.CONNECTED)
						.isPresent())
				.collect(Collectors.toList());
	}

	private List<String> resolveSchedulePlatforms(Long userId, SchedulePromoteRequest request) {
		List<String> connected = connectedReachPlatforms(userId);
		if (request != null && request.platforms() != null && !request.platforms().isEmpty()) {
			Set<String> selected = new LinkedHashSet<>();
			for (String raw : request.platforms()) {
				if (raw == null || raw.isBlank()) {
					continue;
				}
				String key = raw.trim().toLowerCase(Locale.ROOT);
				if (!REACH_SERVICES.contains(key)) {
					throw new BusinessRuleException(
							"Unsupported platform \"" + raw.trim() + "\". Only YouTube and TikTok can be scheduled right now.");
				}
				if (!connected.contains(key)) {
					throw new BusinessRuleException(
							DistributeChannelDef.serviceDisplayName(key)
									+ " is not connected. Connect it in Connections before scheduling.");
				}
				selected.add(key);
			}
			if (selected.isEmpty()) {
				throw new BusinessRuleException("Select at least one connected platform (YouTube or TikTok).");
			}
			return new ArrayList<>(selected);
		}
		if (!connected.isEmpty()) {
			return connected;
		}
		boolean anyComingSoonOnly = REACH_SERVICES.stream().allMatch(DistributeChannelDef::isComingSoon);
		if (anyComingSoonOnly) {
			throw new BusinessRuleException(
					"YouTube and TikTok are coming soon in Connections. You can't schedule yet.");
		}
		throw new BusinessRuleException(
				"Connect YouTube or TikTok in Connections before scheduling.");
	}

	private static ZoneId parseZone(String timezone) {
		if (timezone == null || timezone.isBlank()) {
			return ZoneOffset.UTC;
		}
		try {
			return ZoneId.of(timezone.trim());
		}
		catch (DateTimeException ex) {
			return ZoneOffset.UTC;
		}
	}

	private static LocalDate parseStartDate(String rawDate, ZoneId zone) {
		if (rawDate == null || rawDate.isBlank()) {
			return LocalDate.now(zone).plusDays(1);
		}
		try {
			return LocalDate.parse(rawDate.trim());
		}
		catch (DateTimeParseException ex) {
			throw new BusinessRuleException("Invalid startDate. Use YYYY-MM-DD.");
		}
	}

	private static LocalTime parseTime(String rawTime) {
		if (rawTime == null || rawTime.isBlank()) {
			return DEFAULT_SCHEDULE_TIME;
		}
		try {
			return LocalTime.parse(rawTime.trim());
		}
		catch (DateTimeParseException ex) {
			throw new BusinessRuleException("Invalid time. Use HH:mm (e.g. 18:00).");
		}
	}

	private String resolveBookTitle(RelayProduct product) {
		if (product == null) {
			return "this guide";
		}
		if (brandRepository != null) {
			String brandTitle = brandRepository.findByProductId(product.getId())
					.map(RelayBrand::getTitle)
					.filter(t -> t != null && !t.isBlank())
					.orElse(null);
			if (brandTitle != null) {
				return brandTitle.trim();
			}
		}
		return product.getName() != null && !product.getName().isBlank() ? product.getName().trim() : "this guide";
	}

	private static boolean isDefaultGenericTitle(String title) {
		if (title == null || title.isBlank()) {
			return true;
		}
		String trimmed = title.trim();
		if ("3 things inside".equalsIgnoreCase(trimmed)) {
			return true;
		}
		return REST_TITLES.stream().anyMatch(t -> t.equalsIgnoreCase(trimmed));
	}

	private RelayPromoAsset requireVideoAsset(Long productId, Long assetId) {
		return promoAssetRepository.findById(assetId)
				.filter(a -> a.getProduct() != null && productId.equals(a.getProduct().getId()))
				.filter(a -> a.getAssetType() == RelayPromoAssetType.VIDEO)
				.orElseThrow(() -> new ResourceNotFoundException("Promo video not found"));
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
