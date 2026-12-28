package com.expnai.relay.features.product.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.expnai.relay.domain.entity.RelayChannel;
import com.expnai.relay.domain.entity.RelayMetric;
import com.expnai.relay.domain.entity.RelayProduct;
import com.expnai.relay.domain.entity.RelayPromoAsset;
import com.expnai.relay.domain.entity.RelayServiceConnection;
import com.expnai.relay.domain.entity.RelayUser;
import com.expnai.relay.domain.enums.RelayPromoAssetStatus;
import com.expnai.relay.domain.enums.RelayPromoAssetType;
import com.expnai.relay.domain.enums.RelayServiceStatus;
import com.expnai.relay.domain.repository.RelayChannelRepository;
import com.expnai.relay.domain.repository.RelayMetricRepository;
import com.expnai.relay.domain.repository.RelayProductRepository;
import com.expnai.relay.domain.repository.RelayPromoAssetRepository;
import com.expnai.relay.domain.repository.RelayServiceConnectionRepository;
import com.expnai.relay.features.distribute.click.MarketplaceClickRedirectService;
import com.expnai.relay.features.product.dto.response.RelayProductResponse;
import com.expnai.relay.features.product.dto.response.RelayProductResponse.ChannelStateDto;
import com.expnai.relay.features.product.dto.response.RelayProductResponse.MetricsDto;
import com.expnai.relay.features.product.dto.response.RelayProductResponse.PromoPinDto;
import com.expnai.relay.features.product.dto.response.RelayProductResponse.PromoVideoDto;
import com.expnai.relay.features.product.dto.response.RelayProductResponse.PromotePinsDto;
import com.expnai.relay.features.product.dto.response.RelayProductResponse.PromoteStateDto;
import com.expnai.relay.features.product.dto.response.RelayProductResponse.PublishStateDto;
import com.expnai.relay.features.promote.render.PromoteRenderEngineSelector;
import com.fasterxml.jackson.databind.ObjectMapper;

class RelayDistributePromoteReaderTest {

	private RelayChannelRepository channels;
	private RelayPromoAssetRepository promoAssets;
	private RelayMetricRepository metrics;
	private MarketplaceClickRedirectService clickRedirect;
	private RelayDistributePromoteReader reader;

	@BeforeEach
	void setUp() {
		channels = mock(RelayChannelRepository.class);
		promoAssets = mock(RelayPromoAssetRepository.class);
		metrics = mock(RelayMetricRepository.class);
		clickRedirect = mock(MarketplaceClickRedirectService.class);
		PromoteRenderEngineSelector selector = mock(PromoteRenderEngineSelector.class);
		when(selector.engineIdFor(true)).thenReturn("flipthrough");
		when(selector.requiresHiggsfieldFor(true)).thenReturn(false);
		reader = new RelayDistributePromoteReader(
				channels, promoAssets, metrics, clickRedirect, new ObjectMapper(), selector);
	}

	@Test
	void enrichMapsEmptyStateAndZeroLeadVisits() {
		when(channels.findByProductIdOrderByIdAsc(9L)).thenReturn(List.of());
		when(promoAssets.findByProductIdAndAssetTypeOrderByIdAsc(9L, RelayPromoAssetType.VIDEO)).thenReturn(List.of());
		when(metrics.findByProductId(9L)).thenReturn(List.of());

		RelayProductResponse out = reader.enrich(baseResponse(3, 42.5), 9L);

		assertTrue(out.distribute().isEmpty());
		assertEquals("todo", out.promote().status());
		assertTrue(out.promote().videos().isEmpty());
		assertFalse(out.promote().scheduled());
		assertEquals(3, out.metrics().sales());
		assertEquals(42.5, out.metrics().revenue());
		assertEquals(0, out.metrics().leads());
		assertEquals(0, out.metrics().visits());
	}

	@Test
	void enrichMapsChannelsPromoAndMetricSums() {
		RelayChannel seo = new RelayChannel();
		seo.setChannelType("SEO");
		seo.setEnabled(true);
		seo.setWeekNumber(2);
		seo.setClicks(38);
		seo.setSettingsJson("""
				{"note":"Title A won (A 2 vs B 1 clicks). Applied to your listing.","abTest":{"phase":"done"},"titleVariants":[{"id":"A","title":"One","active":true},{"id":"B","title":"Two","active":false}]}
				""");

		RelayChannel pins = new RelayChannel();
		pins.setChannelType("pinterest");
		pins.setEnabled(false);
		pins.setSettingsJson("""
				{"setting":true}
				""");

		RelayPromoAsset gate = new RelayPromoAsset();
		gate.setAssetType(RelayPromoAssetType.VIDEO);
		gate.setTitle("3 things inside");
		gate.setDuration("0:20");
		gate.setStatus(RelayPromoAssetStatus.GATE);

		RelayMetric day1 = new RelayMetric();
		day1.setLeads(10);
		day1.setVisits(100);
		RelayMetric day2 = new RelayMetric();
		day2.setLeads(5);
		day2.setVisits(null);

		when(channels.findByProductIdOrderByIdAsc(9L)).thenReturn(List.of(seo, pins));
		when(promoAssets.findByProductIdAndAssetTypeOrderByIdAsc(9L, RelayPromoAssetType.VIDEO))
				.thenReturn(List.of(gate));
		when(metrics.findByProductId(9L)).thenReturn(List.of(day1, day2));

		RelayProductResponse out = reader.enrich(baseResponse(1, 9.0), 9L);

		Map<String, ChannelStateDto> distribute = out.distribute();
		assertEquals(2, distribute.size());
		assertEquals(true, distribute.get("seo").on());
		assertEquals(2, distribute.get("seo").week());
		assertEquals(38, distribute.get("seo").clicks());
		assertEquals("One", distribute.get("seo").titleA());
		assertEquals("Two", distribute.get("seo").titleB());
		assertEquals("Title A won. Applied to your listing.", distribute.get("seo").note());
		assertEquals(false, distribute.get("pinterest").on());
		assertEquals(true, distribute.get("pinterest").setting());

		PromoteStateDto promote = out.promote();
		assertEquals("gate", promote.status());
		assertEquals(1, promote.videos().size());
		assertEquals("3 things inside", promote.videos().get(0).title());
		assertEquals("0:20", promote.videos().get(0).dur());
		assertEquals("review", promote.videos().get(0).status());
		assertFalse(promote.scheduled());

		assertEquals(1, out.metrics().sales());
		assertEquals(9.0, out.metrics().revenue());
		assertEquals(15, out.metrics().leads());
		assertEquals(100, out.metrics().visits());
	}

	@Test
	void enrichFlipthroughReturnsNullEstimatesAndRequiresHiggsfieldFalse() {
		when(channels.findByProductIdOrderByIdAsc(9L)).thenReturn(List.of());
		when(promoAssets.findByProductIdAndAssetTypeOrderByIdAsc(9L, RelayPromoAssetType.VIDEO)).thenReturn(List.of());
		when(metrics.findByProductId(9L)).thenReturn(List.of());

		RelayProductResponse out = reader.enrich(baseResponse(0, 0), 9L);

		PromoteStateDto promote = out.promote();
		assertEquals("flipthrough", promote.engine());
		assertFalse(promote.requiresHiggsfield());
		assertEquals(10, promote.total());
		assertNull(promote.estimateUsd());
		assertNull(promote.nextSpendUsd());
	}

	@Test
	void enrichHiggsfieldReturnsEstimatesAndRequiresHiggsfieldTrue() {
		PromoteRenderEngineSelector higgsSelector = mock(PromoteRenderEngineSelector.class);
		when(higgsSelector.engineIdFor(true)).thenReturn("higgsfield");
		when(higgsSelector.requiresHiggsfieldFor(true)).thenReturn(true);
		RelayDistributePromoteReader higgsReader = new RelayDistributePromoteReader(
				channels, promoAssets, metrics, clickRedirect, new ObjectMapper(), higgsSelector);

		when(channels.findByProductIdOrderByIdAsc(9L)).thenReturn(List.of());
		when(promoAssets.findByProductIdAndAssetTypeOrderByIdAsc(9L, RelayPromoAssetType.VIDEO)).thenReturn(List.of());
		when(metrics.findByProductId(9L)).thenReturn(List.of());

		RelayProductResponse out = higgsReader.enrich(baseResponse(0, 0), 9L);

		PromoteStateDto promote = out.promote();
		assertEquals("higgsfield", promote.engine());
		assertTrue(promote.requiresHiggsfield());
		assertEquals(RelayDistributePromoteReader.PROMOTE_TOTAL_ESTIMATE_USD, promote.estimateUsd());
		assertEquals(RelayDistributePromoteReader.PROMOTE_FIRST_VIDEO_USD, promote.nextSpendUsd());
	}

	@Test
	void enrichMapsReachFlagsAndScheduledVideoPostsAndLegacyResults() {
		RelayProductRepository productRepo = mock(RelayProductRepository.class);
		RelayServiceConnectionRepository connectionRepo = mock(RelayServiceConnectionRepository.class);
		PromoteRenderEngineSelector selector = mock(PromoteRenderEngineSelector.class);
		when(selector.engineIdFor(true)).thenReturn("flipthrough");
		when(selector.requiresHiggsfieldFor(true)).thenReturn(false);

		RelayDistributePromoteReader fullReader = new RelayDistributePromoteReader(
				channels, promoAssets, metrics, clickRedirect, new ObjectMapper(), selector, productRepo, connectionRepo);

		RelayUser user = mock(RelayUser.class);
		when(user.getId()).thenReturn(7L);
		RelayProduct product = mock(RelayProduct.class);
		when(product.getUser()).thenReturn(user);
		when(productRepo.findById(9L)).thenReturn(Optional.of(product));
		when(connectionRepo.findFirstByUserIdAndServiceIdIgnoreCaseAndStatusOrderByCreatedAtDesc(
				7L, "youtube", RelayServiceStatus.CONNECTED))
				.thenReturn(Optional.of(mock(RelayServiceConnection.class)));
		when(connectionRepo.findFirstByUserIdAndServiceIdIgnoreCaseAndStatusOrderByCreatedAtDesc(
				7L, "tiktok", RelayServiceStatus.CONNECTED))
				.thenReturn(Optional.empty());

		RelayPromoAsset scheduled = new RelayPromoAsset();
		scheduled.setId(42L);
		scheduled.setProduct(product);
		scheduled.setAssetType(RelayPromoAssetType.VIDEO);
		scheduled.setStatus(RelayPromoAssetStatus.SCHEDULED);
		scheduled.setTitle("Inside Calm Walk Guide");
		scheduled.setCaption("Quick 20-second preview.");
		scheduled.setDuration("0:20");
		scheduled.setUrl("https://cdn.example.com/short.mp4");
		Instant whenIso = Instant.parse("2026-12-18T11:30:00Z");
		scheduled.setScheduledFor(whenIso);
		scheduled.setSchedulePlatforms("youtube,tiktok");
		scheduled.setPostResultsJson(
				"{\"youtube\":{\"status\":\"posted\",\"id\":\"abc123\"},\"tiktok\":{\"status\":\"reconnect\",\"error\":\"Reconnect TikTok in Connections.\",\"attempts\":1}}");

		RelayPromoAsset legacy = new RelayPromoAsset();
		legacy.setId(43L);
		legacy.setProduct(product);
		legacy.setAssetType(RelayPromoAssetType.VIDEO);
		legacy.setStatus(RelayPromoAssetStatus.SCHEDULED);
		legacy.setTitle("Legacy Short");
		legacy.setDuration("0:19");
		legacy.setUrl("https://cdn.example.com/legacy.mp4");
		legacy.setScheduledFor(whenIso);
		legacy.setPostResultsJson("{\"youtube\":\"yt_old\",\"tiktok\":\"err:Old failure\"}");

		when(channels.findByProductIdOrderByIdAsc(9L)).thenReturn(List.of());
		when(promoAssets.findByProductIdAndAssetTypeOrderByIdAsc(9L, RelayPromoAssetType.VIDEO))
				.thenReturn(List.of(scheduled, legacy));
		when(promoAssets.findByProductIdAndAssetTypeOrderByIdAsc(9L, RelayPromoAssetType.IMAGE))
				.thenReturn(List.of());
		when(metrics.findByProductId(9L)).thenReturn(List.of());

		RelayProductResponse out = fullReader.enrich(baseResponse(0, 0), 9L);
		PromoteStateDto promote = out.promote();

		assertTrue(promote.reach().youtube());
		assertFalse(promote.reach().tiktok());

		PromoVideoDto dto1 = promote.videos().get(0);
		assertEquals("42", dto1.id());
		assertEquals("Quick 20-second preview.", dto1.caption());
		assertEquals("2026-12-18T11:30:00Z", dto1.scheduledFor());
		assertEquals(List.of("youtube", "tiktok"), dto1.platforms());
		assertEquals(2, dto1.posts().size());
		assertEquals("youtube", dto1.posts().get(0).platform());
		assertEquals("posted", dto1.posts().get(0).status());
		assertEquals("https://youtube.com/shorts/abc123", dto1.posts().get(0).url());
		assertNull(dto1.posts().get(0).error());
		assertEquals("tiktok", dto1.posts().get(1).platform());
		assertEquals("reconnect", dto1.posts().get(1).status());
		assertNull(dto1.posts().get(1).url());
		assertEquals("Reconnect TikTok in Connections.", dto1.posts().get(1).error());

		PromoVideoDto dto2 = promote.videos().get(1);
		assertEquals("43", dto2.id());
		assertEquals("posted", dto2.posts().get(0).status());
		assertEquals("https://youtube.com/shorts/yt_old", dto2.posts().get(0).url());
		assertEquals("failed", dto2.posts().get(1).status());
		assertEquals("Old failure", dto2.posts().get(1).error());
	}

	@Test
	void enrichPinsExcludesBlankUrlsAndRunningMarkerFromSamplesAndTotalWhileKeepingRunningStatus() {
		RelayPromoAsset marker = new RelayPromoAsset();
		marker.setId(1L);
		marker.setAssetType(RelayPromoAssetType.IMAGE);
		marker.setStatus(RelayPromoAssetStatus.RUNNING);
		marker.setTitle("Generating pin graphics…");
		marker.setUrl(null);

		RelayPromoAsset blankUrl = new RelayPromoAsset();
		blankUrl.setId(2L);
		blankUrl.setAssetType(RelayPromoAssetType.IMAGE);
		blankUrl.setStatus(RelayPromoAssetStatus.DONE);
		blankUrl.setTitle("Broken pin");
		blankUrl.setUrl("   ");

		List<RelayPromoAsset> allPins = new java.util.ArrayList<>();
		allPins.add(marker);
		allPins.add(blankUrl);
		for (int i = 0; i < 8; i++) {
			RelayPromoAsset pin = new RelayPromoAsset();
			pin.setId(10L + i);
			pin.setAssetType(RelayPromoAssetType.IMAGE);
			pin.setStatus(i == 0 ? RelayPromoAssetStatus.SCHEDULED : RelayPromoAssetStatus.DONE);
			pin.setTitle("Pin " + i);
			pin.setUrl("products/9/pins/pin-" + i + ".png");
			pin.setCaption("Tip " + i + " #utm_source=relay&utm_medium=pinterest");
			allPins.add(pin);
		}

		when(channels.findByProductIdOrderByIdAsc(9L)).thenReturn(List.of());
		when(promoAssets.findByProductIdAndAssetTypeOrderByIdAsc(9L, RelayPromoAssetType.VIDEO)).thenReturn(List.of());
		when(promoAssets.findByProductIdAndAssetTypeOrderByIdAsc(9L, RelayPromoAssetType.IMAGE)).thenReturn(allPins);
		when(metrics.findByProductId(9L)).thenReturn(List.of());

		PromotePinsDto pins = reader.enrich(baseResponse(0, 0), 9L).promote().pins();

		assertEquals("running", pins.status());
		assertEquals(9, pins.total()); // 10 rows minus 1 RUNNING marker
		assertEquals(8, pins.ready());
		assertEquals(1, pins.running());
		assertEquals(6, pins.samples().size());
		for (PromoPinDto sample : pins.samples()) {
			assertFalse(sample.caption().contains("utm_source"));
			assertFalse(sample.caption().contains("utm_medium"));
			assertTrue(sample.url().startsWith("/api/products/9/promote/pins/"));
		}
		assertEquals("10", pins.samples().get(0).id());
		assertEquals("Tip 0", pins.samples().get(0).caption());
		assertEquals("scheduled", pins.samples().get(0).status());

		// Only a RUNNING marker (no finished pins yet): status is running, total is 1, samples empty.
		when(promoAssets.findByProductIdAndAssetTypeOrderByIdAsc(9L, RelayPromoAssetType.IMAGE))
				.thenReturn(List.of(marker));
		PromotePinsDto onlyRunning = reader.enrich(baseResponse(0, 0), 9L).promote().pins();
		assertEquals("running", onlyRunning.status());
		assertEquals(1, onlyRunning.total());
		assertEquals(0, onlyRunning.ready());
		assertEquals(1, onlyRunning.running());
		assertTrue(onlyRunning.samples().isEmpty());
	}

	@Test
	void enrichReturnsTikTokUrlAndPrivacy() {
		RelayPromoAsset publicTikTok = new RelayPromoAsset();
		publicTikTok.setId(51L);
		publicTikTok.setAssetType(RelayPromoAssetType.VIDEO);
		publicTikTok.setStatus(RelayPromoAssetStatus.SCHEDULED);
		publicTikTok.setTitle("Public TikTok");
		publicTikTok.setDuration("0:20");
		publicTikTok.setSchedulePlatforms("tiktok");
		publicTikTok.setPostResultsJson(
				"{\"tiktok\":{\"status\":\"posted\",\"id\":\"pub_1\",\"privacy\":\"PUBLIC_TO_EVERYONE\",\"postId\":\"7456789012345678901\",\"username\":\"creator.one\"}}");

		RelayPromoAsset privateTikTok = new RelayPromoAsset();
		privateTikTok.setId(52L);
		privateTikTok.setAssetType(RelayPromoAssetType.VIDEO);
		privateTikTok.setStatus(RelayPromoAssetStatus.SCHEDULED);
		privateTikTok.setTitle("Private TikTok");
		privateTikTok.setDuration("0:20");
		privateTikTok.setSchedulePlatforms("tiktok");
		privateTikTok.setPostResultsJson(
				"{\"tiktok\":{\"status\":\"posted\",\"id\":\"pub_2\",\"privacy\":\"SELF_ONLY\"}}");

		when(channels.findByProductIdOrderByIdAsc(9L)).thenReturn(List.of());
		when(promoAssets.findByProductIdAndAssetTypeOrderByIdAsc(9L, RelayPromoAssetType.VIDEO))
				.thenReturn(List.of(publicTikTok, privateTikTok));
		when(promoAssets.findByProductIdAndAssetTypeOrderByIdAsc(9L, RelayPromoAssetType.IMAGE))
				.thenReturn(List.of());
		when(metrics.findByProductId(9L)).thenReturn(List.of());

		PromoteStateDto promote = reader.enrich(baseResponse(0, 0), 9L).promote();

		var pubPost = promote.videos().get(0).posts().get(0);
		assertEquals("tiktok", pubPost.platform());
		assertEquals("posted", pubPost.status());
		assertEquals("https://www.tiktok.com/@creator.one/video/7456789012345678901", pubPost.url());
		assertEquals("PUBLIC_TO_EVERYONE", pubPost.privacy());

		var privPost = promote.videos().get(1).posts().get(0);
		assertEquals("tiktok", privPost.platform());
		assertEquals("posted", privPost.status());
		assertNull(privPost.url());
		assertEquals("SELF_ONLY", privPost.privacy());
	}

	@Test
	void enrichOmitsNextApproveAtForPaidChannel() {
		RelayChannel paid = new RelayChannel();
		paid.setChannelType("paid");
		paid.setEnabled(true);
		paid.setSettingsJson("{\"nextApproveAt\":\"" + Instant.now().plusSeconds(3600) + "\"}");
		when(channels.findByProductIdOrderByIdAsc(9L)).thenReturn(List.of(paid));
		when(promoAssets.findByProductIdAndAssetTypeOrderByIdAsc(9L, RelayPromoAssetType.VIDEO)).thenReturn(List.of());
		when(promoAssets.findByProductIdAndAssetTypeOrderByIdAsc(9L, RelayPromoAssetType.IMAGE)).thenReturn(List.of());
		when(metrics.findByProductId(9L)).thenReturn(List.of());

		RelayProductResponse out = reader.enrich(baseResponse(0, 0), 9L);

		assertNull(out.distribute().get("paid").nextApproveAt());
	}

	private static RelayProductResponse baseResponse(int sales, double revenue) {
		return new RelayProductResponse(
				"9", "n", "", "guided", false, "", "", null, List.of(), null, null, List.of(), List.of(), null, null, null, Map.of(),
				List.of(), 0, null, null, null, List.of(), "publish", 7, List.of(), List.of(),
				new PublishStateDto(List.of(), Map.of(), Map.of(), null, "todo", null),
				Map.of(),
				new PromoteStateDto(List.of(), "todo", false),
				new MetricsDto(sales, revenue, 0, 0),
				BigDecimal.ZERO, null, true, null, null, null, false, "t", "t");
	}
}
