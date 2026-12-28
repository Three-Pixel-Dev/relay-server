package com.expnai.relay.features.distribute.growth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.InOrder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

import com.expnai.relay.common.exception.BusinessRuleException;
import com.expnai.relay.domain.entity.RelayBatch;
import com.expnai.relay.domain.entity.RelayChannel;
import com.expnai.relay.domain.entity.RelayProduct;
import com.expnai.relay.domain.entity.RelayServiceConnection;
import com.expnai.relay.domain.entity.RelayUser;
import com.expnai.relay.domain.enums.RelayServiceStatus;
import com.expnai.relay.domain.repository.RelayBatchRepository;
import com.expnai.relay.domain.repository.RelayChannelRepository;
import com.expnai.relay.domain.repository.RelayProductRepository;
import com.expnai.relay.domain.repository.RelayServiceConnectionRepository;
import com.expnai.relay.features.distribute.worker.DistributeOutboundWorker;
import com.expnai.relay.features.pinterest.PinterestApiClient;
import com.expnai.relay.features.pinterest.PinterestApiClient.AdAccount;
import com.expnai.relay.features.pinterest.PinterestApiClient.AdReview;
import com.expnai.relay.features.pinterest.PinterestApiClient.PinResult;
import com.expnai.relay.features.pinterest.PinterestTokenService;
import com.expnai.relay.features.pinterest.config.PinterestProperties;
import com.expnai.relay.features.product.storage.FileStorageService;
import com.expnai.relay.features.subscription.service.SubscriptionAccessService;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

class PaidAdsServiceTest {

	@TempDir
	Path tempDir;

	private RelayChannelRepository channels;
	private RelayProductRepository products;
	private RelayServiceConnectionRepository connections;
	private PinterestTokenService tokens;
	private PinterestApiClient pinterest;
	private PinterestProperties properties;
	private PinScheduleService pins;
	private DistributeProductReader reader;
	private DistributeLinks links;
	private FileStorageService storage;
	private SubscriptionAccessService subscriptionAccess;
	private TrackingTxManager txManager;
	private final ObjectMapper mapper = new ObjectMapper();
	private PaidAdsService service;

	private final AtomicReference<String> storedJson = new AtomicReference<>("{}");
	private final AtomicBoolean storedEnabled = new AtomicBoolean(true);
	private final List<String> savedSnapshots = new ArrayList<>();

	/** Fake PlatformTransactionManager that tracks whether a transaction is active. */
	static class TrackingTxManager implements PlatformTransactionManager {
		private final AtomicInteger depth = new AtomicInteger();

		boolean isActive() {
			return depth.get() > 0;
		}

		@Override
		public TransactionStatus getTransaction(TransactionDefinition definition) {
			depth.incrementAndGet();
			return new SimpleTransactionStatus();
		}

		@Override
		public void commit(TransactionStatus status) {
			depth.decrementAndGet();
		}

		@Override
		public void rollback(TransactionStatus status) {
			depth.decrementAndGet();
		}
	}

	/** Product that throws if getUser() is called outside an active transaction (simulating lazy loading). */
	private RelayProduct lazyProduct() {
		RelayUser user = new RelayUser();
		user.setId(7L);
		RelayProduct product = new RelayProduct() {
			@Override
			public RelayUser getUser() {
				if (!txManager.isActive()) {
					throw new IllegalStateException("LazyInitializationException: getUser() outside tx");
				}
				return super.getUser();
			}
		};
		product.setId(5L);
		product.setName("Guide");
		product.setUser(user);
		return product;
	}

	private RelayChannel freshChannel() {
		RelayProduct product = lazyProduct();
		RelayChannel ch = new RelayChannel() {
			@Override
			public RelayProduct getProduct() {
				if (!txManager.isActive()) {
					throw new IllegalStateException("LazyInitializationException: getProduct() outside tx");
				}
				return super.getProduct();
			}
		};
		ch.setId(11L);
		ch.setProduct(product);
		ch.setChannelType("paid");
		ch.setEnabled(storedEnabled.get());
		ch.setSettingsJson(storedJson.get());
		return ch;
	}

	@BeforeEach
	void setUp() throws Exception {
		txManager = new TrackingTxManager();
		channels = mock(RelayChannelRepository.class);
		products = mock(RelayProductRepository.class);
		connections = mock(RelayServiceConnectionRepository.class);
		tokens = mock(PinterestTokenService.class);
		pinterest = mock(PinterestApiClient.class);
		properties = new PinterestProperties();
		pins = mock(PinScheduleService.class);
		reader = mock(DistributeProductReader.class);
		links = new DistributeLinks("https://app.example.com", "https://api.example.com");
		storage = mock(FileStorageService.class);
		subscriptionAccess = mock(SubscriptionAccessService.class);

		service = new PaidAdsService(channels, products, connections, tokens, pinterest, properties,
				pins, reader, links, storage, subscriptionAccess, txManager, mapper);

		Path img = tempDir.resolve("cover.png");
		Files.write(img, new byte[] { 1, 2, 3 });
		when(storage.resolvePath("products/5/cover.png")).thenReturn(img);

		when(channels.findProductIdById(11L)).thenReturn(Optional.of(5L));
		when(channels.findById(11L)).thenAnswer(inv -> Optional.of(freshChannel()));
		when(channels.findByChannelTypeIgnoreCase("paid")).thenAnswer(inv -> List.of(freshChannel()));
		when(channels.save(any(RelayChannel.class))).thenAnswer(inv -> {
			assertTrue(txManager.isActive(), "channel save must happen inside a transaction");
			RelayChannel saved = inv.getArgument(0);
			assertEquals(storedEnabled.get(), saved.isEnabled(), "must never overwrite enabled with stale value");
			storedJson.set(saved.getSettingsJson());
			savedSnapshots.add(saved.getSettingsJson());
			return saved;
		});
		when(products.findByIdForUpdate(5L)).thenAnswer(inv -> {
			assertTrue(txManager.isActive(), "findByIdForUpdate must happen inside a transaction");
			return Optional.of(lazyProduct());
		});

		RelayServiceConnection conn = new RelayServiceConnection();
		when(connections.findFirstByUserIdAndServiceIdIgnoreCaseAndStatusOrderByCreatedAtDesc(
				7L, "pinterest", RelayServiceStatus.CONNECTED)).thenReturn(Optional.of(conn));
		when(tokens.requireAccessToken(conn)).thenReturn("tok");
		when(subscriptionAccess.hasActivePlan(7L)).thenReturn(true);

		when(reader.title(any())).thenReturn("Calm Walks");
		when(pins.images(any())).thenReturn(List.of(new PinScheduleService.Image("products/5/cover.png", "T", "C")));
		RelayChannel pinCh = new RelayChannel();
		pinCh.setSettingsJson("{\"boards\":[{\"id\":\"b-1\",\"name\":\"Product pages\"}]}");
		when(reader.channel(5L, "pinterest")).thenReturn(pinCh);
		when(pins.boardIds(pinCh)).thenReturn(List.of("b-1"));

		when(pinterest.listAdAccounts("tok")).thenAnswer(inv -> {
			assertFalse(txManager.isActive(), "listAdAccounts must not run inside a tx");
			return List.of(new AdAccount("acc-1", "Main USD", "USD", List.of("OWNER")));
		});
		when(pinterest.billingProfiles("tok", "acc-1")).thenAnswer(inv -> {
			assertFalse(txManager.isActive(), "billingProfiles must not run inside a tx");
			return List.of(Map.of("id", "bp-1", "status", "VALID"));
		});
		when(pinterest.listCampaigns("tok", "acc-1")).thenAnswer(inv -> {
			assertFalse(txManager.isActive(), "listCampaigns must not run inside a tx");
			return List.of();
		});
		when(pinterest.createCappedCampaign("tok", "acc-1", "RelayGuy paid test 5", 50_000_000L)).thenAnswer(inv -> {
			assertFalse(txManager.isActive(), "createCappedCampaign must not run inside a tx");
			assertEquals("acc-1", settings().get("adAccountId"), "adAccountId must be saved before campaign create");
			return "camp-1";
		});
		when(pinterest.createImagePin(eq("tok"), eq("b-1"), eq("Calm Walks"), eq("Calm Walks"),
				anyString(), any(), eq("image/png"))).thenAnswer(inv -> {
					assertFalse(txManager.isActive(), "createImagePin must not run inside a tx");
					assertEquals("camp-1", settings().get("campaignId"), "campaignId must be saved before pin create");
					String link = inv.getArgument(4);
					assertEquals("https://app.example.com/p/5?src=paid&utm_source=pinterest&utm_medium=paid&utm_campaign=paid-test",
							link);
					return new PinResult("pin-1");
				});
		when(pinterest.createAdGroup("tok", "acc-1", "camp-1", "RelayGuy paid test 5", 5_000_000L)).thenAnswer(inv -> {
			assertFalse(txManager.isActive(), "createAdGroup must not run inside a tx");
			assertEquals("pin-1", settings().get("adPinId"), "adPinId must be saved before ad group create");
			return "ag-1";
		});
		when(pinterest.createAd("tok", "acc-1", "ag-1", "pin-1",
				"https://app.example.com/p/5?src=paid&utm_source=pinterest&utm_medium=paid&utm_campaign=paid-test"))
				.thenAnswer(inv -> {
					assertFalse(txManager.isActive(), "createAd must not run inside a tx");
					assertEquals("ag-1", settings().get("adGroupId"), "adGroupId must be saved before ad create");
					return "ad-1";
				});
		doAnswer(inv -> {
			assertFalse(txManager.isActive(), "enableCampaign must not run inside a tx");
			assertEquals("ad-1", settings().get("adId"), "adId must be saved before enable");
			assertEquals("STARTING", settings().get("campaignStatus"), "STARTING must be saved before enable");
			return null;
		}).when(pinterest).enableCampaign("tok", "acc-1", "camp-1");
		doAnswer(inv -> {
			assertFalse(txManager.isActive(), "pauseCampaign must not run inside a tx");
			return null;
		}).when(pinterest).pauseCampaign(anyString(), anyString(), anyString());
	}

	private Map<String, Object> settings() throws Exception {
		return mapper.readValue(storedJson.get(), new TypeReference<>() {
		});
	}

	private void setSettings(Map<String, Object> map) throws Exception {
		storedJson.set(mapper.writeValueAsString(map));
	}

	@Test
	void fullStartRunsOutsideTxSavesEachIdSeparatelyAndClearsStartingAndPausePending() throws Exception {
		setSettings(Map.of(
				"startingAt", Instant.now().toString(),
				"pausePending", true));

		String note = service.activate(11L);

		Map<String, Object> s = settings();
		assertEquals("acc-1", s.get("adAccountId"));
		assertEquals("Main USD", s.get("adAccountName"));
		assertEquals("camp-1", s.get("campaignId"));
		assertEquals("pin-1", s.get("adPinId"));
		assertEquals("ag-1", s.get("adGroupId"));
		assertEquals("ad-1", s.get("adId"));
		assertEquals("ACTIVE", s.get("campaignStatus"));
		assertEquals(false, s.get("pausePending"));
		assertNull(s.get("startingAt"));
		assertNotNull(s.get("activatedAt"));
		assertTrue(note.contains("sent to Pinterest for review"));
		// productPage without paid helper keeps no UTM (A15)
		assertEquals("https://app.example.com/p/5?src=pinterest", links.productPage(5L, "pinterest"));
	}

	@Test
	void retryAfterEachFailingStepNeverCreatesASecondCampaign() throws Exception {
		setSettings(Map.of("startingAt", Instant.now().toString()));
		// Step 1: fail on pin creation after campaign is saved
		when(pinterest.createImagePin(anyString(), anyString(), anyString(), anyString(), anyString(), any(), anyString()))
				.thenThrow(new BusinessRuleException("pin upload failed"))
				.thenReturn(new PinResult("pin-1"));
		service.activate(11L);
		assertEquals("camp-1", settings().get("campaignId"));
		assertEquals("FAILED", settings().get("campaignStatus"));
		assertNull(settings().get("startingAt"));

		// Step 2: fail on ad group creation
		when(pinterest.createAdGroup(anyString(), anyString(), anyString(), anyString(), anyLong()))
				.thenThrow(new BusinessRuleException("ad group failed"))
				.thenReturn("ag-1");
		service.activate(11L);
		assertEquals("pin-1", settings().get("adPinId"));
		assertEquals("FAILED", settings().get("campaignStatus"));

		// Step 3: fail on ad creation
		when(pinterest.createAd(anyString(), anyString(), anyString(), anyString(), anyString()))
				.thenThrow(new BusinessRuleException("ad failed"))
				.thenReturn("ad-1");
		service.activate(11L);
		assertEquals("ag-1", settings().get("adGroupId"));
		assertEquals("FAILED", settings().get("campaignStatus"));

		// Step 4: retry succeeds with existing campaign/pin/group
		service.activate(11L);
		assertEquals("ACTIVE", settings().get("campaignStatus"));
		assertEquals("ad-1", settings().get("adId"));
		verify(pinterest, times(1)).createCappedCampaign(anyString(), anyString(), anyString(), anyLong());
		verify(pinterest, times(2)).createImagePin(anyString(), anyString(), anyString(), anyString(), anyString(), any(), anyString());
		verify(pinterest, times(2)).createAdGroup(anyString(), anyString(), anyString(), anyString(), anyLong());
		verify(pinterest, times(2)).createAd(anyString(), anyString(), anyString(), anyString(), anyString());
	}

	@Test
	void billingMissingAndNonUsdFailWithClearNotesWithoutDuplicateApproveAgain() throws Exception {
		when(pinterest.billingProfiles("tok", "acc-1")).thenReturn(List.of(Map.of("id", "bp-1", "status", "INVALID")));
		service.activate(11L);
		String billingNote = String.valueOf(settings().get("note"));
		assertTrue(billingNote.contains("Add a payment method in Pinterest Ads billing, then approve again."));
		assertEquals(1, billingNote.toLowerCase().split("approve again", -1).length - 1);
		verify(pinterest, never()).createCappedCampaign(anyString(), anyString(), anyString(), anyLong());

		// Non-USD only
		setSettings(Map.of());
		when(pinterest.listAdAccounts("tok")).thenReturn(List.of(new AdAccount("acc-eu", "Euro", "EUR", List.of("OWNER"))));
		service.activate(11L);
		String usdNote = String.valueOf(settings().get("note"));
		assertTrue(usdNote.contains("US dollar ad account"));
		assertTrue(usdNote.endsWith("Approve again to try once more."));
		assertFalse(usdNote.contains("first Approve"));
	}

	@Test
	void findExistingCampaignErrorFailsStartInsteadOfCreatingDuplicate() throws Exception {
		when(pinterest.listCampaigns("tok", "acc-1")).thenThrow(new BusinessRuleException("timeout"));

		service.activate(11L);

		assertEquals("FAILED", settings().get("campaignStatus"));
		assertTrue(String.valueOf(settings().get("note")).contains("Could not check Pinterest for an earlier campaign"));
		verify(pinterest, never()).createCappedCampaign(anyString(), anyString(), anyString(), anyLong());
	}

	@Test
	void corruptSettingsJsonDoesNothingInActivateAndCheckSpend() {
		storedJson.set("{not-valid-json");

		assertNull(service.activate(11L));
		service.checkSpend();

		verify(pinterest, never()).createCappedCampaign(anyString(), anyString(), anyString(), anyLong());
		verify(pinterest, never()).pauseCampaign(anyString(), anyString(), anyString());
		assertEquals("{not-valid-json", storedJson.get());
	}

	@Test
	void startingAtClearedOnEarlyReturnWhenOffOrHardStopped() throws Exception {
		storedEnabled.set(false);
		setSettings(Map.of("startingAt", Instant.now().toString()));
		service.activate(11L);
		assertNull(settings().get("startingAt"));

		storedEnabled.set(true);
		setSettings(Map.of("startingAt", Instant.now().toString(), "hardStopped", true));
		service.activate(11L);
		assertNull(settings().get("startingAt"));
	}

	@Test
	void enableFailureConfirmsPauseOrSetsPausePendingWithoutMarkingFailed() throws Exception {
		// Case 1: enable fails, pause succeeds -> FAILED, pausePending=false
		doThrow(new BusinessRuleException("timeout")).when(pinterest).enableCampaign("tok", "acc-1", "camp-1");
		service.activate(11L);
		assertEquals("FAILED", settings().get("campaignStatus"));
		assertEquals(false, settings().get("pausePending"));
		assertNull(settings().get("startingAt"));

		// Case 2: enable fails, pause ALSO fails -> stays STARTING, pausePending=true
		setSettings(Map.of("adAccountId", "acc-1", "campaignId", "camp-1", "adPinId", "pin-1",
				"adGroupId", "ag-1", "adId", "ad-1", "startingAt", Instant.now().toString()));
		doThrow(new BusinessRuleException("pause failed")).when(pinterest).pauseCampaign("tok", "acc-1", "camp-1");
		service.activate(11L);
		assertEquals("STARTING", settings().get("campaignStatus"));
		assertEquals(true, settings().get("pausePending"));
		assertNull(settings().get("startingAt"));
	}

	@Test
	void channelTurnedOffDuringEnableIsPausedAndNoteDoesNotSaySentForReview() throws Exception {
		doAnswer(inv -> {
			storedEnabled.set(false);
			return null;
		}).when(pinterest).enableCampaign("tok", "acc-1", "camp-1");

		String note = service.activate(11L);

		verify(pinterest).pauseCampaign("tok", "acc-1", "camp-1");
		assertEquals("PAUSED", settings().get("campaignStatus"));
		assertEquals(false, settings().get("pausePending"));
		assertNotNull(settings().get("pausedAt"));
		assertFalse(note.contains("sent to Pinterest for review"));
		assertFalse(String.valueOf(settings().get("note")).contains("sent to Pinterest for review"));
		assertFalse(storedEnabled.get());
	}

	@Test
	void rejectedStartDropsOldAdAndPinAndCreatesNewOnesInSameCampaignAndGroup() throws Exception {
		setSettings(Map.of(
				"adAccountId", "acc-1",
				"campaignId", "camp-1",
				"adGroupId", "ag-1",
				"adPinId", "old-pin",
				"adId", "old-ad",
				"adReview", "REJECTED",
				"campaignStatus", "REJECTED"));

		service.activate(11L);

		verify(pinterest, never()).createCappedCampaign(anyString(), anyString(), anyString(), anyLong());
		verify(pinterest, never()).createAdGroup(anyString(), anyString(), anyString(), anyString(), anyLong());
		verify(pinterest, times(1)).createImagePin(anyString(), anyString(), anyString(), anyString(), anyString(), any(), anyString());
		verify(pinterest, times(1)).createAd(eq("tok"), eq("acc-1"), eq("ag-1"), eq("pin-1"), anyString());
		assertEquals("pin-1", settings().get("adPinId"));
		assertEquals("ad-1", settings().get("adId"));
		assertNull(settings().get("adReview"));
		assertEquals("ACTIVE", settings().get("campaignStatus"));
	}

	@Test
	void checkSpendHandlesPlanEndedAndDoesNotOverwriteNoteWithReview() throws Exception {
		setSettings(Map.of(
				"adAccountId", "acc-1",
				"campaignId", "camp-1",
				"adId", "ad-1",
				"campaignStatus", "ACTIVE",
				"activatedAt", Instant.now().minus(Duration.ofDays(1)).toString()));
		when(subscriptionAccess.hasActivePlan(7L)).thenReturn(false);
		when(pinterest.getCampaignSpendMicros(eq("tok"), eq("acc-1"), eq("camp-1"), any(), any())).thenReturn(5_000_000L);
		when(pinterest.getAdReview("tok", "acc-1", "ad-1")).thenReturn(new AdReview("PENDING", List.of(), List.of()));

		service.checkSpend();

		verify(pinterest, times(1)).pauseCampaign("tok", "acc-1", "camp-1");
		verify(pinterest, never()).getAdReview(anyString(), anyString(), anyString());
		assertEquals("PAUSED", settings().get("campaignStatus"));
		assertTrue(String.valueOf(settings().get("note")).contains("plan ended"));
	}

	@Test
	void checkSpendTreatsCapMinusFiftyCentsAsFinishedAndRetriesFailedCapPause() throws Exception {
		setSettings(Map.of(
				"adAccountId", "acc-1",
				"campaignId", "camp-1",
				"adId", "ad-1",
				"campaignStatus", "ACTIVE",
				"activatedAt", Instant.now().minus(Duration.ofDays(2)).toString()));
		when(pinterest.getCampaignSpendMicros(eq("tok"), eq("acc-1"), eq("camp-1"), any(), any()))
				.thenReturn(49_600_000L); // $49.60 >= $49.50 threshold
		doThrow(new BusinessRuleException("503"))
				.doNothing()
				.when(pinterest).pauseCampaign("tok", "acc-1", "camp-1");

		// Run 1: pause fails -> pausePending=true, hardStopped not yet true
		service.checkSpend();
		assertEquals(true, settings().get("pausePending"));
		assertNotNull(settings().get("spentMicros"));
		assertFalse(Boolean.TRUE.equals(settings().get("hardStopped")));

		// Run 2: pause succeeds -> hardStopped=true, pausePending=false, note says Stopped at $50
		service.checkSpend();
		assertEquals(true, settings().get("hardStopped"));
		assertEquals(false, settings().get("pausePending"));
		assertEquals("PAUSED", settings().get("campaignStatus"));
		assertTrue(String.valueOf(settings().get("note")).contains("Stopped at $50"));

		// Run 3: finished channel skips Pinterest calls entirely (A9)
		service.checkSpend();
		verify(pinterest, times(2)).getCampaignSpendMicros(anyString(), anyString(), anyString(), any(), any());
	}

	@Test
	void checkSpendRetriesPausePendingOnOffChannelThenStopsPausingAndRespects3DaySpendWindow() throws Exception {
		storedEnabled.set(false);
		setSettings(Map.of(
				"adAccountId", "acc-1",
				"campaignId", "camp-1",
				"campaignStatus", "ACTIVE",
				"pausePending", true,
				"activatedAt", Instant.now().minus(Duration.ofDays(1)).toString()));
		when(pinterest.getCampaignSpendMicros(eq("tok"), eq("acc-1"), eq("camp-1"), any(), any()))
				.thenReturn(10_000_000L)
				.thenReturn(0L); // empty report on second check must not lower spend

		// Run 1: pauses once and clears pausePending
		service.checkSpend();
		verify(pinterest, times(1)).pauseCampaign("tok", "acc-1", "camp-1");
		assertEquals("PAUSED", settings().get("campaignStatus"));
		assertEquals(false, settings().get("pausePending"));
		assertEquals(10_000_000, ((Number) settings().get("spentMicros")).intValue());

		// Run 2 (still within 3 days): does NOT pause again (A8), reads spend, empty report keeps 10_000_000
		service.checkSpend();
		verify(pinterest, times(1)).pauseCampaign("tok", "acc-1", "camp-1");
		assertEquals(10_000_000, ((Number) settings().get("spentMicros")).intValue());

		// Run 3 (> 3 days after pausedAt): skips Pinterest calls entirely (A9)
		Map<String, Object> oldPaused = new LinkedHashMap<>(settings());
		oldPaused.put("pausedAt", Instant.now().minus(Duration.ofDays(4)).toString());
		setSettings(oldPaused);
		service.checkSpend();
		verify(pinterest, times(2)).getCampaignSpendMicros(anyString(), anyString(), anyString(), any(), any());
	}

	@Test
	void checkSpendPausesStaleStartingAndHandlesAdRejection() throws Exception {
		// Stale STARTING -> paused, FAILED, note to approve again (A5)
		setSettings(Map.of(
				"adAccountId", "acc-1",
				"campaignId", "camp-1",
				"campaignStatus", "STARTING",
				"startingAt", Instant.now().minus(Duration.ofMinutes(20)).toString()));

		service.checkSpend();
		verify(pinterest, times(1)).pauseCampaign("tok", "acc-1", "camp-1");
		assertEquals("FAILED", settings().get("campaignStatus"));
		assertNull(settings().get("startingAt"));
		assertTrue(String.valueOf(settings().get("note")).contains("Approve again"));

		// Rejection during ACTIVE -> pauses and marks REJECTED
		setSettings(Map.of(
				"adAccountId", "acc-1",
				"campaignId", "camp-1",
				"adId", "ad-1",
				"campaignStatus", "ACTIVE",
				"activatedAt", Instant.now().minus(Duration.ofHours(2)).toString()));
		when(pinterest.getCampaignSpendMicros(eq("tok"), eq("acc-1"), eq("camp-1"), any(), any())).thenReturn(0L);
		when(pinterest.getAdReview("tok", "acc-1", "ad-1"))
				.thenReturn(new AdReview("REJECTED", List.of("LANDING_PAGE"), List.of("Misleading claim")));

		service.checkSpend();
		verify(pinterest, times(2)).pauseCampaign("tok", "acc-1", "camp-1");
		assertEquals("REJECTED", settings().get("campaignStatus"));
		assertEquals("REJECTED", settings().get("adReview"));
		assertTrue(String.valueOf(settings().get("note")).contains("Misleading claim"));
	}

	@Test
	void outboundWorkerRunsPaidOutsideTransactionWithoutSavingStaleChannel() {
		RelayBatchRepository batchRepo = mock(RelayBatchRepository.class);
		PaidAdsService mockPaid = mock(PaidAdsService.class);
		RelayChannel ch = new RelayChannel();
		ch.setId(11L);
		ch.setChannelType("paid");
		ch.setEnabled(true);
		RelayBatch batch = new RelayBatch();
		batch.setId(99L);
		batch.setChannel(ch);
		batch.setItemsJson("{\"channel\":\"paid\"}");

		when(batchRepo.findById(99L)).thenReturn(Optional.of(batch));
		when(channels.findById(11L)).thenReturn(Optional.of(ch));
		when(mockPaid.activate(11L)).thenAnswer(inv -> {
			assertFalse(txManager.isActive(), "worker must call paidAds.activate outside any tx");
			return "The ad was sent to Pinterest for review.";
		});

		DistributeOutboundWorker worker = new DistributeOutboundWorker(
				batchRepo, channels, null, null, null, mapper,
				new TransactionTemplate(txManager), null, null, null, mockPaid, null, links);

		worker.processBatchAsync(99L, 7L);

		verify(mockPaid).activate(11L);
		verify(channels, never()).save(any());
		verify(batchRepo).save(batch);
		assertNotNull(batch.getPostedAt());
		assertTrue(batch.getItemsJson().contains("sent to Pinterest for review"));
	}

	@Test
	void lockBeforeLoadKeepsTurnOffEnabledFalseAndSettingsInUpdateSettingsAndLoadStartSnapshot() throws Exception {
		AtomicBoolean lockTaken = new AtomicBoolean(false);
		AtomicReference<RelayChannel> txCache = new AtomicReference<>();
		AtomicReference<RelayChannel> lastSaved = new AtomicReference<>();
		storedEnabled.set(true);
		storedJson.set("{\"campaignStatus\":\"ACTIVE\",\"note\":\"old\"}");

		doAnswer(inv -> {
			assertTrue(txManager.isActive());
			lockTaken.set(true);
			storedEnabled.set(false);
			storedJson.set("{\"campaignStatus\":\"PAUSED\",\"pausePending\":false,\"note\":\"Turned off by seller\"}");
			return Optional.of(lazyProduct());
		}).when(products).findByIdForUpdate(5L);
		doAnswer(inv -> {
			if (txCache.get() != null) {
				return Optional.of(txCache.get());
			}
			RelayChannel ch = new RelayChannel();
			ch.setId(11L);
			ch.setProduct(lazyProduct());
			ch.setChannelType("paid");
			ch.setEnabled(lockTaken.get() ? storedEnabled.get() : true);
			ch.setSettingsJson(lockTaken.get() ? storedJson.get() : "{\"campaignStatus\":\"ACTIVE\",\"note\":\"old\"}");
			txCache.set(ch);
			return Optional.of(ch);
		}).when(channels).findById(11L);
		doAnswer(inv -> {
			RelayChannel saved = inv.getArgument(0);
			lastSaved.set(saved);
			storedJson.set(saved.getSettingsJson());
			return saved;
		}).when(channels).save(any(RelayChannel.class));

		// 1. updateSettings must lock first, then load enabled=false and turn-off settings
		service.updateSettings(11L, s -> s.put("adAccountId", "acc-1"));
		assertNotNull(lastSaved.get());
		assertFalse(lastSaved.get().isEnabled());
		assertEquals("PAUSED", settings().get("campaignStatus"));
		assertEquals("Turned off by seller", settings().get("note"));
		assertEquals("acc-1", settings().get("adAccountId"));

		// 2. loadStartSnapshot must also lock first, then see enabled=false and keep turn-off settings
		lockTaken.set(false);
		txCache.set(null);
		storedEnabled.set(true);
		storedJson.set("{\"campaignStatus\":\"ACTIVE\",\"startingAt\":\"2026-01-01T00:00:00Z\"}");

		String note = service.activate(11L);
		assertEquals("Turned off by seller", note);
		assertFalse(lastSaved.get().isEnabled());
		assertEquals("PAUSED", settings().get("campaignStatus"));
		assertEquals("Turned off by seller", settings().get("note"));
		verify(pinterest, never()).enableCampaign(anyString(), anyString(), anyString());
	}

	@Test
	void findByIdForUpdateAlwaysPrecedesChannelFindByIdAcrossStartFlow() throws Exception {
		setSettings(Map.of(
				"adAccountId", "acc-1",
				"campaignId", "camp-1",
				"adPinId", "pin-1",
				"adGroupId", "ag-1"));

		service.activate(11L);

		InOrder order = inOrder(products, channels);
		// loadStartSnapshot
		order.verify(products).findByIdForUpdate(5L);
		order.verify(channels).findById(11L);
		// updateSettings (for adId)
		order.verify(products).findByIdForUpdate(5L);
		order.verify(channels).findById(11L);
		// prepareEnable
		order.verify(products).findByIdForUpdate(5L);
		order.verify(channels).findById(11L);
		// finalizeIfStillOn
		order.verify(products).findByIdForUpdate(5L);
		order.verify(channels).findById(11L);
		verify(channels, times(4)).findById(11L);
	}

	@Test
	void checkSpendRejectionPauseFailureKeepsRejectedStatusAndNoteAcrossRetry() throws Exception {
		setSettings(Map.of(
				"adAccountId", "acc-1",
				"campaignId", "camp-1",
				"adId", "ad-1",
				"campaignStatus", "ACTIVE",
				"activatedAt", Instant.now().minus(Duration.ofHours(2)).toString()));
		when(pinterest.getCampaignSpendMicros(eq("tok"), eq("acc-1"), eq("camp-1"), any(), any())).thenReturn(0L);
		when(pinterest.getAdReview("tok", "acc-1", "ad-1"))
				.thenReturn(new AdReview("REJECTED", List.of("LANDING_PAGE"), List.of("Misleading claim")));
		doThrow(new BusinessRuleException("503"))
				.doNothing()
				.when(pinterest).pauseCampaign("tok", "acc-1", "camp-1");

		// Run 1: pause fails -> REJECTED + pausePending=true + rejection note kept
		service.checkSpend();
		assertEquals("REJECTED", settings().get("campaignStatus"));
		assertEquals("REJECTED", settings().get("adReview"));
		assertEquals(true, settings().get("pausePending"));
		String rejectedNote = String.valueOf(settings().get("note"));
		assertTrue(rejectedNote.contains("Misleading claim"));

		// Run 2: retry succeeds -> stays REJECTED, pausePending=false, note preserved
		service.checkSpend();
		assertEquals("REJECTED", settings().get("campaignStatus"));
		assertEquals(false, settings().get("pausePending"));
		assertNotNull(settings().get("pausedAt"));
		assertEquals(rejectedNote, settings().get("note"));
	}

	@Test
	void loadStartSnapshotDropsOldAdAndPinWhenAdReviewIsRejectedEvenIfStatusIsPaused() throws Exception {
		setSettings(Map.of(
				"adAccountId", "acc-1",
				"campaignId", "camp-1",
				"adGroupId", "ag-1",
				"adPinId", "old-pin",
				"adId", "old-ad",
				"adReview", "REJECTED",
				"campaignStatus", "PAUSED"));

		service.activate(11L);

		verify(pinterest, never()).createCappedCampaign(anyString(), anyString(), anyString(), anyLong());
		verify(pinterest, never()).createAdGroup(anyString(), anyString(), anyString(), anyString(), anyLong());
		verify(pinterest, times(1)).createImagePin(anyString(), anyString(), anyString(), anyString(), anyString(), any(), anyString());
		verify(pinterest, times(1)).createAd(eq("tok"), eq("acc-1"), eq("ag-1"), eq("pin-1"), anyString());
		assertEquals("pin-1", settings().get("adPinId"));
		assertEquals("ad-1", settings().get("adId"));
		assertNull(settings().get("adReview"));
		assertEquals("ACTIVE", settings().get("campaignStatus"));
	}

	@Test
	void prepareEnableAndFinalizeIfStillOnStopWhenLockedProductIsMissing() throws Exception {
		// Case 1: product disappears before prepareEnable -> does not enable, pauses instead
		setSettings(Map.of(
				"adAccountId", "acc-1",
				"campaignId", "camp-1",
				"adPinId", "pin-1",
				"adGroupId", "ag-1",
				"adId", "ad-1"));
		doReturn(Optional.of(lazyProduct()), Optional.empty())
				.when(products).findByIdForUpdate(5L);

		String noteBeforeEnable = service.activate(11L);
		verify(pinterest, never()).enableCampaign(anyString(), anyString(), anyString());
		verify(pinterest, times(1)).pauseCampaign("tok", "acc-1", "camp-1");
		assertEquals("PAUSED", settings().get("campaignStatus"));
		assertFalse(noteBeforeEnable.contains("sent to Pinterest for review"));

		// Case 2: product disappears before finalizeIfStillOn -> pauses after enable, not ACTIVE
		setSettings(Map.of(
				"adAccountId", "acc-1",
				"campaignId", "camp-1",
				"adPinId", "pin-1",
				"adGroupId", "ag-1",
				"adId", "ad-1"));
		doReturn(Optional.of(lazyProduct()), Optional.of(lazyProduct()), Optional.empty())
				.when(products).findByIdForUpdate(5L);

		String noteAfterEnable = service.activate(11L);
		verify(pinterest, times(1)).enableCampaign("tok", "acc-1", "camp-1");
		verify(pinterest, times(2)).pauseCampaign("tok", "acc-1", "camp-1");
		assertEquals("PAUSED", settings().get("campaignStatus"));
		assertFalse(noteAfterEnable.contains("sent to Pinterest for review"));
	}
}
