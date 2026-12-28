package com.expnai.relay.features.distribute.serviceImpl;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.annotation.Autowired;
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
import com.expnai.relay.domain.entity.RelayBatch;
import com.expnai.relay.domain.entity.RelayChannel;
import com.expnai.relay.domain.entity.RelayProduct;
import com.expnai.relay.domain.entity.RelayServiceConnection;
import com.expnai.relay.domain.entity.RelayUser;
import com.expnai.relay.domain.entity.RelayWhopProduct;
import com.expnai.relay.domain.enums.RelayProductStage;
import com.expnai.relay.domain.enums.RelayServiceStatus;
import com.expnai.relay.domain.enums.RelaySubscriptionStatus;
import com.expnai.relay.features.subscription.service.SubscriptionAccessService;
import com.expnai.relay.domain.repository.RelayAuditEventRepository;
import com.expnai.relay.domain.repository.RelayBatchRepository;
import com.expnai.relay.domain.repository.RelayChannelRepository;
import com.expnai.relay.domain.repository.RelayProductRepository;
import com.expnai.relay.domain.repository.RelayServiceConnectionRepository;
import com.expnai.relay.domain.repository.RelayUserRepository;
import com.expnai.relay.domain.repository.RelayWhopProductRepository;
import com.expnai.relay.features.auth.security.RelayUserPrincipal;
import com.expnai.relay.features.distribute.affiliate.AffiliateCreatorSearch;
import com.expnai.relay.features.distribute.catalog.DistributeChannelDef;
import com.expnai.relay.features.distribute.discovery.RelayDiscoveryService;
import com.expnai.relay.features.distribute.dto.DistributeChannelOnRequest;
import com.expnai.relay.features.distribute.dto.PostedPinResponse;
import com.expnai.relay.features.distribute.dto.WeekPlanResponse;
import com.expnai.relay.features.distribute.growth.PinScheduleService;
import com.expnai.relay.features.distribute.service.RelayDistributeService;
import com.expnai.relay.features.distribute.remote.DistributeRemoteStopService;
import com.expnai.relay.features.distribute.growth.DistributeJobService;
import com.expnai.relay.features.distribute.growth.LeadSequenceService;
import com.expnai.relay.features.distribute.growth.PaidAdsService;
import com.expnai.relay.features.distribute.growth.WeekPlanService;
import com.expnai.relay.features.distribute.setup.DistributeChannelSetupStub;
import com.expnai.relay.features.distribute.seo.SeoTitleAbTestService;
import com.expnai.relay.features.distribute.worker.DistributeOutboundWorker;
import com.expnai.relay.features.product.dto.response.RelayProductResponse;
import com.expnai.relay.features.product.service.RelayProductService;
import com.expnai.relay.features.promote.worker.PromotePinWorker;
import com.expnai.relay.features.promote.worker.PromoteQueue;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
public class RelayDistributeServiceImpl implements RelayDistributeService {

	private static final DateTimeFormatter APPROVAL_DATE =
			DateTimeFormatter.ofPattern("d MMM, HH:mm", Locale.ENGLISH).withZone(ZoneOffset.UTC);

	private final RelayProductRepository productRepository;
	private final RelayUserRepository userRepository;
	private final RelayChannelRepository channelRepository;
	private final RelayBatchRepository batchRepository;
	private final RelayServiceConnectionRepository connectionRepository;
	private final RelayWhopProductRepository whopProductRepository;
	private final RelayAuditEventRepository auditEventRepository;
	private final DistributeChannelSetupStub setupStub;
	private final SeoTitleAbTestService seoTitleAbTestService;
	private final DistributeOutboundWorker outboundWorker;
	private final RelayProductService productService;
	private final DistributeRemoteStopService remoteStopService;
	private final ObjectMapper objectMapper;
	private final SubscriptionAccessService subscriptionAccess;
	private final WeekPlanService weekPlanService;
	private final PinScheduleService pinScheduleService;

	/** One approval covers one week of work. */
	/** How long one approval lasts. Shorten only to test a week's work. */
	@Value("${relay.distribute.approval-period:7d}")
	private Duration approvalPeriod = Duration.ofDays(7);

	@Autowired(required = false)
	private PromotePinWorker promotePinWorker;

	@Autowired(required = false)
	private PromoteQueue promoteQueue;

	@Autowired(required = false)
	private DistributeJobService jobService;

	@Autowired(required = false)
	private AffiliateCreatorSearch creatorSearch;

	@Autowired(required = false)
	private RelayDiscoveryService discoveryService;

	@Override
	@Transactional
	public ApiResponse<RelayProductResponse> turnOn(Long productId, String channelId, DistributeChannelOnRequest request) {
		RelayProduct product = requireDistributeUnlocked(productId);
		DistributeChannelDef def = DistributeChannelDef.find(channelId)
				.orElseThrow(() -> new BusinessRuleException(
						"Unknown distribute channel. Use seo, pinterest, leads, relay, affiliates, or paid."));
		requireActivePlan(product.getUser().getId());
		validateNeeds(product.getUser().getId(), def);

		RelayUser user = requireCurrentUser();
		recordAudit(user, product, "DISTRIBUTE_CHANNEL_ON", "Turn on " + def.id());

		RelayChannel channel = channelRepository
				.findByProductIdAndChannelTypeIgnoreCase(productId, def.id())
				.orElseGet(() -> {
					RelayChannel created = new RelayChannel();
					created.setProduct(product);
					created.setChannelType(def.id());
					created.setWeekNumber(0);
					created.setClicks(0);
					return created;
				});

		if (channel.isEnabled()) {
			return productService.getProduct(productId);
		}

		String previous = channel.getSettingsJson();
		channel.setEnabled(false);
		channel.setSettingsJson("{\"setting\":true}");
		channel = channelRepository.saveAndFlush(channel);

		setupStub.setup(product, channel, "seo".equalsIgnoreCase(def.id()) ? request : null);
		if ("paid".equalsIgnoreCase(def.id())) {
			channel.setSettingsJson(keepPaidHistory(previous, channel.getSettingsJson()));
		}
		channel.setEnabled(true);
		if ("affiliates".equalsIgnoreCase(def.id()) && creatorSearch != null && creatorSearch.startFirst(channel)) {
			Long searchChannelId = channel.getId();
			runAfterCommit(() -> creatorSearch.findAsync(searchChannelId));
		}
		channelRepository.save(channel);
		if (jobService != null) {
			jobService.resume(productId, jobTypeOf(def.id()));
		}
		if ("seo".equalsIgnoreCase(def.id())) {
			seoTitleAbTestService.startIfNeeded(channel);
			seoTitleAbTestService.syncStorefrontPixel(product, true);
		}
		if ("pinterest".equalsIgnoreCase(def.id()) && promotePinWorker != null && promoteQueue != null
				&& promotePinWorker.reserveGenerationSlot(product)) {
			Long pid = product.getId();
			Long uid = user.getId();
			runAfterCommit(() -> promoteQueue.queuePins(pid, uid, false));
		}

		return productService.getProduct(productId);
	}

	@Override
	@Transactional
	public ApiResponse<RelayProductResponse> turnOff(Long productId, String channelId) {
		RelayProduct product = requireDistributeUnlocked(productId);
		DistributeChannelDef def = DistributeChannelDef.find(channelId)
				.orElseThrow(() -> new BusinessRuleException(
						"Unknown distribute channel. Use seo, pinterest, leads, relay, affiliates, or paid."));

		RelayUser user = requireCurrentUser();
		Optional<RelayChannel> existing = channelRepository
				.findByProductIdAndChannelTypeIgnoreCase(productId, def.id());
		if (existing.isEmpty() || !existing.get().isEnabled()) {
			return productService.getProduct(productId);
		}

		recordAudit(user, product, "DISTRIBUTE_CHANNEL_OFF", "Turn off " + def.id());
		RelayChannel channel = existing.get();
		channel.setEnabled(false);
		// Keep settings / remote assets; clear transient setting-up flag only.
		String settings = channel.getSettingsJson();
		if (settings != null && settings.contains("\"setting\"")) {
			channel.setSettingsJson(settings.replace("\"setting\":true", "\"setting\":false"));
		}
		if ("paid".equalsIgnoreCase(def.id())) {
			channel.setSettingsJson(markPaused(channel.getSettingsJson()));
		}
		channelRepository.save(channel);
		if ("seo".equalsIgnoreCase(def.id())) {
			seoTitleAbTestService.restoreIfRunning(channel);
			channelRepository.save(channel);
			seoTitleAbTestService.syncStorefrontPixel(product, false);
		}
		remoteStopService.stop(channel);
		if (jobService != null) {
			jobService.cancel(productId, jobTypeOf(def.id()));
		}
		return productService.getProduct(productId);
	}

	@Override
	@Transactional(readOnly = true)
	public ApiResponse<List<WeekPlanResponse>> weekPlan(Long productId) {
		productRepository.findByIdAndUserId(productId, currentUserId())
				.orElseThrow(() -> new ResourceNotFoundException("Product not found"));
		Instant now = Instant.now();
		return ApiResponse.ok("Week plan", channelRepository.findByProductIdAndEnabledTrueOrderByIdAsc(productId)
				.stream()
				.map(channel -> weekPlanService.plan(channel, nextApproval(channel, now)))
				.toList());
	}

	@Override
	@Transactional(readOnly = true)
	public ApiResponse<List<PostedPinResponse>> pins(Long productId) {
		productRepository.findByIdAndUserId(productId, currentUserId())
				.orElseThrow(() -> new ResourceNotFoundException("Product not found"));
		return ApiResponse.ok("Pins", pinScheduleService.postedPins(productId));
	}

	/** When the channel can be approved again; null when it can be approved now. */
	private Instant nextApproval(RelayChannel channel, Instant now) {
		if ("paid".equalsIgnoreCase(channel.getChannelType())) {
			return null;
		}
		return batchRepository.findFirstByChannelIdOrderByApprovedAtDesc(channel.getId())
				.map(RelayBatch::getApprovedAt)
				.map(last -> last.plus(approvalPeriod))
				.filter(free -> free.isAfter(now))
				.orElse(null);
	}

	/** The chosen channels among those that are on; all of them when none are named. */
	private static List<RelayChannel> chosen(List<RelayChannel> enabled, List<String> channelIds) {
		if (channelIds == null) {
			return enabled;
		}
		if (channelIds.isEmpty()) {
			throw new BusinessRuleException("Choose at least one channel to approve.");
		}
		List<RelayChannel> chosen = new ArrayList<>();
		for (String id : new LinkedHashSet<>(channelIds)) {
			chosen.add(enabled.stream()
					.filter(channel -> channel.getChannelType().equalsIgnoreCase(id))
					.findFirst()
					.orElseThrow(() -> new BusinessRuleException(
							"One of the chosen channels is off. Turn it on, then approve again.")));
		}
		return chosen;
	}

	@Override
	@Transactional
	public ApiResponse<RelayProductResponse> approveWeek(Long productId, List<String> channelIds) {
		RelayProduct product = requireDistributeUnlocked(productId);
		requireActivePlan(product.getUser().getId());
		List<RelayChannel> enabled = channelRepository.findByProductIdAndEnabledTrueOrderByIdAsc(productId);
		if (enabled.isEmpty()) {
			throw new BusinessRuleException("Turn on at least one channel before approving this week's batch.");
		}

		Instant now = Instant.now();
		List<RelayChannel> due = new ArrayList<>();
		Instant nextAt = null;
		for (RelayChannel channel : chosen(enabled, channelIds)) {
			if ("paid".equalsIgnoreCase(channel.getChannelType())) {
				if (paidCanApprove(channel, now)) {
					due.add(channel);
				}
				continue;
			}
			Instant free = nextApproval(channel, now);
			if (free == null) {
				due.add(channel);
			}
			else if (nextAt == null || free.isBefore(nextAt)) {
				nextAt = free;
			}
		}
		if (due.isEmpty()) {
			if (nextAt != null) {
				throw new BusinessRuleException("This week is already approved. You can approve again on "
						+ APPROVAL_DATE.format(nextAt) + " (UTC).");
			}
			throw new BusinessRuleException("The paid ad is already running or starting. Approve again once it stops.");
		}

		RelayUser user = requireCurrentUser();
		recordAudit(user, product, "DISTRIBUTE_WEEK_APPROVE",
				"Approved weekly batch for " + due.stream().map(RelayChannel::getChannelType)
						.collect(Collectors.joining(", ")));

		List<Long> batchIds = new ArrayList<>();
		for (RelayChannel channel : due) {
			int nextWeek = (channel.getWeekNumber() != null ? channel.getWeekNumber() : 0) + 1;
			boolean paid = "paid".equalsIgnoreCase(channel.getChannelType());
			if (paid) {
				channel.setSettingsJson(markStarting(channel.getSettingsJson(), now));
			}
			else {
				channel.setSettingsJson(withNextApproval(channel.getSettingsJson(), now.plus(approvalPeriod)));
			}
			channel.setWeekNumber(nextWeek);
			if ("affiliates".equalsIgnoreCase(channel.getChannelType()) && creatorSearch != null) {
				// The worker starts the search; marking it here lets the card say so at once.
				creatorSearch.start(channel);
			}
			if ("relay".equalsIgnoreCase(channel.getChannelType()) && discoveryService != null) {
				// The same here: the card can name the email at once.
				discoveryService.featureInNextIssue(product, now);
			}
			channelRepository.save(channel);

			RelayBatch batch = new RelayBatch();
			batch.setChannel(channel);
			batch.setApprovedAt(now);
			batch.setPostedAt(null); // nothing posts without this approve + worker
			batch.setItemsJson(setupStub.buildWeekItemsJson(channel, nextWeek));
			batch = batchRepository.save(batch);
			batchIds.add(batch.getId());
		}

		Long uid = user.getId();
		runAfterCommit(() -> {
			for (Long batchId : batchIds) {
				outboundWorker.processBatchAsync(batchId, uid);
			}
		});

		return productService.getProduct(productId);
	}

	/** The test is once per product: its campaign, spend and finished mark carry over. */
	String keepPaidHistory(String previous, String next) {
		if (previous == null || previous.isBlank()) {
			return next;
		}
		try {
			ObjectNode old = (ObjectNode) objectMapper.readTree(previous);
			ObjectNode settings = next == null || next.isBlank()
					? objectMapper.createObjectNode()
					: (ObjectNode) objectMapper.readTree(next);
			for (String key : List.of("adAccountId", "adAccountName", "campaignId", "adGroupId", "adId", "adPinId",
					"activatedAt", "pausedAt", "spentMicros", "hardStopped", "campaignStatus", "pausePending", "adReview")) {
				if (old.hasNonNull(key)) {
					settings.set(key, old.get(key));
				}
			}
			if (old.path("hardStopped").asBoolean(false)) {
				settings.put("note", "The $50 test is finished. It will not spend again.");
			}
			return objectMapper.writeValueAsString(settings);
		}
		catch (Exception ex) {
			// Losing the history could start a second $50 test.
			throw new BusinessRuleException("Could not read the earlier paid test. Contact support.");
		}
	}

	/** Paid can be approved again at once when not running, not finished and not starting. */
	private boolean paidCanApprove(RelayChannel channel, Instant now) {
		try {
			Map<String, Object> settings = channel.getSettingsJson() == null || channel.getSettingsJson().isBlank()
					? Map.of()
					: objectMapper.readValue(channel.getSettingsJson(), new TypeReference<>() {
					});
			if (Boolean.TRUE.equals(settings.get("hardStopped"))) {
				return false;
			}
			if (PaidAdsService.isStartingRecently(settings.get("startingAt"), now)) {
				return false;
			}
			if (PaidAdsService.mayBeRunning(settings) && !Boolean.TRUE.equals(settings.get("pausePending"))) {
				return false;
			}
			return true;
		}
		catch (Exception ex) {
			return false;
		}
	}

	private String markPaused(String settingsJson) {
		try {
			Map<String, Object> settings = settingsJson == null || settingsJson.isBlank()
					? new LinkedHashMap<>()
					: objectMapper.readValue(settingsJson, new TypeReference<>() {
					});
			if (PaidAdsService.mayBeRunning(settings)) {
				settings.put("pausePending", true);
				return objectMapper.writeValueAsString(settings);
			}
			return settingsJson;
		}
		catch (Exception ex) {
			return settingsJson;
		}
	}

	private String markStarting(String settingsJson, Instant now) {
		try {
			ObjectNode settings = settingsJson == null || settingsJson.isBlank()
					? objectMapper.createObjectNode()
					: (ObjectNode) objectMapper.readTree(settingsJson);
			settings.put("startingAt", now.toString());
			settings.remove("nextApproveAt");
			return objectMapper.writeValueAsString(settings);
		}
		catch (Exception ex) {
			return settingsJson;
		}
	}

	private String withNextApproval(String settingsJson, Instant nextAt) {
		try {
			ObjectNode settings = settingsJson == null || settingsJson.isBlank()
					? objectMapper.createObjectNode()
					: (ObjectNode) objectMapper.readTree(settingsJson);
			settings.put("nextApproveAt", nextAt.toString());
			return objectMapper.writeValueAsString(settings);
		}
		catch (Exception ex) {
			return settingsJson;
		}
	}

	private static String jobTypeOf(String channel) {
		return switch (channel) {
			case "leads" -> LeadSequenceService.JOB;
			case "pinterest" -> "pin";
			case "paid" -> "paid_check";
			default -> "none";
		};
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

	/** Turning a channel off needs no plan, so anyone can always stop it. */
	private void requireActivePlan(Long userId) {
		subscriptionAccess.requireActivePlan(userId, "Choose a plan to run distribute channels.");
	}

	private RelayProduct requireDistributeUnlocked(Long productId) {
		RelayProduct product = productRepository.findByIdAndUserIdForUpdate(productId, currentUserId())
				.orElseThrow(() -> new ResourceNotFoundException("Product not found"));
		if (isDistributeUnlocked(product)) {
			return product;
		}
		throw new BusinessRuleException(
				"Distribute unlocks after the product is built and listed (or stage is distribute).");
	}

	private boolean isDistributeUnlocked(RelayProduct product) {
		RelayProductStage stage = product.getStage();
		if (stage == RelayProductStage.DISTRIBUTE || stage == RelayProductStage.PUBLISH) {
			return true;
		}
		return whopProductRepository.findByProductId(product.getId())
				.map(RelayWhopProduct::getCheckoutUrl)
				.filter(url -> url != null && !url.isBlank())
				.isPresent();
	}

	private void validateNeeds(Long userId, DistributeChannelDef def) {
		for (String need : def.needsAll()) {
			assertNeedSatisfied(userId, need);
		}
		if (def.needsAny().isEmpty()) {
			return;
		}
		List<String> actionable = def.needsAny().stream()
				.filter(s -> !DistributeChannelDef.isComingSoon(s))
				.toList();
		for (String need : actionable) {
			if (isConnected(userId, need)) {
				return;
			}
		}
		if (!actionable.isEmpty()) {
			throw new BusinessRuleException(
					"Connect " + DistributeChannelDef.serviceDisplayName(actionable.get(0))
							+ " in Connections first.");
		}
		String soon = def.needsAny().get(0);
		throw new BusinessRuleException(
				DistributeChannelDef.serviceDisplayName(soon)
						+ " is coming soon in Connections. You can't turn this channel on yet.");
	}

	private void assertNeedSatisfied(Long userId, String serviceId) {
		String key = serviceId.toLowerCase(Locale.ROOT);
		String label = DistributeChannelDef.serviceDisplayName(key);
		if (DistributeChannelDef.isComingSoon(key)) {
			throw new BusinessRuleException(
					label + " is coming soon in Connections. You can't turn this channel on yet.");
		}
		if (!isConnected(userId, key)) {
			throw new BusinessRuleException("Connect " + label + " in Connections first.");
		}
	}

	private boolean isConnected(Long userId, String serviceId) {
		return connectionRepository
				.findFirstByUserIdAndServiceIdIgnoreCaseAndStatusOrderByCreatedAtDesc(
						userId, serviceId, RelayServiceStatus.CONNECTED)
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
