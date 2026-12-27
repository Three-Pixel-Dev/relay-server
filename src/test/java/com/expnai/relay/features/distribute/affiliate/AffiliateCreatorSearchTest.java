package com.expnai.relay.features.distribute.affiliate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.stream.IntStream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.expnai.relay.domain.entity.RelayAffiliateCreator;
import com.expnai.relay.domain.entity.RelayChannel;
import com.expnai.relay.domain.entity.RelayProduct;
import com.expnai.relay.domain.entity.RelayProspect;
import com.expnai.relay.domain.entity.RelayUser;
import com.expnai.relay.domain.repository.RelayAffiliateCreatorRepository;
import com.expnai.relay.domain.repository.RelayChannelRepository;
import com.expnai.relay.domain.repository.RelayProspectRepository;
import com.expnai.relay.features.partners.dto.response.RelayScoutResultResponse;
import com.expnai.relay.features.partners.scout.RelayCreatorScoutService;
import com.fasterxml.jackson.databind.ObjectMapper;

class AffiliateCreatorSearchTest {

	private final RelayAffiliateCreatorRepository creators = mock(RelayAffiliateCreatorRepository.class);
	private final RelayChannelRepository channels = mock(RelayChannelRepository.class);
	private final RelayProspectRepository prospects = mock(RelayProspectRepository.class);
	private final RelayCreatorScoutService scout = mock(RelayCreatorScoutService.class);
	private final AffiliateCreatorSearch search = new AffiliateCreatorSearch(creators, channels, prospects, scout,
			new TransactionTemplate(mock(PlatformTransactionManager.class)), new ObjectMapper());
	private final List<RelayAffiliateCreator> saved = new ArrayList<>();
	private final RelayChannel channel = new RelayChannel();

	@BeforeEach
	void setUp() {
		RelayUser user = new RelayUser();
		user.setId(3L);
		RelayProduct product = new RelayProduct();
		product.setId(5L);
		product.setUser(user);
		product.setName("budgeting");
		channel.setId(9L);
		channel.setProduct(product);
		channel.setEnabled(true);
		channel.setSettingsJson("{\"programmeOn\":true,\"pitch\":\"Hi\"}");
		when(channels.findById(9L)).thenReturn(Optional.of(channel));
		when(creators.findByProductId(5L)).thenAnswer(call -> List.copyOf(saved));
		when(creators.countByProductId(5L)).thenAnswer(call -> (long) saved.size());
		when(creators.save(any())).thenAnswer(call -> {
			saved.add(call.getArgument(0));
			return call.getArgument(0);
		});
	}

	private static RelayScoutResultResponse found(String handle, String email) {
		return new RelayScoutResultResponse(handle, handle, "youtube", "youtube.com/" + handle, "10k", "n", "s", "", "",
				email);
	}

	@Test
	void savesNewCreatorsOnceAndEndsTheSearch() {
		when(scout.scout(anyString(), anyList(), anyList())).thenReturn(List.of(
				found("@a", "a@mail.com"), found("@b", "A@mail.com"), found("@c", "")));
		assertTrue(search.startFirst(channel));
		assertTrue(search.isRunning(channel));

		search.find(9L, false);

		assertEquals(1, saved.size());
		assertEquals("a@mail.com", saved.get(0).getEmail());
		assertFalse(search.isRunning(channel));
		assertTrue(channel.getSettingsJson().contains("Found 1 new creator."));
		assertTrue(channel.getSettingsJson().contains("\"pitch\":\"Hi\""));
	}

	@Test
	void stopsAtTwenty() {
		when(scout.scout(anyString(), anyList(), anyList())).thenReturn(
				IntStream.range(0, 30).mapToObj(i -> found("@h" + i, "h" + i + "@mail.com")).toList());
		search.find(9L, false);
		assertEquals(20, saved.size());
		verify(scout, times(1)).scout(anyString(), anyList(), anyList());
	}

	@Test
	void skipsPartnersAndLooksOnYoutubeAndInstagram() {
		RelayProspect partner = new RelayProspect();
		partner.setHandle("@partner");
		when(prospects.findByUserIdOrderByCreatedAtDesc(3L)).thenReturn(List.of(partner));
		@SuppressWarnings("unchecked")
		ArgumentCaptor<List<String>> skip = ArgumentCaptor.forClass(List.class);

		search.find(9L, false);

		verify(scout, times(5)).scout(anyString(), org.mockito.ArgumentMatchers.eq(List.of("youtube", "instagram")),
				skip.capture());
		assertTrue(skip.getValue().contains("@partner"));
		assertTrue(channel.getSettingsJson().contains("No new creators found this time."));
	}

	@Test
	void eachWeekSearchesOtherWords() {
		search.find(9L, false);
		verify(scout).scout(org.mockito.ArgumentMatchers.eq("budgeting"), anyList(), anyList());
		channel.setWeekNumber(1);
		search.find(9L, false);
		verify(scout).scout(org.mockito.ArgumentMatchers.eq("budgeting ideas"), anyList(), anyList());
	}

	@Test
	void aBrokenSearchSaysSo() {
		when(scout.scout(anyString(), anyList(), anyList())).thenThrow(new IllegalStateException("down"));
		search.find(9L, false);
		assertTrue(channel.getSettingsJson().contains("did not work this time"));
		assertFalse(search.isRunning(channel));
	}

	@Test
	void turningOnAgainKeepsTheListAndDoesNotSearch() {
		saved.add(new RelayAffiliateCreator());
		assertFalse(search.startFirst(channel));
	}

	@Test
	void approvingMarksTheSearchAndTheWorkerCanStillStartIt() {
		assertTrue(search.start(channel));
		assertTrue(search.start(channel));
	}

	@Test
	void findMoreFillsTheListToTwentyAndKeepsTheOldOnes() {
		for (int i = 0; i < 17; i++) {
			RelayAffiliateCreator old = new RelayAffiliateCreator();
			old.setHandle("@h" + i);
			old.setEmail("h" + i + "@mail.com");
			saved.add(old);
		}
		when(scout.scout(anyString(), anyList(), anyList())).thenReturn(
				IntStream.range(10, 40).mapToObj(i -> found("@h" + i, "h" + i + "@mail.com")).toList());

		search.find(9L, true);

		assertEquals(20, saved.size());
		assertEquals(20, saved.stream().map(RelayAffiliateCreator::getEmail).distinct().count());
		assertTrue(search.isFull(5L));
		assertTrue(channel.getSettingsJson().contains("Found 3 new creators."));
	}

	@Test
	void searchingAgainInTheSameWeekUsesOtherWords() {
		search.find(9L, true);
		search.find(9L, true);
		verify(scout, times(1)).scout(org.mockito.ArgumentMatchers.eq("budgeting"), anyList(), anyList());
		verify(scout, times(1)).scout(org.mockito.ArgumentMatchers.eq("budgeting ideas"), anyList(), anyList());
	}

	@Test
	void doesNotSearchWhileWhopRefusedOrTheChannelIsOff() {
		channel.setSettingsJson("{\"programmeOn\":false}");
		assertFalse(search.startFirst(channel));

		channel.setEnabled(false);
		search.find(9L, false);
		verify(scout, never()).scout(any(), any(), any());
	}
}
