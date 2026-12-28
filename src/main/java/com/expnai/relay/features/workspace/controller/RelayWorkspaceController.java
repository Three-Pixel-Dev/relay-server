package com.expnai.relay.features.workspace.controller;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.expnai.relay.common.exception.BusinessRuleException;
import com.expnai.relay.common.exception.InvalidSessionException;
import com.expnai.relay.common.exception.ResourceNotFoundException;
import com.expnai.relay.common.security.CredentialEncryptionService;
import com.expnai.relay.common.web.ApiResponse;
import com.expnai.relay.domain.entity.RelayChannel;
import com.expnai.relay.domain.entity.RelayGmailMailbox;
import com.expnai.relay.domain.entity.RelayServiceConnection;
import com.expnai.relay.domain.enums.RelayGmailMailboxStatus;
import com.expnai.relay.domain.repository.RelayChannelRepository;
import com.expnai.relay.domain.repository.RelayGmailMailboxRepository;
import com.expnai.relay.domain.entity.RelayUser;
import com.expnai.relay.domain.enums.RelayServiceStatus;
import com.expnai.relay.domain.enums.RelaySubscriptionPlan;
import com.expnai.relay.domain.enums.RelayUserRole;
import com.expnai.relay.domain.repository.RelayServiceConnectionRepository;
import com.expnai.relay.domain.repository.RelayUserRepository;
import com.expnai.relay.features.ai.AiKeyValidationService;
import com.expnai.relay.features.auth.security.RelayUserPrincipal;
import com.expnai.relay.features.distribute.remote.DistributeRemoteStopService;
import com.expnai.relay.features.distribute.remote.DistributeRemoteStopService.PauseOutcome;
import com.expnai.relay.features.subscription.service.SubscriptionAccessService;
import com.expnai.relay.features.whop.service.RelayWhopService;

import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;

@RestController
@RequestMapping("/api/workspace")
@RequiredArgsConstructor
@Tag(name = "Workspace")
public class RelayWorkspaceController {

	private final RelayUserRepository userRepository;
	private final SubscriptionAccessService subscriptionAccess;
	private final RelayServiceConnectionRepository serviceConnectionRepository;
	private final CredentialEncryptionService credentialEncryptionService;
	private final RelayWhopService whopService;
	private final AiKeyValidationService aiKeyValidationService;
	private final RelayGmailMailboxRepository gmailMailboxRepository;
	private final DistributeRemoteStopService remoteStopService;
	private final RelayChannelRepository channelRepository;

	@GetMapping
	@Transactional(readOnly = true)
	public ApiResponse<Map<String, Object>> getWorkspace() {
		RelayUser user = requireCurrentUser();
		return ApiResponse.ok("Workspace loaded", buildWorkspaceMap(user));
	}

	@PostMapping("/onboard")
	@Transactional
	public ApiResponse<Map<String, Object>> markOnboarded() {
		RelayUser user = requireCurrentUser();
		user.setOnboardSeen(true);
		userRepository.save(user);
		return ApiResponse.ok("Onboard marked", buildWorkspaceMap(user));
	}

	@PostMapping("/services/{id}/connect")
	@Transactional
	public ApiResponse<Map<String, Object>> connectService(
			@PathVariable("id") String serviceId,
			@RequestBody(required = false) Map<String, String> body) {
		RelayUser user = requireCurrentUser();
		if ("gmail".equalsIgnoreCase(serviceId)) {
			throw new BusinessRuleException("Connect Gmail with Google sign-in (POST /api/gmail/oauth/start).");
		}
		String label = body != null && body.get("label") != null ? body.get("label") : "Connected";
		String credential = body != null ? body.get("credential") : null;

		RelayServiceConnection conn = serviceConnectionRepository
				.findFirstByUserIdAndServiceIdIgnoreCaseOrderByCreatedAtDesc(user.getId(), serviceId)
				.orElseGet(() -> {
					RelayServiceConnection c = new RelayServiceConnection();
					c.setUser(user);
					c.setServiceId(serviceId);
					return c;
				});

		conn.setLabel(label);
		conn.setStatus(RelayServiceStatus.CONNECTED);
		if ("whop".equalsIgnoreCase(serviceId)) {
			whopService.connect(conn, credential);
		}
		else if (isAiKeyService(serviceId)) {
			aiKeyValidationService.validateKey(serviceId, credential);
			conn.setEncryptedCredential(credentialEncryptionService.encrypt(credential.trim()));
		}
		else if (credential != null && !credential.isBlank()) {
			conn.setEncryptedCredential(credentialEncryptionService.encrypt(credential.trim()));
		}
		serviceConnectionRepository.save(conn);

		return ApiResponse.ok("Service connected", buildWorkspaceMap(user));
	}

	@DeleteMapping("/services/{id}")
	@Transactional
	public ApiResponse<Map<String, Object>> disconnectService(@PathVariable("id") String serviceId) {
		RelayUser user = requireCurrentUser();
		if ("gmail".equalsIgnoreCase(serviceId)) {
			disconnectGmailMailboxes(user);
			return ApiResponse.ok("Service disconnected", buildWorkspaceMap(user));
		}
		if ("pinterest".equalsIgnoreCase(serviceId)) {
			pausePaidCampaigns(user);
		}
		serviceConnectionRepository
				.findFirstByUserIdAndServiceIdIgnoreCaseOrderByCreatedAtDesc(user.getId(), serviceId)
				.ifPresent(conn -> {
					if ("whop".equalsIgnoreCase(serviceId)) {
						whopService.disconnect(conn);
					}
					conn.setStatus(RelayServiceStatus.DISCONNECTED);
					conn.setEncryptedCredential(null);
					serviceConnectionRepository.save(conn);
				});

		return ApiResponse.ok("Service disconnected", buildWorkspaceMap(user));
	}

	/** Pauses every paid campaign of this user before the token is cleared. */
	private void pausePaidCampaigns(RelayUser user) {
		for (RelayChannel channel : channelRepository
				.findByProductUserIdAndChannelTypeIgnoreCase(user.getId(), "paid")) {
			PauseOutcome outcome = remoteStopService.pausePaidCampaign(channel);
			if (outcome == PauseOutcome.NOT_RUNNING) {
				continue;
			}
			if (outcome == PauseOutcome.TOKEN_INVALID || outcome == PauseOutcome.NO_CONNECTION) {
				remoteStopService.markDisconnectedWithoutPause(channel);
				channelRepository.save(channel);
				continue;
			}
			if (outcome == PauseOutcome.FAILED) {
				channelRepository.save(channel);
				throw new BusinessRuleException(
						"Could not pause the paid ad. Pause it in Pinterest Ads, then disconnect again.");
			}
			channelRepository.save(channel);
		}
	}

	private boolean isAiKeyService(String serviceId) {
		if (serviceId == null) {
			return false;
		}
		return switch (serviceId.trim().toLowerCase()) {
			case "llm", "gemini", "google", "google-ai", "img", "image", "gemini-image",
					"higgsfield", "hf", "elevenlabs", "eleven", "beehiiv" -> true;
			default -> false;
		};
	}

	private void disconnectGmailMailboxes(RelayUser user) {
		for (RelayGmailMailbox mailbox : gmailMailboxRepository.findByUserIdOrderByCreatedAtAsc(user.getId())) {
			if (mailbox.getStatus() == RelayGmailMailboxStatus.DISCONNECTED) {
				continue;
			}
			mailbox.setStatus(RelayGmailMailboxStatus.DISCONNECTED);
			mailbox.setEncryptedAccessToken(null);
			mailbox.setEncryptedRefreshToken(null);
			mailbox.setAccessTokenExpiresAt(null);
			mailbox.setHistoryId(null);
			gmailMailboxRepository.save(mailbox);
		}
	}

	private RelayUser requireCurrentUser() {
		Authentication auth = SecurityContextHolder.getContext().getAuthentication();
		if (auth == null || !(auth.getPrincipal() instanceof RelayUserPrincipal principal)) {
			throw new InvalidSessionException("Authentication required.");
		}
		return userRepository.findById(principal.getId())
				.orElseThrow(() -> new ResourceNotFoundException("User not found."));
	}

	private Map<String, Object> buildWorkspaceMap(RelayUser user) {
		Map<String, Object> out = new LinkedHashMap<>();

		String subPlan = subscriptionAccess.activePlan(user.getId())
				.map(sub -> sub.getPlan() == RelaySubscriptionPlan.YEARLY ? "yearly" : "six_months")
				.orElse(null);
		out.put("sub", subPlan);
		out.put("role", user.getRole() == RelayUserRole.ADMIN ? "admin" : "user");
		out.put("seen", Map.of("onboard", user.isOnboardSeen()));

		Map<String, Object> services = new LinkedHashMap<>();
		List<RelayServiceConnection> connections = serviceConnectionRepository.findByUserIdOrderByCreatedAtAsc(user.getId());
		for (RelayServiceConnection conn : connections) {
			if (conn.getStatus() == RelayServiceStatus.CONNECTED && !"gmail".equalsIgnoreCase(conn.getServiceId())) {
				services.put(conn.getServiceId(), Map.of(
						"status", "connected",
						"label", conn.getLabel() != null ? conn.getLabel() : "Connected",
						"t", "Connected"));
			}
		}
		gmailMailboxRepository.findByUserIdOrderByCreatedAtAsc(user.getId()).stream()
				.filter(m -> m.getStatus() == RelayGmailMailboxStatus.CONNECTED)
				.findFirst()
				.ifPresent(m -> services.put("gmail", Map.of(
						"status", "connected",
						"label", m.getEmail(),
						"t", "Connected")));
		out.put("services", services);
		return out;
	}
}
