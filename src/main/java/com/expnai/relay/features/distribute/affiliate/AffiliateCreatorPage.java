package com.expnai.relay.features.distribute.affiliate;

import java.util.List;

/**
 * @param total creators that match the search
 * @param next pass as {@code before} for the next page; null on the last one
 * @param searching true while RelayGuy is still looking for creators
 * @param full true when the list has all the creators "Find more" may add
 */
public record AffiliateCreatorPage(List<AffiliateCreatorDto> items, long total, Long next, boolean searching,
		boolean full) {
}
