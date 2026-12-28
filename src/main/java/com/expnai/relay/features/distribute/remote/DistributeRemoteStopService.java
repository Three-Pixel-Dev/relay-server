package com.expnai.relay.features.distribute.remote;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import com.expnai.relay.common.exception.BusinessRuleException;
import com.expnai.relay.common.security.CredentialEncryptionService;
import com.expnai.relay.domain.entity.RelayChannel;
import com.expnai.relay.domain.entity.RelayServiceConnection;
import com.expnai.relay.domain.enums.RelayServiceStatus;
import com.expnai.relay.domain.repository.RelayServiceConnectionRepository;
import com.expnai.relay.features.beehiiv.BeehiivClient;
import com.expnai.relay.features.distribute.growth.AffiliateService;
import com.expnai.relay.features.distribute.growth.PaidAdsService;
import com.expnai.relay.features.pinterest.PinterestApiClient;
import com.expnai.relay.features.pinterest.PinterestTokenService;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

import lombok.RequiredArgsConstructor;

/**
 * Stops work a channel left running on an outside service: scheduled beehiiv posts and the
 * Pinterest ad campaign. A failure is written to the channel note so the seller can act by hand.
 */
@Component
@RequiredArgsConstructor
public class DistributeRemoteStopService {

	private static final Logger log = LoggerFactory.getLogger(DistributeRemoteStopService.class);

	private final RelayServiceConnectionRepository connectionRepository;
	private final CredentialEncryptionService credentialEncryptionService;
	private final BeehiivClient beehiivClient;
	private final PinterestTokenService pinterestTokenService;
	private final PinterestApiClient pinterestApiClient;
	private final ObjectMapper objectMapper;
	private final AffiliateService affiliates;

	/** Updates the channel's settings; the caller's transaction saves them. */
	public void stop(RelayChannel channel) {
		String type = channel.getChannelType() != null
				? channel.getChannelType().toLowerCase(Locale.ROOT)
				: "";
		if ("leads".equals(type)) {
			cancelScheduledPosts(channel);
		}
		else if ("paid".equals(type)) {
			pauseCampaign(channel);
		}
		else if ("affiliates".equals(type) && !affiliates.disableOnWhop(channel.getProduct())) {
			// Failing the whole turn-off keeps the card honest: the programme is still paying.
			throw new BusinessRuleException("Whop did not turn affiliates off. Try again, or turn it off in Whop.");
		}
	}

	private void cancelScheduledPosts(RelayChannel channel) {
		Map<String, Object> settings = readMap(channel.getSettingsJson());
		if (!(settings.get("sequencePosts") instanceof List<?> posts) || posts.isEmpty()) {
			return;
		}
		RelayServiceConnection conn = connection(channel, "beehiiv");
		Object publication = settings.get("publicationId");
		String publicationId = conn != null && conn.getExternalAccountId() != null
				? conn.getExternalAccountId()
				: publication != null ? String.valueOf(publication) : null;
		int failed = 0;
		for (Object item : posts) {
			if (!(item instanceof Map<?, ?> raw)) {
				continue;
			}
			@SuppressWarnings("unchecked")
			Map<String, Object> post = (Map<String, Object>) raw;
			Object postId = post.get("postId");
			if (postId == null || "cancelled".equals(post.get("status")) || isPast(post.get("scheduledAt"))) {
				continue;
			}
			try {
				if (conn == null || publicationId == null) {
					throw new IllegalStateException("beehiiv is not connected");
				}
				beehiivClient.deletePost(
						credentialEncryptionService.decrypt(conn.getEncryptedCredential()),
						publicationId,
						String.valueOf(postId));
				post.put("status", "cancelled");
			}
			catch (Exception ex) {
				failed++;
				log.warn("Could not cancel beehiiv post channelId={}: {}", channel.getId(), ex.getMessage());
			}
		}
		if (failed > 0) {
			settings.put("note", "Could not cancel " + failed
					+ " scheduled beehiiv posts. Delete them in beehiiv.");
		}
		channel.setSettingsJson(writeJson(settings));
	}

	public enum PauseOutcome {
		NOT_RUNNING,
		PAUSED,
		NO_CONNECTION,
		TOKEN_INVALID,
		FAILED
	}

	/** Pauses a paid campaign if it may be running, reporting why a pause could not be confirmed. */
	public PauseOutcome pausePaidCampaign(RelayChannel channel) {
		Map<String, Object> settings = readMap(channel.getSettingsJson());
		if (!PaidAdsService.mayBeRunning(settings)) {
			return PauseOutcome.NOT_RUNNING;
		}
		Object campaignId = settings.get("campaignId");
		Object adAccountId = settings.get("adAccountId");
		if (campaignId == null || adAccountId == null) {
			return PauseOutcome.NOT_RUNNING;
		}
		RelayServiceConnection conn = connection(channel, "pinterest");
		if (conn == null) {
			settings.put("pausePending", true);
			settings.put("note", "Could not pause the ad. Pause it in Pinterest Ads now.");
			channel.setSettingsJson(writeJson(settings));
			return PauseOutcome.NO_CONNECTION;
		}
		String access;
		try {
			access = pinterestTokenService.requireAccessToken(conn);
		}
		catch (Exception ex) {
			log.warn("Could not get Pinterest token to pause channelId={}: {}", channel.getId(), ex.getMessage());
			settings.put("pausePending", true);
			settings.put("note", "Could not pause the ad. Pause it in Pinterest Ads now.");
			channel.setSettingsJson(writeJson(settings));
			return isTokenRejected(ex) ? PauseOutcome.TOKEN_INVALID : PauseOutcome.FAILED;
		}
		try {
			pinterestApiClient.pauseCampaign(
					access,
					String.valueOf(adAccountId),
					String.valueOf(campaignId));
			settings.put("campaignStatus", "PAUSED");
			settings.put("pausePending", false);
			settings.put("pausedAt", Instant.now().toString());
			channel.setSettingsJson(writeJson(settings));
			return PauseOutcome.PAUSED;
		}
		catch (Exception ex) {
			log.warn("Could not pause campaign channelId={}: {}", channel.getId(), ex.getMessage());
			settings.put("pausePending", true);
			settings.put("note", "Could not pause the ad. Pause it in Pinterest Ads now.");
			channel.setSettingsJson(writeJson(settings));
			return isTokenRejected(ex) ? PauseOutcome.TOKEN_INVALID : PauseOutcome.FAILED;
		}
	}

	/** Marks a paid channel whose campaign could not be paused before Pinterest was disconnected. */
	public void markDisconnectedWithoutPause(RelayChannel channel) {
		Map<String, Object> settings = readMap(channel.getSettingsJson());
		settings.put("pausePending", true);
		settings.put("note", "Pinterest was disconnected before the ad could be paused. Pause it in Pinterest Ads.");
		channel.setSettingsJson(writeJson(settings));
	}

	/** Pauses a paid campaign; returns false when Pinterest did not confirm the pause. */
	public boolean pausePaid(RelayChannel channel) {
		PauseOutcome outcome = pausePaidCampaign(channel);
		return outcome == PauseOutcome.NOT_RUNNING || outcome == PauseOutcome.PAUSED;
	}

	private static boolean isTokenRejected(Exception ex) {
		String msg = ex.getMessage();
		if (msg == null) {
			return false;
		}
		String lower = msg.toLowerCase(Locale.ROOT);
		return lower.contains("rejected the token")
				|| lower.contains("authorization expired")
				|| lower.contains("authorization failed")
				|| lower.contains("not connected");
	}

	private void pauseCampaign(RelayChannel channel) {
		pausePaid(channel);
	}

	private RelayServiceConnection connection(RelayChannel channel, String service) {
		if (channel.getProduct() == null || channel.getProduct().getUser() == null) {
			return null;
		}
		return connectionRepository
				.findFirstByUserIdAndServiceIdIgnoreCaseAndStatusOrderByCreatedAtDesc(
						channel.getProduct().getUser().getId(), service, RelayServiceStatus.CONNECTED)
				.orElse(null);
	}

	private static boolean isPast(Object scheduledAt) {
		try {
			return scheduledAt != null && Instant.parse(String.valueOf(scheduledAt)).isBefore(Instant.now());
		}
		catch (Exception ex) {
			return false;
		}
	}

	private Map<String, Object> readMap(String json) {
		if (json == null || json.isBlank()) {
			return new LinkedHashMap<>();
		}
		try {
			return objectMapper.readValue(json, new TypeReference<>() {
			});
		}
		catch (Exception ex) {
			return new LinkedHashMap<>();
		}
	}

	private String writeJson(Map<String, Object> map) {
		try {
			return objectMapper.writeValueAsString(map);
		}
		catch (Exception ex) {
			return "{}";
		}
	}
}
