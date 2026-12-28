package com.expnai.relay.features.distribute.affiliate;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;

import org.junit.jupiter.api.Test;

import com.expnai.relay.domain.entity.RelayChannel;
import com.expnai.relay.domain.repository.RelayChannelRepository;

class AffiliateRecoveryServiceTest {

	@Test
	void onApplicationReadySwallowsRuntimeException() {
		RelayChannelRepository channels = mock(RelayChannelRepository.class);
		AffiliateCreatorSearch search = mock(AffiliateCreatorSearch.class);
		when(channels.findByChannelTypeIgnoreCaseAndEnabledTrue("affiliates"))
				.thenThrow(new RuntimeException("db down"));

		AffiliateRecoveryService svc = new AffiliateRecoveryService(channels, search);
		assertDoesNotThrow(svc::onApplicationReady);
	}

	@Test
	void oneFailingChannelDoesNotStopOthers() {
		RelayChannelRepository channels = mock(RelayChannelRepository.class);
		AffiliateCreatorSearch search = mock(AffiliateCreatorSearch.class);
		RelayChannel bad = new RelayChannel();
		bad.setId(1L);
		RelayChannel good = new RelayChannel();
		good.setId(2L);
		when(channels.findByChannelTypeIgnoreCaseAndEnabledTrue("affiliates")).thenReturn(List.of(bad, good));
		when(search.isRunning(bad)).thenReturn(true);
		when(search.isRunning(good)).thenReturn(true);
		doThrow(new RuntimeException("rejected")).when(search).findAsync(1L);

		new AffiliateRecoveryService(channels, search).onApplicationReady();
		verify(search).findAsync(2L);
	}
}
