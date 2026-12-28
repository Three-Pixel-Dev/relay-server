package com.expnai.relay.features.promote.worker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

import com.expnai.relay.domain.entity.RelayProduct;
import com.expnai.relay.domain.entity.RelayPromoAsset;
import com.expnai.relay.domain.entity.RelayServiceConnection;
import com.expnai.relay.domain.entity.RelayUser;
import com.expnai.relay.domain.enums.RelayPromoAssetType;
import com.expnai.relay.domain.enums.RelayServiceStatus;
import com.expnai.relay.domain.repository.RelayPromoAssetRepository;
import com.expnai.relay.domain.repository.RelayServiceConnectionRepository;
import com.expnai.relay.features.promote.service.PromoPostResults;
import com.expnai.relay.features.promote.service.PromoPostResults.PlatformPostResult;
import com.expnai.relay.features.reach.ReachAuthException;
import com.expnai.relay.features.reach.ReachPublishClient;
import com.expnai.relay.features.reach.ReachPublishClient.TikTokPublishStatus;
import com.expnai.relay.features.reach.ReachTokenStore;
import com.expnai.relay.features.reach.ReachTokenStore.Tokens;
import com.fasterxml.jackson.databind.ObjectMapper;

class TikTokPostLinkServiceTest {

	private RelayPromoAssetRepository promoAssets;
	private RelayServiceConnectionRepository connections;
	private ReachTokenStore tokenStore;
	private ReachPublishClient publishClient;
	private final ObjectMapper objectMapper = new ObjectMapper();
	private TikTokPostLinkService service;

	@BeforeEach
	void setUp() {
		promoAssets = mock(RelayPromoAssetRepository.class);
		connections = mock(RelayServiceConnectionRepository.class);
		tokenStore = mock(ReachTokenStore.class);
		publishClient = mock(ReachPublishClient.class);
		service = new TikTokPostLinkService(
				promoAssets, connections, tokenStore, publishClient, objectMapper, syncTx());
	}

	@SuppressWarnings("unchecked")
	private static TransactionTemplate syncTx() {
		TransactionTemplate tx = mock(TransactionTemplate.class);
		when(tx.execute(any())).thenAnswer(inv -> ((TransactionCallback<?>) inv.getArgument(0)).doInTransaction(null));
		doAnswer(inv -> {
			((java.util.function.Consumer<TransactionStatus>) inv.getArgument(0)).accept(null);
			return null;
		}).when(tx).executeWithoutResult(any());
		return tx;
	}

	private RelayPromoAsset postedAsset(Long id, Long userId, String postResultsJson) {
		RelayUser user = mock(RelayUser.class);
		when(user.getId()).thenReturn(userId);
		RelayProduct product = mock(RelayProduct.class);
		when(product.getUser()).thenReturn(user);

		RelayPromoAsset asset = new RelayPromoAsset();
		asset.setId(id);
		asset.setProduct(product);
		asset.setAssetType(RelayPromoAssetType.VIDEO);
		asset.setPostedAt(Instant.now().minusSeconds(600));
		asset.setPostResultsJson(postResultsJson);
		return asset;
	}

	private Tokens wireConnectedTikTok(Long userId) {
		RelayServiceConnection conn = mock(RelayServiceConnection.class);
		when(conn.getId()).thenReturn(userId * 10);
		Tokens tokens = new Tokens("acc_" + userId, "ref_" + userId, Instant.now().plusSeconds(3600), "open", null, null);
		when(connections.findFirstByUserIdAndServiceIdIgnoreCaseAndStatusOrderByCreatedAtDesc(
				userId, "tiktok", RelayServiceStatus.CONNECTED)).thenReturn(Optional.of(conn));
		when(tokenStore.readQuiet(conn)).thenReturn(tokens);
		return tokens;
	}

	@Test
	void fillsPostIdAndMissingUsernameWhilePreservingOtherPlatforms() {
		String initialJson = "{\"youtube\":{\"status\":\"posted\",\"id\":\"yt_1\"},\"tiktok\":{\"status\":\"posted\",\"id\":\"pub_1\",\"privacy\":\"PUBLIC_TO_EVERYONE\"}}";
		RelayPromoAsset asset = postedAsset(10L, 7L, initialJson);
		Tokens tokens = wireConnectedTikTok(7L);

		when(promoAssets.findRecentlyPostedVideos(eq(RelayPromoAssetType.VIDEO), any())).thenReturn(List.of(asset));
		when(promoAssets.findById(10L)).thenReturn(Optional.of(asset));
		when(publishClient.fetchTikTokPublishStatus(eq(tokens), eq("pub_1"), any()))
				.thenReturn(new TikTokPublishStatus("PUBLISH_COMPLETE", "7456789012345678901", null));
		when(publishClient.fetchTikTokCreatorUsername(eq(tokens), any())).thenReturn("creator.one");

		service.checkPending();

		verify(promoAssets).save(asset);
		Map<String, PlatformPostResult> parsed = PromoPostResults.read(objectMapper, asset.getPostResultsJson());
		assertEquals("yt_1", parsed.get("youtube").id());
		assertEquals("posted", parsed.get("tiktok").status());
		assertEquals("pub_1", parsed.get("tiktok").id());
		assertEquals("PUBLIC_TO_EVERYONE", parsed.get("tiktok").privacy());
		assertEquals("7456789012345678901", parsed.get("tiktok").postId());
		assertEquals("creator.one", parsed.get("tiktok").username());
	}

	@Test
	void transitionsProcessingToPosted() {
		String initialJson = "{\"tiktok\":{\"status\":\"processing\",\"id\":\"pub_2\",\"privacy\":\"PUBLIC_TO_EVERYONE\",\"username\":\"creator.two\"}}";
		RelayPromoAsset asset = postedAsset(11L, 7L, initialJson);
		Tokens tokens = wireConnectedTikTok(7L);

		when(promoAssets.findRecentlyPostedVideos(eq(RelayPromoAssetType.VIDEO), any())).thenReturn(List.of(asset));
		when(promoAssets.findById(11L)).thenReturn(Optional.of(asset));
		when(publishClient.fetchTikTokPublishStatus(eq(tokens), eq("pub_2"), any()))
				.thenReturn(new TikTokPublishStatus("PUBLISH_COMPLETE", "7456789012345678902", null));

		service.checkPending();

		verify(publishClient, never()).fetchTikTokCreatorUsername(any(), any());
		verify(promoAssets).save(asset);
		PlatformPostResult tt = PromoPostResults.read(objectMapper, asset.getPostResultsJson()).get("tiktok");
		assertEquals("posted", tt.status());
		assertEquals("7456789012345678902", tt.postId());
		assertEquals("creator.two", tt.username());
	}

	@Test
	void transitionsProcessingToFailedWithMaxAttempts() {
		String initialJson = "{\"tiktok\":{\"status\":\"processing\",\"id\":\"pub_3\",\"privacy\":\"PUBLIC_TO_EVERYONE\"}}";
		RelayPromoAsset asset = postedAsset(12L, 7L, initialJson);
		Tokens tokens = wireConnectedTikTok(7L);

		when(promoAssets.findRecentlyPostedVideos(eq(RelayPromoAssetType.VIDEO), any())).thenReturn(List.of(asset));
		when(promoAssets.findById(12L)).thenReturn(Optional.of(asset));
		when(publishClient.fetchTikTokPublishStatus(eq(tokens), eq("pub_3"), any()))
				.thenReturn(new TikTokPublishStatus("FAILED", null, "video_duration_too_long"));

		service.checkPending();

		verify(promoAssets).save(asset);
		PlatformPostResult tt = PromoPostResults.read(objectMapper, asset.getPostResultsJson()).get("tiktok");
		assertEquals("failed", tt.status());
		assertEquals(PromoPostResults.MAX_ATTEMPTS, tt.attempts());
		assertEquals("TikTok publish failed: video_duration_too_long", tt.error());
	}

	@Test
	void skipsPrivatePostedAssetsAndOkIds() {
		RelayPromoAsset privatePosted = postedAsset(13L, 7L,
				"{\"tiktok\":{\"status\":\"posted\",\"id\":\"pub_priv\",\"privacy\":\"SELF_ONLY\"}}");
		RelayPromoAsset okId = postedAsset(14L, 7L,
				"{\"tiktok\":{\"status\":\"processing\",\"id\":\"ok\",\"privacy\":\"PUBLIC_TO_EVERYONE\"}}");

		when(promoAssets.findRecentlyPostedVideos(eq(RelayPromoAssetType.VIDEO), any()))
				.thenReturn(List.of(privatePosted, okId));

		service.checkPending();

		verify(publishClient, never()).fetchTikTokPublishStatus(any(), any(), any());
		verify(promoAssets, never()).save(any());
	}

	@Test
	void doesNotOverwriteWhenPublishIdChangedBeforeSave() {
		RelayPromoAsset loaded = postedAsset(15L, 7L,
				"{\"tiktok\":{\"status\":\"processing\",\"id\":\"pub_old\",\"privacy\":\"PUBLIC_TO_EVERYONE\",\"username\":\"creator.one\"}}");
		RelayPromoAsset retried = postedAsset(15L, 7L,
				"{\"tiktok\":{\"status\":\"processing\",\"id\":\"pub_new\",\"privacy\":\"PUBLIC_TO_EVERYONE\",\"username\":\"creator.one\"}}");
		Tokens tokens = wireConnectedTikTok(7L);

		when(promoAssets.findRecentlyPostedVideos(eq(RelayPromoAssetType.VIDEO), any())).thenReturn(List.of(loaded));
		when(promoAssets.findById(15L)).thenReturn(Optional.of(loaded), Optional.of(retried));
		when(publishClient.fetchTikTokPublishStatus(eq(tokens), eq("pub_old"), any()))
				.thenReturn(new TikTokPublishStatus("PUBLISH_COMPLETE", "7456789012345678905", null));

		service.checkPending();

		verify(promoAssets, never()).save(any());
		PlatformPostResult tt = PromoPostResults.read(objectMapper, retried.getPostResultsJson()).get("tiktok");
		assertEquals("processing", tt.status());
		assertEquals("pub_new", tt.id());
		assertNull(tt.postId());
	}

	@Test
	void oneFailureDoesNotStopOtherAssetsAndAuthErrorSkipsQuietly() {
		RelayPromoAsset failing = postedAsset(16L, 7L,
				"{\"tiktok\":{\"status\":\"processing\",\"id\":\"pub_fail\",\"privacy\":\"PUBLIC_TO_EVERYONE\",\"username\":\"u1\"}}");
		RelayPromoAsset authErr = postedAsset(17L, 7L,
				"{\"tiktok\":{\"status\":\"processing\",\"id\":\"pub_auth\",\"privacy\":\"PUBLIC_TO_EVERYONE\",\"username\":\"u1\"}}");
		RelayPromoAsset succeeding = postedAsset(18L, 7L,
				"{\"tiktok\":{\"status\":\"processing\",\"id\":\"pub_ok\",\"privacy\":\"PUBLIC_TO_EVERYONE\",\"username\":\"u1\"}}");
		Tokens tokens = wireConnectedTikTok(7L);

		when(promoAssets.findRecentlyPostedVideos(eq(RelayPromoAssetType.VIDEO), any()))
				.thenReturn(List.of(failing, authErr, succeeding));
		when(promoAssets.findById(16L)).thenReturn(Optional.of(failing));
		when(promoAssets.findById(17L)).thenReturn(Optional.of(authErr));
		when(promoAssets.findById(18L)).thenReturn(Optional.of(succeeding));

		when(publishClient.fetchTikTokPublishStatus(eq(tokens), eq("pub_fail"), any()))
				.thenThrow(new RuntimeException("temporary network error"));
		when(publishClient.fetchTikTokPublishStatus(eq(tokens), eq("pub_auth"), any()))
				.thenThrow(new ReachAuthException("Reconnect TikTok in Connections."));
		when(publishClient.fetchTikTokPublishStatus(eq(tokens), eq("pub_ok"), any()))
				.thenReturn(new TikTokPublishStatus("PUBLISH_COMPLETE", "7456789012345678908", null));

		service.checkPending();

		verify(promoAssets, never()).save(failing);
		verify(promoAssets, never()).save(authErr);
		verify(promoAssets).save(succeeding);
		PlatformPostResult ok = PromoPostResults.read(objectMapper, succeeding.getPostResultsJson()).get("tiktok");
		assertEquals("posted", ok.status());
		assertEquals("7456789012345678908", ok.postId());
	}
}
