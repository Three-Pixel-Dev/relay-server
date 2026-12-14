package com.expnai.relay.features.distribute.seo;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

import com.expnai.relay.common.security.CredentialEncryptionService;
import com.expnai.relay.domain.entity.RelayChannel;
import com.expnai.relay.domain.entity.RelayProduct;
import com.expnai.relay.domain.entity.RelayServiceConnection;
import com.expnai.relay.domain.entity.RelayUser;
import com.expnai.relay.domain.entity.RelayWhopProduct;
import com.expnai.relay.domain.enums.RelayServiceStatus;
import com.expnai.relay.domain.repository.RelayChannelRepository;
import com.expnai.relay.domain.repository.RelayListingRepository;
import com.expnai.relay.domain.repository.RelayServiceConnectionRepository;
import com.expnai.relay.domain.repository.RelayWhopProductRepository;
import com.expnai.relay.features.distribute.click.MarketplaceClickRedirectService;
import com.expnai.relay.features.distribute.config.DistributeSeoProperties;
import com.expnai.relay.features.whop.client.WhopApiClient;
import com.expnai.relay.features.whop.service.WhopListingContentBuilder;
import com.fasterxml.jackson.databind.ObjectMapper;

@SuppressWarnings("unchecked")
class SeoTitleAbTestServiceTest {

	private RelayChannelRepository channels;
	private RelayWhopProductRepository whopProducts;
	private RelayServiceConnectionRepository connections;
	private CredentialEncryptionService encryption;
	private WhopApiClient whopApiClient;
	private MarketplaceClickRedirectService clickRedirectService;
	private SeoTitleAbTestService service;
	private RelayProduct product;

	@BeforeEach
	void setUp() {
		channels = mock(RelayChannelRepository.class);
		whopProducts = mock(RelayWhopProductRepository.class);
		connections = mock(RelayServiceConnectionRepository.class);
		encryption = mock(CredentialEncryptionService.class);
		whopApiClient = mock(WhopApiClient.class);
		clickRedirectService = new MarketplaceClickRedirectService(
				channels, whopProducts, "https://api.example.com");

		service = new SeoTitleAbTestService(
				new DistributeSeoProperties(),
				channels,
				mock(RelayListingRepository.class),
				whopProducts,
				connections,
				encryption,
				whopApiClient,
				clickRedirectService,
				new ObjectMapper());
		ReflectionTestUtils.setField(service, "publicApiUrl", "https://api.example.com/");

		RelayUser user = new RelayUser();
		user.setId(7L);
		product = new RelayProduct();
		product.setId(5L);
		product.setUser(user);

		RelayWhopProduct whop = new RelayWhopProduct();
		whop.setProduct(product);
		whop.setExternalProductId("prod_seo_1");
		whop.setDeliveryToken("tok_seo_1");
		when(whopProducts.findByProductId(5L)).thenReturn(Optional.of(whop));

		RelayServiceConnection conn = new RelayServiceConnection();
		conn.setEncryptedCredential("enc");
		conn.setStatus(RelayServiceStatus.CONNECTED);
		when(connections.findFirstByUserIdAndServiceIdIgnoreCaseAndStatusOrderByCreatedAtDesc(
				7L, "whop", RelayServiceStatus.CONNECTED)).thenReturn(Optional.of(conn));
		when(encryption.decrypt("enc")).thenReturn("whop-key");
	}

	@Test
	void syncStorefrontPixelKeepsAccessFooterWhenAddingAndRemovingPixel() {
		RelayChannel seoChannel = new RelayChannel();
		seoChannel.setId(42L);
		seoChannel.setEnabled(true);
		when(channels.findByProductIdAndChannelTypeIgnoreCase(5L, "seo")).thenReturn(Optional.of(seoChannel));
		when(whopApiClient.getProductDescription("whop-key", "prod_seo_1"))
				.thenReturn("A concise guide.");

		service.syncStorefrontPixel(product, true);

		ArgumentCaptor<Map<String, Object>> addCap = ArgumentCaptor.forClass(Map.class);
		verify(whopApiClient).updateProduct(eq("whop-key"), eq("prod_seo_1"), addCap.capture());
		String withPixel = String.valueOf(addCap.getValue().get("description"));
		assertTrue(withPixel.contains("https://api.example.com/api/public/deliveries/tok_seo_1"));
		assertTrue(withPixel.contains("https://api.example.com/api/go/42/pixel"));
		assertTrue(withPixel.length() <= WhopListingContentBuilder.WHOP_DESCRIPTION_LIMIT);

		// Turning pixel off removes the pixel but keeps the access footer
		when(whopApiClient.getProductDescription("whop-key", "prod_seo_1")).thenReturn(withPixel);
		service.syncStorefrontPixel(product, false);

		ArgumentCaptor<Map<String, Object>> removeCap = ArgumentCaptor.forClass(Map.class);
		verify(whopApiClient, org.mockito.Mockito.times(2))
				.updateProduct(eq("whop-key"), eq("prod_seo_1"), removeCap.capture());
		String withoutPixel = String.valueOf(removeCap.getAllValues().get(1).get("description"));
		assertTrue(withoutPixel.contains("https://api.example.com/api/public/deliveries/tok_seo_1"));
		assertFalse(withoutPixel.contains("/api/go/42/pixel"));
	}
}
