package com.expnai.relay.features.promote.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import com.expnai.relay.domain.entity.RelayListing;
import com.expnai.relay.domain.entity.RelayPocket;
import com.expnai.relay.domain.entity.RelayProduct;
import com.expnai.relay.domain.repository.RelayListingRepository;

class PromoPromiseResolverTest {

	@Test
	void listingPreferredOverPocket() {
		assertEquals("Turn messy notes into 30 days of content",
				PromoPromiseResolver.derive("Turn messy notes into 30 days of content",
						"I help busy creators turn messy notes into 30 days of content without spreadsheets", null));
	}

	@Test
	void truncatedListingSkipped() {
		assertEquals("Turn messy notes into 30 days of content without spreadsheets",
				PromoPromiseResolver.derive("Turn messy notes into 30 days of…",
						"I help busy creators turn messy notes into 30 days of content without spreadsheets", null));
		assertEquals("Turn messy notes into 30 days of content without spreadsheets",
				PromoPromiseResolver.derive("Turn messy notes into 30 days of...",
						"I help busy creators turn messy notes into 30 days of content without spreadsheets", null));
	}

	@Test
	void pocketRuleWithAndWithoutTo() {
		assertEquals("Turn messy notes into 30 days of content without spreadsheets",
				PromoPromiseResolver.derive(null,
						"I help busy creators turn messy notes into 30 days of content without spreadsheets", null));
		assertEquals("Turn messy notes into 30 days of content without spreadsheets",
				PromoPromiseResolver.derive(null,
						"I help busy creators to turn messy notes into 30 days of content without spreadsheets", null));
		assertEquals("Turn messy notes into 30 days of content without spreadsheets",
				PromoPromiseResolver.derive(null,
						"We help busy creators turn messy notes into 30 days of content without spreadsheets", null));
	}

	@Test
	void unknownVerbUsesHelpingFallback() {
		assertEquals("Helping busy creators do the thing without spreadsheets",
				PromoPromiseResolver.derive(null, "I help busy creators do the thing without spreadsheets", null));
	}

	@Test
	void pronounRewrite() {
		assertEquals("Turn your messy notes into your 30 days of content",
				PromoPromiseResolver.derive(null,
						"I help busy creators turn their messy notes into their 30 days of content", null));
	}

	@Test
	void longTextDropsWithoutClauseThenEllipsizes() {
		String longHeadline = "I help busy creators turn messy notes into 30 days of content without rigid spreadsheets and endless planning sessions";
		String result = PromoPromiseResolver.derive(null, longHeadline, null);
		assertTrue(result.length() <= 70, result);
		assertTrue(result.startsWith("Turn messy notes"), result);
	}

	@Test
	void pocketRuleExamples() {
		assertEquals("Recover faster without having to quit training",
				PromoPromiseResolver.derive(null, "I help runners recover faster without having to quit training", null));
		assertEquals("Prepare weekly lessons and save hours without stress",
				PromoPromiseResolver.derive(null, "I help teachers prepare weekly lessons and save hours without stress", null));
		assertEquals("Helping creators who struggle to finish projects launch a course",
				PromoPromiseResolver.derive(null, "I help creators who struggle to finish projects launch a course without overwhelm", null));
		assertEquals("Launch your first course without paid ads",
				PromoPromiseResolver.derive(null, "I help book authors launch their first course without paid ads", null));
		assertEquals("Finish your thesis without burnout",
				PromoPromiseResolver.derive(null, "I help master students finish their thesis without burnout", null));
		assertEquals("Build your offer",
				PromoPromiseResolver.derive(null, "I help coaches and consultants build your offer", null));
		assertEquals("Helping coaches and build your offer",
				PromoPromiseResolver.derive(null, "I help coaches and build your offer", null));
		assertEquals("I helped busy creators turn messy notes into 30 days of content",
				PromoPromiseResolver.derive(null, "I helped busy creators turn messy notes into 30 days of content", null));
	}

	@Test
	void clampedListingWithoutEllipsisSkipped() {
		assertEquals("Turn messy notes into 30 days of content without spreadsheets",
				PromoPromiseResolver.derive("Turn messy notes into 30 days of",
						"I help busy creators turn messy notes into 30 days of content without spreadsheets", null));
		assertEquals("Turn messy notes into 30 days of content",
				PromoPromiseResolver.derive("Turn messy notes into 30 days of content",
						"I help busy creators turn messy notes into 30 days of content without spreadsheets", null));
	}

	@Test
	void rawTruncatedListingSkipped() {
		assertEquals("Turn messy notes into 30 days of content without rigid spreadsheets",
				PromoPromiseResolver.derive(
						"I help ADHD creators turn messy notes into 30 days of content without rigid",
						"I help ADHD creators turn messy notes into 30 days of content without rigid spreadsheets", null));
		assertEquals("Turn messy notes into 30 days of content without rigid spreadsheets",
				PromoPromiseResolver.derive(
						"  i   help   ADHD creators turn messy notes into 30 days of content without rigid  ",
						"I help ADHD creators turn messy notes into 30 days of content without rigid spreadsheets", null));
	}

	@Test
	void startsWithKnownVerbAmbiguousRule() {
		assertTrue(PromoPromiseResolver.startsWithKnownVerb("Finish your thesis without burnout"));
		assertTrue(PromoPromiseResolver.startsWithKnownVerb("Run your first 5k"));
		assertFalse(PromoPromiseResolver.startsWithKnownVerb("Run fast"));
		assertFalse(PromoPromiseResolver.startsWithKnownVerb("Book authors launch courses"));
		assertFalse(PromoPromiseResolver.startsWithKnownVerb("30 days of content from messy notes"));
	}

	@Test
	void allNullReturnsNull() {
		assertNull(PromoPromiseResolver.derive(null, null, null));
		assertNull(PromoPromiseResolver.derive("  ", "  ", "Plain Title"));
	}

	@Test
	void bookTitleFallbackRequiresVerbOrHowTo() {
		assertEquals("Turn messy notes into 30 days of content",
				PromoPromiseResolver.derive(null, null, "Kill the Spreadsheet: Turn messy notes into 30 days of content"));
		assertNull(PromoPromiseResolver.derive(null, null, "Kill the Spreadsheet: A Visual Guide"));
	}

	@Test
	void resolveUsesListingRepositoryAndPocket() {
		RelayListingRepository repo = Mockito.mock(RelayListingRepository.class);
		RelayListing listing = new RelayListing();
		listing.setHeadline("Turn messy notes into 30 days of content");
		RelayProduct product = Mockito.mock(RelayProduct.class);
		Mockito.when(product.getId()).thenReturn(1L);
		Mockito.when(repo.findFirstByProductIdAndPlatformIgnoreCase(1L, "whop"))
				.thenReturn(Optional.of(listing));
		PromoPromiseResolver resolver = new PromoPromiseResolver(repo);
		assertEquals("Turn messy notes into 30 days of content", resolver.resolve(product, "Any Book"));
	}

	@Test
	void resolveFallsBackToPocketWhenNoListing() {
		RelayListingRepository repo = Mockito.mock(RelayListingRepository.class);
		RelayPocket pocket = new RelayPocket();
		pocket.setHeadline("I help busy creators turn messy notes into 30 days of content without spreadsheets");
		RelayProduct product = Mockito.mock(RelayProduct.class);
		Mockito.when(product.getId()).thenReturn(2L);
		Mockito.when(product.getChosenPocket()).thenReturn(pocket);
		Mockito.when(repo.findFirstByProductIdAndPlatformIgnoreCase(2L, "whop"))
				.thenReturn(Optional.empty());
		PromoPromiseResolver resolver = new PromoPromiseResolver(repo);
		assertEquals("Turn messy notes into 30 days of content without spreadsheets",
				resolver.resolve(product, "Any Book"));
	}
}
