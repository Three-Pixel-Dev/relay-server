package com.expnai.relay.features.distribute.growth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.expnai.relay.common.exception.ResourceNotFoundException;
import com.expnai.relay.domain.entity.RelayBrand;
import com.expnai.relay.domain.entity.RelayChannel;
import com.expnai.relay.domain.entity.RelayProduct;
import com.expnai.relay.domain.entity.RelaySection;
import com.expnai.relay.domain.repository.RelayBrandRepository;
import com.expnai.relay.domain.repository.RelayChannelRepository;
import com.expnai.relay.domain.repository.RelayProductRepository;
import com.expnai.relay.domain.repository.RelaySectionRepository;
import com.expnai.relay.domain.repository.RelayWhopProductRepository;
import com.expnai.relay.features.product.storage.FileStorageService;
import com.fasterxml.jackson.databind.ObjectMapper;

class StorefrontCoverTest {

	@TempDir
	Path root;

	private final RelayBrandRepository brands = mock(RelayBrandRepository.class);
	private final RelaySectionRepository sections = mock(RelaySectionRepository.class);
	private final RelayChannelRepository channels = mock(RelayChannelRepository.class);
	private final RelayProductRepository products = mock(RelayProductRepository.class);
	private final DistributeEventService events = mock(DistributeEventService.class);
	private final DiscoveryIssueService discovery = mock(DiscoveryIssueService.class);
	private final RelayBrand brand = new RelayBrand();
	private DistributeProductReader reader;
	private DistributePublicController controller;

	@BeforeEach
	void setUp() {
		reader = new DistributeProductReader(brands, sections, mock(RelayWhopProductRepository.class), channels,
				new FileStorageService(root.toString()), new ObjectMapper());
		controller = new DistributePublicController(products, reader, events, mock(SubscriberService.class),
				discovery, new DistributeLinks("https://web.test", "https://api.test"));
		when(brands.findByProductId(1L)).thenReturn(Optional.of(brand));
		when(discovery.items(anyString()))
				.thenReturn(List.of(new DiscoveryIssueService.Item(1L, "Guide", "Ann", "https://api.test/api/go/3")));
		brand.setCoverImageKeysJson("[\"a.png\",\"b.png\",null]");
	}

	private DistributePublicController.StorefrontItem item() {
		return (DistributePublicController.StorefrontItem) ((List<?>) controller.storefront().getData().get("items"))
				.get(0);
	}

	@Test
	void theCoverIsTheOneTheSellerPicked() throws Exception {
		Files.writeString(root.resolve("a.png"), "a");
		Files.writeString(root.resolve("b.png"), "b");
		brand.setCoverVariant(1);
		assertEquals("b.png", reader.cover(1L).getFileName().toString());
		brand.setCoverVariant(2);
		assertEquals("a.png", reader.cover(1L).getFileName().toString());
	}

	@Test
	void aMissingBrokenOrOutsideFileMeansNoCover() {
		assertNull(reader.cover(1L));
		brand.setCoverImageKeysJson("[\"../secret.png\"]");
		assertNull(reader.cover(1L));
		brand.setCoverImageKeysJson("not json");
		assertNull(reader.cover(1L));
		assertNull(item().coverUrl());
	}

	@Test
	void openingTheStorefrontIsNotCountedAsAProductView() throws Exception {
		Files.writeString(root.resolve("a.png"), "a");
		RelaySection section = new RelaySection();
		section.setText("# Start\nPlan the week first.");
		when(sections.findByProductIdOrderBySortOrderAscIdAsc(1L)).thenReturn(List.of(section));

		var item = item();

		assertEquals("https://api.test/api/public/distribute/products/1/cover", item.coverUrl());
		assertEquals("Plan the week first.", item.preview());
		assertEquals("https://api.test/api/go/3", item.link());
		verifyNoInteractions(events);
	}

	@Test
	void theCoverOfAProductWithNoChannelOnIsHidden() throws Exception {
		Files.writeString(root.resolve("a.png"), "a");
		assertThrows(ResourceNotFoundException.class, () -> controller.cover(1L));

		when(channels.findByProductIdAndEnabledTrueOrderByIdAsc(1L)).thenReturn(List.of(new RelayChannel()));
		when(products.findById(any())).thenReturn(Optional.of(new RelayProduct()));
		assertEquals(200, controller.cover(1L).getStatusCode().value());
	}

	@Test
	void theProductPageCarriesItsCoverAndCountsEachView() throws Exception {
		when(channels.findByProductIdAndEnabledTrueOrderByIdAsc(1L)).thenReturn(List.of(new RelayChannel()));
		RelayProduct product = new RelayProduct();
		product.setId(1L);
		when(products.findById(1L)).thenReturn(Optional.of(product));
		assertNull(controller.product(1L, "relay").getData().coverUrl());

		Files.writeString(root.resolve("a.png"), "a");
		assertEquals("https://api.test/api/public/distribute/products/1/cover",
				controller.product(1L, "relay").getData().coverUrl());
		verify(events, times(2)).record(1L, "relay", "view");
	}
}
