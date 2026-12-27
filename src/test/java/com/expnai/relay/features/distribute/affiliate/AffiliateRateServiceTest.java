package com.expnai.relay.features.distribute.affiliate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.expnai.relay.common.exception.BusinessRuleException;
import com.expnai.relay.common.exception.ResourceNotFoundException;
import com.expnai.relay.common.security.CredentialEncryptionService;
import com.expnai.relay.domain.entity.RelayChannel;
import com.expnai.relay.domain.entity.RelayListing;
import com.expnai.relay.domain.entity.RelayProduct;
import com.expnai.relay.domain.entity.RelayServiceConnection;
import com.expnai.relay.domain.entity.RelayWhopProduct;
import com.expnai.relay.domain.repository.RelayChannelRepository;
import com.expnai.relay.domain.repository.RelayListingRepository;
import com.expnai.relay.domain.repository.RelayProductRepository;
import com.expnai.relay.domain.repository.RelayServiceConnectionRepository;
import com.expnai.relay.domain.repository.RelayWhopProductRepository;
import com.expnai.relay.features.whop.client.WhopApiClient;
import com.expnai.relay.features.whop.service.WhopAffiliateRate;
import com.fasterxml.jackson.databind.ObjectMapper;

class AffiliateRateServiceTest {

	private static final BigDecimal FORTY = new BigDecimal("40.00");

	private final RelayProductRepository products = mock(RelayProductRepository.class);
	private final RelayWhopProductRepository whopProducts = mock(RelayWhopProductRepository.class);
	private final RelayListingRepository listings = mock(RelayListingRepository.class);
	private final RelayChannelRepository channels = mock(RelayChannelRepository.class);
	private final RelayServiceConnectionRepository connections = mock(RelayServiceConnectionRepository.class);
	private final CredentialEncryptionService encryption = mock(CredentialEncryptionService.class);
	private final WhopApiClient whop = mock(WhopApiClient.class);
	private final AffiliateRateService service = new AffiliateRateService(products, whopProducts, listings, channels,
			connections, encryption, whop, new TransactionTemplate(mock(PlatformTransactionManager.class)),
			new ObjectMapper());

	private final RelayWhopProduct row = new RelayWhopProduct();
	private final RelayListing listing = new RelayListing();
	private final RelayChannel channel = new RelayChannel();

	@BeforeEach
	void setUp() {
		RelayProduct product = new RelayProduct();
		product.setId(5L);
		row.setExternalProductId("prod_1");
		row.setAffiliateRate(new BigDecimal("30.00"));
		listing.setAffiliateRate(BigDecimal.ZERO);
		channel.setSettingsJson("{\"programmeOn\":true,\"affiliateRate\":30,"
				+ "\"pitch\":\"I made Keep 50% for people. Affiliates earn 30% on every sale via Whop.\","
				+ "\"note\":\"Affiliate programme is on in Whop at 30%. Approve a week to find more creators.\"}");
		RelayServiceConnection connection = new RelayServiceConnection();
		connection.setEncryptedCredential("enc");
		when(encryption.decrypt("enc")).thenReturn("key");
		when(products.findByIdAndUserId(5L, 3L)).thenReturn(Optional.of(product));
		when(products.findByIdAndUserIdForUpdate(5L, 3L)).thenReturn(Optional.of(product));
		when(whopProducts.findByProductId(5L)).thenReturn(Optional.of(row));
		when(listings.findFirstByProductIdAndPlatformIgnoreCase(5L, "whop")).thenReturn(Optional.of(listing));
		when(channels.findByProductIdAndChannelTypeIgnoreCase(5L, "affiliates")).thenReturn(Optional.of(channel));
		when(connections.findFirstByUserIdAndServiceIdIgnoreCaseAndStatusOrderByCreatedAtDesc(any(), any(), any()))
				.thenReturn(Optional.of(connection));
	}

	@Test
	void theCommissionChangesOnWhopTheListingAndTheCard() {
		when(whop.updateAffiliateRate("key", "prod_1", FORTY)).thenReturn(true);

		assertEquals(FORTY, service.change(3L, 5L, new BigDecimal("40")));

		assertEquals(FORTY, row.getAffiliateRate());
		assertEquals(FORTY, listing.getAffiliateRate());
		assertEquals(true, listing.getAffiliateVerified());
		String card = channel.getSettingsJson();
		assertTrue(card.contains("I made Keep 50% for people. Affiliates earn 40% on every sale"), card);
		assertTrue(card.contains("is on in Whop at 40%."), card);
		assertTrue(card.contains("\"programmeOn\":true"), card);
	}

	@Test
	void nothingIsSavedWhenWhopKeepsTheOldRateOrIsNotConnected() {
		when(whop.updateAffiliateRate("key", "prod_1", FORTY)).thenReturn(false);
		assertThrows(BusinessRuleException.class, () -> service.change(3L, 5L, FORTY));

		when(connections.findFirstByUserIdAndServiceIdIgnoreCaseAndStatusOrderByCreatedAtDesc(any(), any(), any()))
				.thenReturn(Optional.empty());
		assertThrows(BusinessRuleException.class, () -> service.change(3L, 5L, FORTY));
		assertThrows(ResourceNotFoundException.class, () -> service.change(4L, 5L, FORTY));

		verify(listings, never()).save(any());
		verify(whopProducts, never()).save(any());
	}

	@Test
	void beforePublishingItIsSavedInTheDraftWithoutWhop() {
		when(whopProducts.findByProductId(5L)).thenReturn(Optional.empty());
		when(listings.findFirstByProductIdAndPlatformIgnoreCase(5L, "whop")).thenReturn(Optional.empty());
		when(channels.findByProductIdAndChannelTypeIgnoreCase(5L, "affiliates")).thenReturn(Optional.empty());

		service.change(3L, 5L, FORTY);

		verifyNoInteractions(whop);
		ArgumentCaptor<RelayListing> saved = ArgumentCaptor.forClass(RelayListing.class);
		verify(listings).save(saved.capture());
		assertEquals(FORTY, saved.getValue().getAffiliateRate());
		assertEquals("whop", saved.getValue().getPlatform());
	}

	@Test
	void aLiveProductShowsWhatWhopWasToldAndADraftShowsThePublishPage() {
		assertEquals(BigDecimal.ZERO, WhopAffiliateRate.saved(row, listing));
		row.setCheckoutUrl("https://whop.com/checkout/plan_1");
		assertEquals(new BigDecimal("30.00"), WhopAffiliateRate.saved(row, listing));
		assertNull(WhopAffiliateRate.saved(null, null));
	}
}
