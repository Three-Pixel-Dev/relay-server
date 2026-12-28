package com.expnai.relay.features.distribute.remote;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.OutputStream;
import java.lang.reflect.Constructor;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import com.expnai.relay.common.exception.BusinessRuleException;
import com.expnai.relay.common.exception.ResourceNotFoundException;
import com.expnai.relay.common.security.CredentialEncryptionService;
import com.expnai.relay.domain.entity.RelayChannel;
import com.expnai.relay.domain.entity.RelayProduct;
import com.expnai.relay.domain.entity.RelayServiceConnection;
import com.expnai.relay.domain.entity.RelayUser;
import com.expnai.relay.domain.enums.RelayServiceStatus;
import com.expnai.relay.domain.repository.RelayAiUsageEventRepository;
import com.expnai.relay.domain.repository.RelayBrandRepository;
import com.expnai.relay.domain.repository.RelayChannelRepository;
import com.expnai.relay.domain.repository.RelayCitationRepository;
import com.expnai.relay.domain.repository.RelayGmailMailboxRepository;
import com.expnai.relay.domain.repository.RelayPassageRepository;
import com.expnai.relay.domain.repository.RelayPocketRepository;
import com.expnai.relay.domain.repository.RelayProductFileRepository;
import com.expnai.relay.domain.repository.RelayProductRepository;
import com.expnai.relay.domain.repository.RelaySectionRepository;
import com.expnai.relay.domain.repository.RelayServiceConnectionRepository;
import com.expnai.relay.domain.repository.RelaySourceProfileRepository;
import com.expnai.relay.domain.repository.RelaySourceRepository;
import com.expnai.relay.domain.repository.RelayThreadMessageRepository;
import com.expnai.relay.domain.repository.RelayUserRepository;
import com.expnai.relay.features.ai.AiKeyValidationService;
import com.expnai.relay.features.auth.security.RelayUserPrincipal;
import com.expnai.relay.features.beehiiv.BeehiivClient;
import com.expnai.relay.features.distribute.growth.AffiliateService;
import com.expnai.relay.features.distribute.remote.DistributeRemoteStopService.PauseOutcome;
import com.expnai.relay.features.pinterest.PinterestApiClient;
import com.expnai.relay.features.pinterest.PinterestTokenService;
import com.expnai.relay.features.pinterest.config.PinterestProperties;
import com.expnai.relay.features.pinterest.oauth.PinterestOAuthService;
import com.expnai.relay.features.product.serviceImpl.RelayProductServiceImpl;
import com.expnai.relay.features.product.storage.FileStorageService;
import com.expnai.relay.features.subscription.service.SubscriptionAccessService;
import com.expnai.relay.features.whop.service.RelayWhopService;
import com.expnai.relay.features.workspace.controller.RelayWorkspaceController;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;

class PaidDisconnectAndDeleteTest {

	private final ObjectMapper mapper = new ObjectMapper();
	private RelayUserRepository userRepo;
	private RelayProductRepository productRepo;
	private RelayChannelRepository channelRepo;
	private RelayServiceConnectionRepository connRepo;
	private PinterestTokenService tokenService;
	private PinterestApiClient pinterest;
	private DistributeRemoteStopService stopService;
	private RelayWorkspaceController workspaceController;
	private RelayProductServiceImpl productService;

	private RelayUser user;
	private RelayProduct product;
	private RelayServiceConnection pinConn;

	@BeforeEach
	void setUp() throws Exception {
		userRepo = mock(RelayUserRepository.class);
		productRepo = mock(RelayProductRepository.class);
		channelRepo = mock(RelayChannelRepository.class);
		connRepo = mock(RelayServiceConnectionRepository.class);
		tokenService = mock(PinterestTokenService.class);
		pinterest = mock(PinterestApiClient.class);

		stopService = new DistributeRemoteStopService(
				connRepo,
				mock(CredentialEncryptionService.class),
				mock(BeehiivClient.class),
				tokenService,
				pinterest,
				mapper,
				mock(AffiliateService.class));

		SubscriptionAccessService subAccess = mock(SubscriptionAccessService.class);
		when(subAccess.activePlan(7L)).thenReturn(Optional.empty());
		RelayGmailMailboxRepository gmailRepo = mock(RelayGmailMailboxRepository.class);
		when(gmailRepo.findByUserIdOrderByCreatedAtAsc(7L)).thenReturn(List.of());

		workspaceController = new RelayWorkspaceController(
				userRepo, subAccess, connRepo, mock(CredentialEncryptionService.class),
				mock(RelayWhopService.class), mock(AiKeyValidationService.class),
				gmailRepo, stopService, channelRepo);

		productService = buildProductService();

		user = new RelayUser();
		user.setId(7L);
		user.setEmail("seller@example.com");
		user.setEnable(true);
		RelayUserPrincipal principal = new RelayUserPrincipal(user);
		SecurityContextHolder.getContext().setAuthentication(
				new UsernamePasswordAuthenticationToken(principal, null, principal.getAuthorities()));
		when(userRepo.findById(7L)).thenReturn(Optional.of(user));

		product = new RelayProduct();
		product.setId(5L);
		product.setUser(user);
		when(productRepo.findByIdAndUserId(5L, 7L)).thenReturn(Optional.of(product));
		when(productRepo.findByIdAndUserIdForUpdate(5L, 7L)).thenReturn(Optional.of(product));

		pinConn = new RelayServiceConnection();
		pinConn.setUser(user);
		pinConn.setServiceId("pinterest");
		pinConn.setStatus(RelayServiceStatus.CONNECTED);
		when(connRepo.findFirstByUserIdAndServiceIdIgnoreCaseOrderByCreatedAtDesc(7L, "pinterest"))
				.thenReturn(Optional.of(pinConn));
		when(connRepo.findFirstByUserIdAndServiceIdIgnoreCaseAndStatusOrderByCreatedAtDesc(
				7L, "pinterest", RelayServiceStatus.CONNECTED)).thenReturn(Optional.of(pinConn));
		when(connRepo.findByUserIdOrderByCreatedAtAsc(7L)).thenReturn(List.of());
		when(tokenService.requireAccessToken(pinConn)).thenReturn("tok");
	}

	@AfterEach
	void clear() {
		SecurityContextHolder.clearContext();
	}

	private RelayProductServiceImpl buildProductService() throws Exception {
		Constructor<?> ctor = RelayProductServiceImpl.class.getDeclaredConstructors()[0];
		Class<?>[] types = ctor.getParameterTypes();
		Object[] args = new Object[types.length];
		for (int i = 0; i < types.length; i++) {
			if (types[i] == RelayProductRepository.class) args[i] = productRepo;
			else if (types[i] == RelayChannelRepository.class) args[i] = channelRepo;
			else if (types[i] == DistributeRemoteStopService.class) args[i] = stopService;
			else if (types[i] == RelayAiUsageEventRepository.class) args[i] = mock(RelayAiUsageEventRepository.class);
			else if (types[i] == RelayProductFileRepository.class) args[i] = mock(RelayProductFileRepository.class);
			else if (types[i] == RelayBrandRepository.class) args[i] = mock(RelayBrandRepository.class);
			else if (types[i] == RelayCitationRepository.class) args[i] = mock(RelayCitationRepository.class);
			else if (types[i] == RelaySectionRepository.class) args[i] = mock(RelaySectionRepository.class);
			else if (types[i] == RelayPocketRepository.class) args[i] = mock(RelayPocketRepository.class);
			else if (types[i] == RelayPassageRepository.class) args[i] = mock(RelayPassageRepository.class);
			else if (types[i] == RelaySourceProfileRepository.class) args[i] = mock(RelaySourceProfileRepository.class);
			else if (types[i] == FileStorageService.class) args[i] = mock(FileStorageService.class);
			else if (types[i] == RelaySourceRepository.class) {
				RelaySourceRepository r = mock(RelaySourceRepository.class);
				when(r.findByProductIdOrderByCreatedAtAsc(5L)).thenReturn(List.of());
				args[i] = r;
			}
			else if (types[i] == RelayThreadMessageRepository.class) {
				RelayThreadMessageRepository r = mock(RelayThreadMessageRepository.class);
				when(r.findByProductIdOrderByCreatedAtAscIdAsc(5L)).thenReturn(List.of());
				args[i] = r;
			}
		}
		return (RelayProductServiceImpl) ctor.newInstance(args);
	}

	private RelayChannel paidChannel(String settingsJson) {
		RelayChannel ch = new RelayChannel();
		ch.setId(11L);
		ch.setProduct(product);
		ch.setChannelType("paid");
		ch.setEnabled(true);
		ch.setSettingsJson(settingsJson);
		return ch;
	}

	@Test
	void disconnectAllowsWithoutPinterestCallWhenNothingMayBeRunning() {
		RelayChannel paused = paidChannel("{\"adAccountId\":\"acc-1\",\"campaignId\":\"c-1\",\"campaignStatus\":\"PAUSED\"}");
		when(channelRepo.findByProductUserIdAndChannelTypeIgnoreCase(7L, "paid")).thenReturn(List.of(paused));

		workspaceController.disconnectService("pinterest");

		verify(channelRepo).findByProductUserIdAndChannelTypeIgnoreCase(7L, "paid");
		verify(channelRepo, never()).findByChannelTypeIgnoreCase(anyString());
		verify(pinterest, never()).pauseCampaign(anyString(), anyString(), anyString());
		assertEquals(RelayServiceStatus.DISCONNECTED, pinConn.getStatus());
	}

	@Test
	void disconnectAllowsWhenTokenRejectedAndLeavesNoteWithPausePending() throws Exception {
		RelayChannel active = paidChannel("{\"adAccountId\":\"acc-1\",\"campaignId\":\"c-1\",\"campaignStatus\":\"ACTIVE\"}");
		when(channelRepo.findByProductUserIdAndChannelTypeIgnoreCase(7L, "paid")).thenReturn(List.of(active));
		doThrow(new BusinessRuleException("Pinterest rejected the token. Reconnect in Connections."))
				.when(pinterest).pauseCampaign("tok", "acc-1", "c-1");

		workspaceController.disconnectService("pinterest");

		assertEquals(RelayServiceStatus.DISCONNECTED, pinConn.getStatus());
		Map<String, Object> saved = mapper.readValue(active.getSettingsJson(), new TypeReference<>() {
		});
		assertEquals(true, saved.get("pausePending"));
		assertEquals("Pinterest was disconnected before the ad could be paused. Pause it in Pinterest Ads.",
				saved.get("note"));
	}

	@Test
	void disconnectRefusesOnNonAuthPauseFailure() {
		RelayChannel active = paidChannel("{\"adAccountId\":\"acc-1\",\"campaignId\":\"c-1\",\"campaignStatus\":\"ACTIVE\"}");
		when(channelRepo.findByProductUserIdAndChannelTypeIgnoreCase(7L, "paid")).thenReturn(List.of(active));
		doThrow(new BusinessRuleException("Pinterest API error (HTTP 500)."))
				.when(pinterest).pauseCampaign("tok", "acc-1", "c-1");

		assertThrows(BusinessRuleException.class, () -> workspaceController.disconnectService("pinterest"));
		assertEquals(RelayServiceStatus.CONNECTED, pinConn.getStatus());
	}

	@Test
	void deleteRefusesWithReconnectMessageWhenNoUsableConnectionAndAdMayBeRunning() {
		RelayChannel active = paidChannel("{\"adAccountId\":\"acc-1\",\"campaignId\":\"c-1\",\"campaignStatus\":\"ACTIVE\"}");
		when(channelRepo.findByProductIdAndChannelTypeIgnoreCase(5L, "paid")).thenReturn(Optional.of(active));
		when(connRepo.findFirstByUserIdAndServiceIdIgnoreCaseAndStatusOrderByCreatedAtDesc(
				7L, "pinterest", RelayServiceStatus.CONNECTED)).thenReturn(Optional.empty());

		BusinessRuleException ex = assertThrows(BusinessRuleException.class, () -> productService.deleteProduct(5L));

		assertEquals("Reconnect Pinterest, then delete again, so we can stop the ad.", ex.getMessage());
		verify(productRepo, never()).save(any());
	}

	@Test
	void deletePausesRunningCampaignThenDeletesProduct() {
		RelayChannel active = paidChannel("{\"adAccountId\":\"acc-1\",\"campaignId\":\"c-1\",\"campaignStatus\":\"ACTIVE\"}");
		when(channelRepo.findByProductIdAndChannelTypeIgnoreCase(5L, "paid")).thenReturn(Optional.of(active));

		productService.deleteProduct(5L);

		verify(pinterest).pauseCampaign("tok", "acc-1", "c-1");
		verify(channelRepo).save(active);
		assertFalse(active.isEnabled());
		assertTrue(active.getSettingsJson().contains("\"campaignStatus\":\"PAUSED\""));
	}

	@Test
	void disconnectRefusesWhenTokenRefreshFailsDueToNetworkOr5xxAndAllowsWhenRejected() throws Exception {
		HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		int port = server.getAddress().getPort();
		int[] statusToReturn = { 503 };
		server.createContext("/oauth/token", ex -> {
			byte[] bytes = "{\"error\":\"server_error\"}".getBytes(StandardCharsets.UTF_8);
			ex.getResponseHeaders().set("Content-Type", "application/json");
			ex.sendResponseHeaders(statusToReturn[0], bytes.length);
			try (OutputStream os = ex.getResponseBody()) {
				os.write(bytes);
			}
		});
		server.start();
		try {
			PinterestProperties props = new PinterestProperties();
			props.setApiBaseUrl("http://127.0.0.1:" + port);
			props.setOauthClientId("cid");
			props.setOauthClientSecret("csec");
			props.setOauthRedirectUri("https://app.example.com/cb");
			PinterestOAuthService oauth = new PinterestOAuthService(props, mapper);

			CredentialEncryptionService crypto = mock(CredentialEncryptionService.class);
			String expiredJson = mapper.writeValueAsString(Map.of(
					"accessToken", "old-tok",
					"refreshToken", "ref-tok",
					"expiresAt", Instant.now().minusSeconds(600).toString()));
			pinConn.setEncryptedCredential("enc");
			when(crypto.decrypt("enc")).thenReturn(expiredJson);

			PinterestTokenService realTokens = new PinterestTokenService(crypto, connRepo, oauth, mapper);
			DistributeRemoteStopService realStop = new DistributeRemoteStopService(
					connRepo, crypto, mock(BeehiivClient.class), realTokens, pinterest, mapper,
					mock(AffiliateService.class));

			// 1. 5xx during refresh -> FAILED (not TOKEN_INVALID), so disconnect refuses
			RelayChannel active1 = paidChannel("{\"adAccountId\":\"acc-1\",\"campaignId\":\"c-1\",\"campaignStatus\":\"ACTIVE\"}");
			assertEquals(PauseOutcome.FAILED, realStop.pausePaidCampaign(active1));

			// 2. exchangeCode still shows the same user-facing message on 5xx
			BusinessRuleException codeEx = assertThrows(BusinessRuleException.class, () -> oauth.exchangeCode("code"));
			assertEquals("Pinterest authorization failed. Please try connecting again.", codeEx.getMessage());

			// 3. 401/400 rejected refresh -> TOKEN_INVALID
			statusToReturn[0] = 401;
			RelayChannel active2 = paidChannel("{\"adAccountId\":\"acc-1\",\"campaignId\":\"c-1\",\"campaignStatus\":\"ACTIVE\"}");
			assertEquals(PauseOutcome.TOKEN_INVALID, realStop.pausePaidCampaign(active2));

			// 4. Network failure (server stopped) -> FAILED
			server.stop(0);
			RelayChannel active3 = paidChannel("{\"adAccountId\":\"acc-1\",\"campaignId\":\"c-1\",\"campaignStatus\":\"ACTIVE\"}");
			assertEquals(PauseOutcome.FAILED, realStop.pausePaidCampaign(active3));
		}
		finally {
			server.stop(0);
		}
	}

	@Test
	void disconnectRefusesOnTransientTokenFailureAndAllowsOnExpiredToken() throws Exception {
		RelayChannel active = paidChannel("{\"adAccountId\":\"acc-1\",\"campaignId\":\"c-1\",\"campaignStatus\":\"ACTIVE\"}");
		when(channelRepo.findByProductUserIdAndChannelTypeIgnoreCase(7L, "paid")).thenReturn(List.of(active));
		doThrow(new BusinessRuleException("Could not reach Pinterest right now. Try again in a moment."))
				.when(tokenService).requireAccessToken(pinConn);

		assertThrows(BusinessRuleException.class, () -> workspaceController.disconnectService("pinterest"));
		assertEquals(RelayServiceStatus.CONNECTED, pinConn.getStatus());

		doThrow(new BusinessRuleException("Pinterest authorization expired. Reconnect in Connections."))
				.when(tokenService).requireAccessToken(pinConn);
		workspaceController.disconnectService("pinterest");
		assertEquals(RelayServiceStatus.DISCONNECTED, pinConn.getStatus());
	}

	@Test
	void deleteLocksProductFirstAndDisablesPaidChannelEvenWhenNotRunning() {
		RelayChannel idle = paidChannel("{\"campaignStatus\":\"NOT_STARTED\"}");
		when(channelRepo.findByProductIdAndChannelTypeIgnoreCase(5L, "paid")).thenReturn(Optional.of(idle));

		productService.deleteProduct(5L);

		InOrder order = inOrder(productRepo, channelRepo);
		order.verify(productRepo).findByIdAndUserIdForUpdate(5L, 7L);
		order.verify(channelRepo).findByProductIdAndChannelTypeIgnoreCase(5L, "paid");
		order.verify(channelRepo).save(idle);
		assertFalse(idle.isEnabled());
		verify(pinterest, never()).pauseCampaign(anyString(), anyString(), anyString());

		// Missing or unowned product throws the same ResourceNotFoundException
		when(productRepo.findByIdAndUserIdForUpdate(999L, 7L)).thenReturn(Optional.empty());
		ResourceNotFoundException ex = assertThrows(ResourceNotFoundException.class,
				() -> productService.deleteProduct(999L));
		assertEquals("Product not found", ex.getMessage());
	}
}
