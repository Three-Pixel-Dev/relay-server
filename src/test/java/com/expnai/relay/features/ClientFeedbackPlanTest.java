package com.expnai.relay.features;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.Test;

import com.expnai.relay.common.security.CredentialEncryptionService;
import com.expnai.relay.domain.entity.RelayListing;
import com.expnai.relay.domain.entity.RelayProduct;
import com.expnai.relay.domain.entity.RelayServiceConnection;
import com.expnai.relay.domain.entity.RelayUser;
import com.expnai.relay.domain.enums.RelayServiceStatus;
import com.expnai.relay.domain.repository.RelayServiceConnectionRepository;
import com.expnai.relay.features.whop.client.WhopApiClient;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import com.expnai.relay.domain.entity.RelayWhopProduct;
import com.expnai.relay.domain.repository.RelayListingRepository;
import com.expnai.relay.domain.repository.RelayOrderRepository;
import com.expnai.relay.domain.repository.RelayWhopProductRepository;
import com.expnai.relay.features.ai.PocketLlmService.GeneratedPocket;
import com.expnai.relay.features.gmail.client.GmailMessageView;
import com.expnai.relay.features.gmail.reply.GmailReplyClassifier;
import com.expnai.relay.features.gmail.reply.ReplyClassification;
import com.expnai.relay.features.market.ApifyGoogleMarketClient;
import com.expnai.relay.features.market.MarketResearchPack;
import com.expnai.relay.features.market.MarketResearchPack.EtsyKeywordResult;
import com.expnai.relay.features.market.MarketResearchPack.GoogleSearchResult;
import com.expnai.relay.features.market.MarketResearchPack.GoogleTrendsResult;
import com.expnai.relay.features.market.MarketplaceKeywordCache;
import com.expnai.relay.features.market.PocketEvidenceAssembler;
import com.expnai.relay.features.market.PocketScoreCalculator;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import com.expnai.relay.features.partners.mail.OutreachComplianceFooter;
import com.expnai.relay.features.product.dto.response.RelayProductResponse;
import com.expnai.relay.features.product.dto.response.RelayProductResponse.PocketScoresDto;
import com.expnai.relay.features.product.dto.response.RelayProductResponse.PublishStateDto;
import com.expnai.relay.features.whop.service.RelayWhopCommerceReader;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

class ClientFeedbackPlanTest {

	private final ObjectMapper objectMapper = new ObjectMapper();

	private static GmailMessageView msg(String subject, String body) {
		return new GmailMessageView(
				"m1", "t1", "h1", "creator@example.com", "me@example.com", subject, body, body, List.of(), true);
	}

	@Test
	void gmailReplyClassifierHandlesDeclinesNegativesStopAndQuotedReplies() {
		GmailReplyClassifier classifier = new GmailReplyClassifier();

		assertEquals(ReplyClassification.HUMAN_OTHER,
				classifier.classify(msg("Re: outline", "hello"), "creator@example.com", "me@example.com", true));
		assertEquals(ReplyClassification.HUMAN_DECLINED,
				classifier.classify(msg("Re: outline", "Not interested, thanks."), "creator@example.com", "me@example.com", true));
		assertEquals(ReplyClassification.HUMAN_DECLINED,
				classifier.classify(msg("Re: outline", "Yes, sounds cool, but not now."), "creator@example.com", "me@example.com", true));
		assertEquals(ReplyClassification.UNSUBSCRIBE,
				classifier.classify(msg("Re: your email list", "STOP\n\nOn Mon, Me wrote:\n> Reply STOP"),
						"creator@example.com", "me@example.com", true));
		assertEquals(ReplyClassification.HUMAN_INTERESTED,
				classifier.classify(msg("Re: outline", "Yes! Send it over.\n\n> On Mon, Me wrote:\n> Want me to send?"),
						"creator@example.com", "me@example.com", true));
		// Quoted "STOP" in previous email must not trigger unsubscribe when new body is "Sounds good"
		assertEquals(ReplyClassification.HUMAN_INTERESTED,
				classifier.classify(msg("Re: outline", "Sounds good!\n\nOn Mon, Me wrote:\n> Reply STOP to unsubscribe."),
						"creator@example.com", "me@example.com", true));
		// Outlook-style quote with unquoted footer must still classify "Yes" as HUMAN_INTERESTED
		assertEquals(ReplyClassification.HUMAN_INTERESTED,
				classifier.classify(msg("RE: outline",
						"Yes, send the outline!\n\n-----Original Message-----\nFrom: me@example.com\nSent: Mon\n\n—\nReply STOP to unsubscribe."),
						"creator@example.com", "me@example.com", true));
		// Polite unsubscribes must be UNSUBSCRIBE (not HUMAN_DECLINED)
		assertEquals(ReplyClassification.UNSUBSCRIBE,
				classifier.classify(msg("Re: outline", "Please stop emailing me."), "creator@example.com", "me@example.com", true));
		assertEquals(ReplyClassification.UNSUBSCRIBE,
				classifier.classify(msg("Re: outline", "Please unsubscribe me"), "creator@example.com", "me@example.com", true));
		assertEquals(ReplyClassification.UNSUBSCRIBE,
				classifier.classify(msg("Re: outline", "Remove me from your list"), "creator@example.com", "me@example.com", true));
		// "pass this to my manager" is NOT a decline
		assertEquals(ReplyClassification.HUMAN_OTHER,
				classifier.classify(msg("Re: outline", "I'll pass this to my manager to review."), "creator@example.com", "me@example.com", true));
		// Plain "No" / "No." / "No, thank you" is a decline
		assertEquals(ReplyClassification.HUMAN_DECLINED,
				classifier.classify(msg("Re: outline", "No"), "creator@example.com", "me@example.com", true));
		assertEquals(ReplyClassification.HUMAN_DECLINED,
				classifier.classify(msg("Re: outline", "No."), "creator@example.com", "me@example.com", true));
		assertEquals(ReplyClassification.HUMAN_DECLINED,
				classifier.classify(msg("Re: outline", "No, thank you"), "creator@example.com", "me@example.com", true));
		// "Stop by anytime!" must NOT be treated as an unsubscribe
		assertEquals(ReplyClassification.HUMAN_OTHER,
				classifier.classify(msg("Re: outline", "Stop by anytime!"), "creator@example.com", "me@example.com", true));
		// Standalone "Please stop." IS an unsubscribe
		assertEquals(ReplyClassification.UNSUBSCRIBE,
				classifier.classify(msg("Re: outline", "Please stop."), "creator@example.com", "me@example.com", true));
		// Native email-client List-Unsubscribe mailto click (Subject: unsubscribe, empty body)
		GmailMessageView listUnsub = msg("unsubscribe", "");
		assertTrue(GmailReplyClassifier.isListUnsubscribeMailto(listUnsub));
		assertEquals(ReplyClassification.UNSUBSCRIBE,
				classifier.classify(listUnsub, "creator@example.com", "me@example.com", true));
	}

	private static ReplyClassification classifyBody(String body) {
		return new GmailReplyClassifier().classify(
				msg("Re: outline", body), "creator@example.com", "me@example.com", true);
	}

	@Test
	void gmailReplyClassifierHandlesSignaturesApostrophesAndFalseRemovals() {
		// STOP / No with a signature underneath
		assertEquals(ReplyClassification.UNSUBSCRIBE, classifyBody("STOP\n\nSent from my iPhone"));
		assertEquals(ReplyClassification.UNSUBSCRIBE, classifyBody("stop"));
		assertEquals(ReplyClassification.UNSUBSCRIBE, classifyBody("Stop."));
		assertEquals(ReplyClassification.UNSUBSCRIBE, classifyBody("STOP please"));
		assertEquals(ReplyClassification.UNSUBSCRIBE, classifyBody("stop emailing me"));
		assertEquals(ReplyClassification.HUMAN_DECLINED, classifyBody("No.\n\nBest,\nJohn"));
		assertEquals(ReplyClassification.HUMAN_DECLINED, classifyBody("No thanks"));
		assertEquals(ReplyClassification.HUMAN_DECLINED, classifyBody("no, thanks!"));
		// "Stop!" followed by a yes on the same line is interest, not an unsubscribe
		assertEquals(ReplyClassification.HUMAN_INTERESTED, classifyBody("Stop! This sounds great, yes"));
		// "remove me from CC" is not an unsubscribe
		assertEquals(ReplyClassification.HUMAN_INTERESTED,
				classifyBody("Yes, interested! Can you remove me from CC and loop in my manager?"));
		assertEquals(ReplyClassification.HUMAN_OTHER,
				classifyBody("Can you remove me from CC and loop in my manager?"));
		assertEquals(ReplyClassification.UNSUBSCRIBE, classifyBody("Please remove me."));
		// Curly apostrophes typed on phones
		assertEquals(ReplyClassification.HUMAN_DECLINED, classifyBody("I’ll pass"));
		assertEquals(ReplyClassification.HUMAN_INTERESTED, classifyBody("I’m in"));
		assertEquals(ReplyClassification.HUMAN_INTERESTED, classifyBody("Let’s do it"));
		// A first line starting with "From:" is not a quoted header
		assertEquals(ReplyClassification.HUMAN_INTERESTED, classifyBody("From: my side, yes"));
		// A real Outlook header block without the Original Message line is still cut
		assertEquals(ReplyClassification.HUMAN_INTERESTED, classifyBody(
				"Yes, send it\n\nFrom: me@example.com\nSent: Monday\nTo: creator@example.com\nSubject: outline\n\nReply STOP to unsubscribe."));
		assertEquals(ReplyClassification.HUMAN_INTERESTED, classifyBody("yes"));
	}

	@Test
	@SuppressWarnings("unchecked")
	void etsyCacheReturnsSampledResultWithNullCountWithoutNpe() throws Exception {
		StringRedisTemplate redis = mock(StringRedisTemplate.class);
		ValueOperations<String, String> ops = mock(ValueOperations.class);
		when(redis.opsForValue()).thenReturn(ops);
		EtsyKeywordResult sampled = new EtsyKeywordResult(
				"budget workbook", null, new BigDecimal("14.00"), new BigDecimal("7.00"), new BigDecimal("22.00"),
				"USD", List.of("Workbook 1"), "2026-12-09", "apify", true, 12);
		when(ops.get("relay:market:etsy:v2:budget workbook")).thenReturn(objectMapper.writeValueAsString(sampled));

		MarketplaceKeywordCache cache = new MarketplaceKeywordCache(redis, objectMapper);
		Optional<EtsyKeywordResult> hit = cache.get("budget workbook");
		assertTrue(hit.isPresent());
		assertTrue(hit.get().sampled());
		assertNull(hit.get().activeListingsCount());
		assertEquals(12, hit.get().effectiveSampledCount());
	}

	@Test
	void googleOrganicCountIsNotCappedAtFourTitles() throws Exception {
		ApifyGoogleMarketClient client = new ApifyGoogleMarketClient(objectMapper, "token", "search", "trends", 30);
		StringBuilder organic = new StringBuilder("[");
		for (int i = 1; i <= 10; i++) {
			if (i > 1) organic.append(",");
			organic.append("{\"title\":\"Organic Result ").append(i).append("\"}");
		}
		organic.append("]");
		JsonNode dataset = objectMapper.readTree("[{\"organicResults\":" + organic + "}]");
		GoogleSearchResult res = client.parseSearchDataset("budget workbook", dataset);
		assertEquals(4, res.topTitles().size());
		assertEquals(10, res.effectiveOrganicCount());
	}

	@Test
	void pocketScoreCalculatorLeavesPowerUnalteredByRankOffsetAndMatchesFormula() {
		PocketScoreCalculator calc = new PocketScoreCalculator();

		// $18.31 -> 30 + round(sqrt(18.31) * 8.8) = 30 + round(37.655) = 68
		// $10.20 -> 30 + round(sqrt(10.20) * 8.8) = 30 + round(28.105) = 58
		EtsyKeywordResult etsy1 = new EtsyKeywordResult(
				"sponsor playbook", 120, new BigDecimal("18.31"), new BigDecimal("10.00"), new BigDecimal("25.00"),
				"USD", List.of("Playbook A"), "2026-12-09", "etsy", false, 12);
		EtsyKeywordResult etsy2 = new EtsyKeywordResult(
				"pitch template", 120, new BigDecimal("10.20"), new BigDecimal("5.00"), new BigDecimal("15.00"),
				"USD", List.of("Template B"), "2026-12-09", "etsy", false, 12);
		EtsyKeywordResult etsy3 = new EtsyKeywordResult(
				"media kit", 120, new BigDecimal("18.31"), new BigDecimal("10.00"), new BigDecimal("40.00"),
				"USD", List.of("Kit C"), "2026-12-09", "etsy", false, 12);

		MarketResearchPack pack = new MarketResearchPack(
				"2026-12-09",
				List.of("sponsor playbook", "pitch template", "media kit"),
				List.of(etsy1, etsy2, etsy3),
				List.of(new GoogleSearchResult("sponsor playbook", 0, List.of("Result 1", "Result 2"), List.of(), "2026-12-09")),
				List.of(new GoogleTrendsResult("sponsor playbook", 0, 0, 0, "insufficient", "past 12 months", "2026-12-09", true)),
				List.of());

		List<GeneratedPocket> pockets = List.of(
				new GeneratedPocket("Sponsor Playbook", "Creator Economy", "sponsor playbook", "Sponsorships",
						"Creators struggle with deals", null, List.of(), true, true),
				new GeneratedPocket("Pitch Template", "Creator Economy", "pitch template", "Outreach",
						"Creators struggle with outreach", null, List.of(), false, true),
				new GeneratedPocket("Media Kit", "Creator Economy", "media kit", "Pricing",
						"Creators struggle with pricing", null, List.of(), false, true));

		List<PocketScoresDto> scores = calc.calculateAll(pockets, pack, null);
		assertEquals(68, scores.get(0).power(), "$18.31 median without spread bonus should stay exact 68 (no rank offset)");
		assertEquals(58, scores.get(1).power(), "$10.20 median without spread bonus should stay exact 58 (no rank offset)");
		assertEquals(72, scores.get(2).power(), "$18.31 median with $30 spread bonus should be 68 + 4 = 72");
		assertTrue(scores.get(2).powerWhy().contains("+4 wide price spread"));
		assertTrue(scores.get(0).worseWhy().contains("too little search volume"));
		assertTrue(scores.get(0).worseWhy().contains("sponsor playbook"));
	}

	@Test
	void apifyTrendsMarksInsufficientDataWhenFewerThanSixPoints() throws Exception {
		ApifyGoogleMarketClient client = new ApifyGoogleMarketClient(objectMapper, "token", "search", "trends", 30);
		JsonNode sparseDataset = objectMapper.readTree("""
				[
				  {
				    "interestOverTime_timelineData": [
				      {"formattedTime": "Nov 2026", "value": [100], "hasData": [true]},
				      {"formattedTime": "Dec 2026", "value": [80], "hasData": [true]}
				    ]
				  }
				]
				""");
		GoogleTrendsResult result = client.parseTrendsDataset("niche keyword", sparseDataset);
		assertTrue(result.insufficientData());
	}

	@Test
	void etsySampledResultHasUnknownCountAndHonestEvidenceText() {
		EtsyKeywordResult sampled = new EtsyKeywordResult(
				"budget workbook", null, new BigDecimal("14.00"), new BigDecimal("7.00"), new BigDecimal("22.00"),
				"USD", List.of("Workbook 1"), "2026-12-09", "apify", true, 12);
		assertFalse(sampled.hasRealCount());
		assertNull(sampled.activeListingsCount());

		MarketResearchPack pack = new MarketResearchPack(
				"2026-12-09",
				List.of("budget workbook"),
				List.of(sampled),
				List.of(new GoogleSearchResult("budget workbook", 0, List.of("A", "B", "C"), List.of(), "2026-12-09")),
				List.of(new GoogleTrendsResult("budget workbook", 0, 0, 0, "insufficient", "past 12 months", "2026-12-09", true)),
				List.of());

		String prompt = pack.toPromptText();
		assertTrue(prompt.contains("sample of 12 listings (total unavailable)"));
		assertTrue(prompt.contains("3 organic results on page 1"));
		assertTrue(prompt.contains("not enough search volume"));

		GeneratedPocket pocket = new GeneratedPocket(
				"Budget Workbook", "Finance", "budget workbook", "Budgeting",
				"People struggle to track bills", null, List.of("Your sources: grounded in budgeting"), true, true);
		List<String> bullets = new PocketEvidenceAssembler().assemble(pocket, pack, null);
		assertTrue(bullets.stream().anyMatch(b -> b.contains("sample of 12 listings (total unavailable)")));
		assertTrue(bullets.stream().anyMatch(b -> b.contains("3 organic results on page 1")));
		assertTrue(bullets.stream().anyMatch(b -> b.contains("not enough search volume")));
	}

	@Test
	void outreachComplianceFooterIncludesPostalAddress() {
		String withAddress = OutreachComplianceFooter.append("Hi there", "me@example.com", "123 Main St, Austin, TX 78701");
		assertTrue(withAddress.contains("Reply STOP to unsubscribe."));
		assertTrue(withAddress.contains("123 Main St, Austin, TX 78701"));
	}

	@Test
	void whopCommerceReaderBuildsStoreUrlFromProductRoute() {
		assertEquals("https://whop.com/my-cool-product", RelayWhopCommerceReader.buildStoreUrl("my-cool-product"));
		assertEquals("https://whop.com/my-cool-product", RelayWhopCommerceReader.buildStoreUrl("/my-cool-product"));
		assertNull(RelayWhopCommerceReader.buildStoreUrl("  "));

		RelayWhopProductRepository whopRepo = mock(RelayWhopProductRepository.class);
		RelayListingRepository listingRepo = mock(RelayListingRepository.class);
		RelayOrderRepository orderRepo = mock(RelayOrderRepository.class);

		RelayWhopProduct whop = new RelayWhopProduct();
		whop.setCheckoutUrl("https://whop.com/checkout/plan_123");
		whop.setProductRoute("six-figure-sponsor-playbook");
		when(whopRepo.findByProductId(10L)).thenReturn(Optional.of(whop));
		when(listingRepo.findFirstByProductIdAndPlatformIgnoreCase(10L, "whop"))
				.thenReturn(Optional.of(new RelayListing()));
		when(orderRepo.findByProductIdOrderByOrderedAtDesc(10L)).thenReturn(List.of());

		RelayProductResponse base = mock(RelayProductResponse.class);
		when(base.publish()).thenReturn(new PublishStateDto(List.of(), Map.of(), Map.of(), null, "todo", null));
		when(base.withCommerce(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any()))
				.thenAnswer(inv -> {
					PublishStateDto pub = inv.getArgument(1);
					@SuppressWarnings("unchecked")
					Map<String, Object> whopListing = (Map<String, Object>) pub.listings().get("whop");
					assertEquals("https://whop.com/six-figure-sponsor-playbook", whopListing.get("storeUrl"));
					return base;
				});

		RelayWhopCommerceReader reader = new RelayWhopCommerceReader(whopRepo, listingRepo, orderRepo);
		reader.enrich(base, 10L);
	}

	@Test
	void whopRouteBackfillFallsBackToRedirectUrlWhenProductIdLookupFails() throws Exception {
		RelayWhopProductRepository whopRepo = mock(RelayWhopProductRepository.class);
		RelayServiceConnectionRepository connRepo = mock(RelayServiceConnectionRepository.class);
		CredentialEncryptionService crypto = mock(CredentialEncryptionService.class);
		WhopApiClient api = mock(WhopApiClient.class);
		PlatformTransactionManager txManager = mock(PlatformTransactionManager.class);

		RelayUser user = new RelayUser();
		user.setId(7L);
		RelayProduct product = new RelayProduct();
		product.setUser(user);
		RelayWhopProduct whop = new RelayWhopProduct();
		whop.setId(3L);
		whop.setProduct(product);
		whop.setExternalProductId("prod_deleted");
		whop.setDeliveryToken("tok123");
		when(whopRepo.findById(3L)).thenReturn(Optional.of(whop));
		RelayServiceConnection conn = new RelayServiceConnection();
		conn.setEncryptedCredential("enc");
		when(connRepo.findFirstByUserIdAndServiceIdIgnoreCaseAndStatusOrderByCreatedAtDesc(
				7L, "whop", RelayServiceStatus.CONNECTED)).thenReturn(Optional.of(conn));
		when(crypto.decrypt("enc")).thenReturn("key");
		when(api.findProductById("key", "prod_deleted")).thenThrow(new RuntimeException("404"));
		when(api.findExistingProductByRedirectUrl("key", "https://api.example.com/api/public/deliveries/tok123"))
				.thenReturn(Optional.of(new WhopApiClient.WhopProduct("prod_new", "/my-store-playbook")));

		RelayWhopCommerceReader reader = new RelayWhopCommerceReader(
				whopRepo, mock(RelayListingRepository.class), mock(RelayOrderRepository.class));
		ReflectionTestUtils.setField(reader, "connectionRepository", connRepo);
		ReflectionTestUtils.setField(reader, "credentialEncryptionService", crypto);
		ReflectionTestUtils.setField(reader, "whopApiClient", api);
		ReflectionTestUtils.setField(reader, "transactionTemplate", new TransactionTemplate(txManager));
		ReflectionTestUtils.setField(reader, "publicApiUrl", "https://api.example.com/");

		java.lang.reflect.Method backfill = RelayWhopCommerceReader.class
				.getDeclaredMethod("backfillProductRoute", Long.class);
		backfill.setAccessible(true);
		backfill.invoke(reader, 3L);

		assertEquals("my-store-playbook", whop.getProductRoute());
		org.mockito.Mockito.verify(whopRepo).save(whop);
	}

	@Test
	void whopCommerceReaderFullRouteBuildsFullStoreUrlAndSchedulesNoLookup() {
		RelayWhopProductRepository whopRepo = mock(RelayWhopProductRepository.class);
		RelayListingRepository listingRepo = mock(RelayListingRepository.class);
		RelayOrderRepository orderRepo = mock(RelayOrderRepository.class);
		WhopApiClient api = mock(WhopApiClient.class);

		RelayWhopProduct whop = new RelayWhopProduct();
		whop.setId(11L);
		whop.setCheckoutUrl("https://whop.com/checkout/plan_123");
		whop.setProductRoute("vinn-s-shop/the-borderless-wedding-gift-guide");
		when(whopRepo.findByProductId(10L)).thenReturn(Optional.of(whop));
		when(listingRepo.findFirstByProductIdAndPlatformIgnoreCase(10L, "whop"))
				.thenReturn(Optional.of(new RelayListing()));
		when(orderRepo.findByProductIdOrderByOrderedAtDesc(10L)).thenReturn(List.of());

		RelayProductResponse base = mock(RelayProductResponse.class);
		when(base.publish()).thenReturn(new PublishStateDto(List.of(), Map.of(), Map.of(), null, "todo", null));
		when(base.withCommerce(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(),
				org.mockito.ArgumentMatchers.any())).thenAnswer(inv -> {
			PublishStateDto pub = inv.getArgument(1);
			@SuppressWarnings("unchecked")
			Map<String, Object> whopListing = (Map<String, Object>) pub.listings().get("whop");
			assertEquals("https://whop.com/vinn-s-shop/the-borderless-wedding-gift-guide",
					whopListing.get("storeUrl"));
			return base;
		});

		RelayWhopCommerceReader reader = new RelayWhopCommerceReader(whopRepo, listingRepo, orderRepo);
		ReflectionTestUtils.setField(reader, "whopApiClient", api);
		ReflectionTestUtils.setField(reader, "backgroundExecutor", (java.util.concurrent.Executor) r -> r.run());

		reader.enrich(base, 10L);

		org.mockito.Mockito.verify(api, org.mockito.Mockito.never()).findProductById(
				org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString());
		org.mockito.Mockito.verify(api, org.mockito.Mockito.never()).findExistingProductByRedirectUrl(
				org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString());
	}

	@Test
	void whopCommerceReaderLegacyRouteKeepsOldLinkAndUpgradesRowInBackground() throws Exception {
		RelayWhopProductRepository whopRepo = mock(RelayWhopProductRepository.class);
		RelayListingRepository listingRepo = mock(RelayListingRepository.class);
		RelayOrderRepository orderRepo = mock(RelayOrderRepository.class);
		RelayServiceConnectionRepository connRepo = mock(RelayServiceConnectionRepository.class);
		CredentialEncryptionService crypto = mock(CredentialEncryptionService.class);
		WhopApiClient api = mock(WhopApiClient.class);
		PlatformTransactionManager txManager = mock(PlatformTransactionManager.class);

		RelayUser user = new RelayUser();
		user.setId(7L);
		RelayProduct product = new RelayProduct();
		product.setUser(user);
		RelayWhopProduct whop = new RelayWhopProduct();
		whop.setId(12L);
		whop.setProduct(product);
		whop.setExternalProductId("prod_legacy");
		whop.setDeliveryToken("tok_legacy");
		whop.setCheckoutUrl("https://whop.com/checkout/plan_legacy");
		whop.setProductRoute("the-borderless-wedding-gift-guide");
		when(whopRepo.findByProductId(10L)).thenReturn(Optional.of(whop));
		when(whopRepo.findById(12L)).thenReturn(Optional.of(whop));
		when(listingRepo.findFirstByProductIdAndPlatformIgnoreCase(10L, "whop"))
				.thenReturn(Optional.of(new RelayListing()));
		when(orderRepo.findByProductIdOrderByOrderedAtDesc(10L)).thenReturn(List.of());
		RelayServiceConnection conn = new RelayServiceConnection();
		conn.setEncryptedCredential("enc");
		when(connRepo.findFirstByUserIdAndServiceIdIgnoreCaseAndStatusOrderByCreatedAtDesc(
				7L, "whop", RelayServiceStatus.CONNECTED)).thenReturn(Optional.of(conn));
		when(crypto.decrypt("enc")).thenReturn("key");
		when(api.findProductById("key", "prod_legacy")).thenReturn(
				Optional.of(new WhopApiClient.WhopProduct("prod_legacy",
						"vinn-s-shop/the-borderless-wedding-gift-guide")));

		RelayProductResponse base = mock(RelayProductResponse.class);
		when(base.publish()).thenReturn(new PublishStateDto(List.of(), Map.of(), Map.of(), null, "todo", null));
		when(base.withCommerce(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(),
				org.mockito.ArgumentMatchers.any())).thenAnswer(inv -> {
			PublishStateDto pub = inv.getArgument(1);
			@SuppressWarnings("unchecked")
			Map<String, Object> whopListing = (Map<String, Object>) pub.listings().get("whop");
			// This response still shows the old link; the row is upgraded for the next load.
			assertEquals("https://whop.com/the-borderless-wedding-gift-guide", whopListing.get("storeUrl"));
			return base;
		});

		RelayWhopCommerceReader reader = new RelayWhopCommerceReader(whopRepo, listingRepo, orderRepo);
		ReflectionTestUtils.setField(reader, "connectionRepository", connRepo);
		ReflectionTestUtils.setField(reader, "credentialEncryptionService", crypto);
		ReflectionTestUtils.setField(reader, "whopApiClient", api);
		ReflectionTestUtils.setField(reader, "transactionTemplate", new TransactionTemplate(txManager));
		ReflectionTestUtils.setField(reader, "backgroundExecutor", (java.util.concurrent.Executor) r -> r.run());
		ReflectionTestUtils.setField(reader, "publicApiUrl", "https://api.example.com/");

		reader.enrich(base, 10L);

		assertEquals("vinn-s-shop/the-borderless-wedding-gift-guide", whop.getProductRoute());
		org.mockito.Mockito.verify(whopRepo).save(whop);
	}

	@Test
	void whopCommerceReaderLookupWithoutShopKeepsRowAndBacksOff() throws Exception {
		RelayWhopProductRepository whopRepo = mock(RelayWhopProductRepository.class);
		RelayListingRepository listingRepo = mock(RelayListingRepository.class);
		RelayOrderRepository orderRepo = mock(RelayOrderRepository.class);
		RelayServiceConnectionRepository connRepo = mock(RelayServiceConnectionRepository.class);
		CredentialEncryptionService crypto = mock(CredentialEncryptionService.class);
		WhopApiClient api = mock(WhopApiClient.class);
		PlatformTransactionManager txManager = mock(PlatformTransactionManager.class);

		RelayUser user = new RelayUser();
		user.setId(7L);
		RelayProduct product = new RelayProduct();
		product.setUser(user);
		RelayWhopProduct whop = new RelayWhopProduct();
		whop.setId(13L);
		whop.setProduct(product);
		whop.setExternalProductId("prod_bare");
		whop.setDeliveryToken("tok_bare");
		whop.setCheckoutUrl("https://whop.com/checkout/plan_bare");
		whop.setProductRoute("old-slug");
		when(whopRepo.findByProductId(10L)).thenReturn(Optional.of(whop));
		when(whopRepo.findById(13L)).thenReturn(Optional.of(whop));
		when(listingRepo.findFirstByProductIdAndPlatformIgnoreCase(10L, "whop"))
				.thenReturn(Optional.of(new RelayListing()));
		when(orderRepo.findByProductIdOrderByOrderedAtDesc(10L)).thenReturn(List.of());
		RelayServiceConnection conn = new RelayServiceConnection();
		conn.setEncryptedCredential("enc");
		when(connRepo.findFirstByUserIdAndServiceIdIgnoreCaseAndStatusOrderByCreatedAtDesc(
				7L, "whop", RelayServiceStatus.CONNECTED)).thenReturn(Optional.of(conn));
		when(crypto.decrypt("enc")).thenReturn("key");
		when(api.findProductById("key", "prod_bare"))
				.thenReturn(Optional.of(new WhopApiClient.WhopProduct("prod_bare", "still-bare")));

		RelayProductResponse base = mock(RelayProductResponse.class);
		when(base.publish()).thenReturn(new PublishStateDto(List.of(), Map.of(), Map.of(), null, "todo", null));
		when(base.withCommerce(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(),
				org.mockito.ArgumentMatchers.any())).thenAnswer(inv -> base);

		RelayWhopCommerceReader reader = new RelayWhopCommerceReader(whopRepo, listingRepo, orderRepo);
		ReflectionTestUtils.setField(reader, "connectionRepository", connRepo);
		ReflectionTestUtils.setField(reader, "credentialEncryptionService", crypto);
		ReflectionTestUtils.setField(reader, "whopApiClient", api);
		ReflectionTestUtils.setField(reader, "transactionTemplate", new TransactionTemplate(txManager));
		ReflectionTestUtils.setField(reader, "backgroundExecutor", (java.util.concurrent.Executor) r -> r.run());
		ReflectionTestUtils.setField(reader, "publicApiUrl", "https://api.example.com/");

		reader.enrich(base, 10L);
		reader.enrich(base, 10L);

		assertEquals("old-slug", whop.getProductRoute());
		org.mockito.Mockito.verify(whopRepo, org.mockito.Mockito.never()).save(whop);
		org.mockito.Mockito.verify(api, org.mockito.Mockito.times(1)).findProductById("key", "prod_bare");
	}

	@Test
	void oneClickUnsubscribeTokenRoundTripsAndRejectsTampering() {
		var tokens = new com.expnai.relay.features.partners.mail.OutreachUnsubscribeTokenService(
				"secret", "https://api.example.com/");
		String url = tokens.oneClickUrl(42L, "Creator@Example.com");
		assertTrue(url.startsWith("https://api.example.com/api/public/outreach/unsubscribe/"));
		String token = url.substring(url.lastIndexOf('/') + 1);
		var payload = tokens.verify(token).orElseThrow();
		assertEquals(42L, payload.userId());
		assertEquals("creator@example.com", payload.email());

		String forged = tokens.sign(43L, "creator@example.com").split("\\.")[0] + "." + token.split("\\.")[1];
		assertTrue(tokens.verify(forged).isEmpty());
		assertTrue(tokens.verify("garbage").isEmpty());
		assertTrue(new com.expnai.relay.features.partners.mail.OutreachUnsubscribeTokenService("other", "https://api.example.com")
				.verify(token).isEmpty());
		// No https public URL: no one-click link, mailto only
		assertNull(new com.expnai.relay.features.partners.mail.OutreachUnsubscribeTokenService("secret", "")
				.oneClickUrl(42L, "a@b.com"));

		String header = OutreachComplianceFooter.listUnsubscribeHeader("me@example.com", url);
		assertEquals("<" + url + ">, <mailto:me@example.com?subject=unsubscribe>", header);
		assertTrue(OutreachComplianceFooter.hasOneClickUrl(header));
		assertFalse(OutreachComplianceFooter.hasOneClickUrl(OutreachComplianceFooter.listUnsubscribeHeader("me@example.com")));
	}
}
