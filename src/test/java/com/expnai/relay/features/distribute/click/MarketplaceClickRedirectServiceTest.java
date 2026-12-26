package com.expnai.relay.features.distribute.click;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.test.util.ReflectionTestUtils;

import com.expnai.relay.domain.entity.RelayChannel;
import com.expnai.relay.domain.entity.RelayProduct;
import com.expnai.relay.domain.entity.RelayWhopProduct;
import com.expnai.relay.domain.repository.RelayChannelRepository;
import com.expnai.relay.domain.repository.RelayWhopProductRepository;
import com.expnai.relay.features.whop.service.WhopChannelCheckoutService;

class MarketplaceClickRedirectServiceTest {

	private RelayChannelRepository channels;
	private RelayWhopProductRepository whopProducts;
	private MarketplaceClickRedirectService service;

	@BeforeEach
	void setUp() {
		channels = mock(RelayChannelRepository.class);
		whopProducts = mock(RelayWhopProductRepository.class);
		service = new MarketplaceClickRedirectService(
				channels, whopProducts, "https://portal.relayguy.com");
	}

	@Test
	void publicTrackUrlUsesConfiguredBase() {
		assertEquals("https://portal.relayguy.com/api/go/42", service.publicTrackUrl(42L));
		assertEquals("/api/go/42", MarketplaceClickRedirectService.relativeTrackPath(42L));
		assertNull(new MarketplaceClickRedirectService(channels, whopProducts, "")
				.publicTrackUrl(42L));
	}

	@Test
	void pageViewIncrementsWithoutRedirect() {
		RelayChannel channel = new RelayChannel();
		channel.setId(42L);
		channel.setChannelType("seo");
		channel.setEnabled(true);
		when(channels.findById(42L)).thenReturn(Optional.of(channel));
		when(channels.incrementClicks(42L)).thenReturn(1);

		ResponseEntity<Void> response = service.recordPageView(42L);

		assertEquals(HttpStatus.NO_CONTENT, response.getStatusCode());
		verify(channels).incrementClicks(42L);
	}

	@Test
	void redirectIncrementsAndFound() {
		RelayProduct product = new RelayProduct();
		product.setId(9L);
		RelayChannel channel = new RelayChannel();
		channel.setId(42L);
		channel.setChannelType("seo");
		channel.setEnabled(true);
		channel.setProduct(product);
		RelayWhopProduct whop = new RelayWhopProduct();
		whop.setCheckoutUrl("https://whop.com/checkout/plan_abc");

		when(channels.findById(42L)).thenReturn(Optional.of(channel));
		when(whopProducts.findByProductId(9L)).thenReturn(Optional.of(whop));
		when(channels.incrementClicks(42L)).thenReturn(1);

		ResponseEntity<Void> response = service.redirect(42L);

		assertEquals(HttpStatus.FOUND, response.getStatusCode());
		assertEquals("https://whop.com/checkout/plan_abc",
				response.getHeaders().getFirst(HttpHeaders.LOCATION));
		verify(channels).incrementClicks(42L);
	}

	@Test
	void buyGoesToTheChannelsCheckoutWithoutCountingAListingView() {
		RelayProduct product = new RelayProduct();
		product.setId(9L);
		RelayChannel channel = new RelayChannel();
		channel.setId(43L);
		channel.setChannelType("relay");
		channel.setEnabled(true);
		channel.setProduct(product);
		WhopChannelCheckoutService checkouts = mock(WhopChannelCheckoutService.class);
		when(channels.findById(43L)).thenReturn(Optional.of(channel));
		when(checkouts.checkoutUrl(channel)).thenReturn("https://whop.com/checkout/ch_1");
		ReflectionTestUtils.setField(service, "channelCheckouts", checkouts);

		ResponseEntity<Void> response = service.buy(43L);

		assertEquals(HttpStatus.FOUND, response.getStatusCode());
		assertEquals("https://whop.com/checkout/ch_1", response.getHeaders().getFirst(HttpHeaders.LOCATION));
		verify(channels, never()).incrementClicks(43L);
	}

	@Test
	void trackingPixelIsAddedOnceAndRemoved() {
		String url = "https://portal.relayguy.com/api/go/17/pixel";
		String once = MarketplaceClickRedirectService.withTrackingPixel("A short guide.", url);
		assertEquals("A short guide.\n\n![](" + url + ")", once);
		assertEquals(once, MarketplaceClickRedirectService.withTrackingPixel(once, url));
		assertEquals("A short guide.", MarketplaceClickRedirectService.stripTrackingPixel(once));
	}

	@Test
	void redirectMissingChannelIs404() {
		when(channels.findById(99L)).thenReturn(Optional.empty());
		ResponseEntity<Void> response = service.redirect(99L);
		assertEquals(HttpStatus.NOT_FOUND, response.getStatusCode());
		verify(channels, never()).incrementClicks(99L);
	}

	@Test
	void redirectDisabledChannelIs410() {
		RelayChannel channel = new RelayChannel();
		channel.setId(7L);
		channel.setChannelType("seo");
		channel.setEnabled(false);
		when(channels.findById(7L)).thenReturn(Optional.of(channel));

		ResponseEntity<Void> response = service.redirect(7L);

		assertEquals(HttpStatus.GONE, response.getStatusCode());
		verify(channels, never()).incrementClicks(7L);
	}

	@Test
	void redirectNonSeoChannelIs404() {
		RelayChannel channel = new RelayChannel();
		channel.setId(8L);
		channel.setChannelType("pinterest");
		channel.setEnabled(true);
		when(channels.findById(8L)).thenReturn(Optional.of(channel));

		ResponseEntity<Void> response = service.redirect(8L);

		assertEquals(HttpStatus.NOT_FOUND, response.getStatusCode());
		verify(channels, never()).incrementClicks(8L);
	}
}
