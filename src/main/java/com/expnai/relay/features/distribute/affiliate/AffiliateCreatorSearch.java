package com.expnai.relay.features.distribute.affiliate;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.StringUtils;

import com.expnai.relay.domain.entity.RelayAffiliateCreator;
import com.expnai.relay.domain.entity.RelayChannel;
import com.expnai.relay.domain.entity.RelayProduct;
import com.expnai.relay.domain.entity.RelayProspect;
import com.expnai.relay.domain.repository.RelayAffiliateCreatorRepository;
import com.expnai.relay.domain.repository.RelayChannelRepository;
import com.expnai.relay.domain.repository.RelayProspectRepository;
import com.expnai.relay.features.partners.dto.response.RelayScoutResultResponse;
import com.expnai.relay.features.partners.scout.RelayCreatorScoutService;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

import lombok.RequiredArgsConstructor;

/** Fills the Affiliates list with the same creator search as Partners. */
@Service
@RequiredArgsConstructor
public class AffiliateCreatorSearch {

	/** The most one search adds, and the list size at which "Find more" stops. */
	public static final int CREATORS = 20;
	/** False in the channel settings when Whop did not switch the programme on. */
	public static final String PROGRAMME_ON = "programmeOn";
	static final String STARTED_AT = "creatorSearchStartedAt";
	/** How many searches ran, so the next one uses other words. */
	private static final String SEARCHES = "creatorSearches";

	private static final Logger log = LoggerFactory.getLogger(AffiliateCreatorSearch.class);
	private static final List<String> PLATFORMS = List.of("youtube", "instagram");
	private static final int QUERIES = 5;
	/** Each search starts further down, because the same words return the same creators. */
	private static final List<String> ANGLES = List.of("", " tips", " for beginners", " guide", " how to",
			" ideas", " advice", " coach", " blog", " mistakes",
			" routine", " community", " course", " review", " expert",
			" inspiration", " checklist", " planner", " diy", " podcast",
			" shop", " creator", " vlog", " influencer", " templates",
			" workshop", " tutorial", " newsletter", " stories", " hacks");
	/** A search this old was cut off by a restart. */
	private static final Duration GIVE_UP = Duration.ofMinutes(30);

	private final RelayAffiliateCreatorRepository creators;
	private final RelayChannelRepository channels;
	private final RelayProspectRepository prospects;
	private final RelayCreatorScoutService scout;
	private final TransactionTemplate transactions;
	private final ObjectMapper objectMapper;

	private record Plan(Long productId, String niche, int round, int room, Set<String> skip) {
	}

	/** Marks the first search as started; false when the list already has creators or Whop said no. */
	public boolean startFirst(RelayChannel channel) {
		return creators.countByProductId(channel.getProduct().getId()) == 0 && start(channel);
	}

	/** Marks a search as started. The caller saves the channel, then calls {@link #findAsync} after commit. */
	public boolean start(RelayChannel channel) {
		Map<String, Object> settings = read(channel);
		if (Boolean.FALSE.equals(settings.get(PROGRAMME_ON))) {
			return false;
		}
		settings.put(STARTED_AT, Instant.now().toString());
		settings.put("note", "Looking for creators in your niche. This takes a few minutes.");
		write(channel, settings);
		return true;
	}

	public boolean isRunning(RelayChannel channel) {
		if (!channel.isEnabled() || !(read(channel).get(STARTED_AT) instanceof String started)) {
			return false;
		}
		try {
			return Instant.parse(started).plus(GIVE_UP).isAfter(Instant.now());
		}
		catch (Exception ex) {
			return false;
		}
	}

	/** True when "Find more" has nothing left to add. */
	public boolean isFull(Long productId) {
		return creators.countByProductId(productId) >= CREATORS;
	}

	@Async("affiliateSearchExecutor")
	public void findAsync(Long channelId) {
		find(channelId, false);
	}

	/** Like {@link #findAsync}, but stops when the whole list has {@link #CREATORS}. */
	@Async("affiliateSearchExecutor")
	public void fillAsync(Long channelId) {
		find(channelId, true);
	}

	void find(Long channelId, boolean fill) {
		Plan plan = transactions.execute(status -> channels.findById(channelId)
				.filter(RelayChannel::isEnabled)
				.map(channel -> {
					// Again here: an earlier search in the queue clears the mark when it ends.
					start(channel);
					Plan next = plan(channel, fill);
					channels.save(channel);
					return next;
				})
				.orElse(null));
		if (plan == null) {
			return;
		}
		int added = 0;
		int failed = 0;
		for (int i = 0; i < QUERIES && added < plan.room(); i++) {
			String query = plan.niche() + ANGLES.get((plan.round() * QUERIES + i) % ANGLES.size());
			try {
				List<RelayScoutResultResponse> found = scout.scout(query, PLATFORMS, new ArrayList<>(plan.skip()));
				int room = plan.room() - added;
				Integer saved = transactions.execute(status -> save(channelId, plan, found, room));
				if (saved == null || saved < 0) {
					return;
				}
				added += saved;
			}
			catch (RuntimeException ex) {
				failed++;
				log.warn("Affiliate creator search failed channelId={}: {}", channelId, ex.getMessage());
			}
		}
		String note = note(added, failed == QUERIES);
		transactions.executeWithoutResult(status -> channels.findById(channelId).ifPresent(channel -> {
			Map<String, Object> settings = read(channel);
			settings.remove(STARTED_AT);
			settings.put("note", note);
			write(channel, settings);
			channels.save(channel);
		}));
		log.info("Affiliate creator search done channelId={} added={}", channelId, added);
	}

	private static String note(int added, boolean allFailed) {
		if (added > 0) {
			return "Found " + added + (added == 1 ? " new creator." : " new creators.")
					+ " Get a link for each one and send it with your pitch.";
		}
		return allFailed
				? "The creator search did not work this time. Press Find more to try again."
				: "No new creators found this time. Press Find more to try other words.";
	}

	/** Also counts this search in the channel settings. */
	private Plan plan(RelayChannel channel, boolean fill) {
		RelayProduct product = channel.getProduct();
		String niche = product.getChosenPocket() != null && StringUtils.hasText(product.getChosenPocket().getNiche())
				? product.getChosenPocket().getNiche()
				: product.getName();
		if (!StringUtils.hasText(niche)) {
			niche = "digital products";
		}
		Set<String> skip = new HashSet<>();
		List<RelayAffiliateCreator> known = creators.findByProductId(product.getId());
		known.stream().map(RelayAffiliateCreator::getHandle).filter(StringUtils::hasText).forEach(skip::add);
		prospects.findByUserIdOrderByCreatedAtDesc(product.getUser().getId()).stream()
				.map(RelayProspect::getHandle)
				.filter(StringUtils::hasText)
				.forEach(skip::add);
		Map<String, Object> settings = read(channel);
		int week = channel.getWeekNumber() != null ? channel.getWeekNumber() : 0;
		// Turning on clears the count. A list that is already there used this week's words.
		int round = settings.get(SEARCHES) instanceof Number searches ? searches.intValue()
				: known.isEmpty() ? week : week + 1;
		settings.put(SEARCHES, round + 1);
		write(channel, settings);
		int room = fill ? Math.max(0, CREATORS - known.size()) : CREATORS;
		return new Plan(product.getId(), niche.trim(), round, room, skip);
	}

	/** How many were new; -1 when the channel was turned off meanwhile. */
	private int save(Long channelId, Plan plan, List<RelayScoutResultResponse> found, int room) {
		RelayChannel channel = channels.findById(channelId).orElse(null);
		if (channel == null || !channel.isEnabled()) {
			return -1;
		}
		Set<String> emails = new HashSet<>();
		// Read again each time: the seller can add creators while this search runs.
		for (RelayAffiliateCreator known : creators.findByProductId(plan.productId())) {
			emails.add(key(known.getEmail()));
			if (StringUtils.hasText(known.getHandle())) {
				plan.skip().add(known.getHandle());
			}
		}
		int saved = 0;
		for (RelayScoutResultResponse result : found) {
			if (saved >= room) {
				break;
			}
			if (!StringUtils.hasText(result.handle()) || !StringUtils.hasText(result.email())) {
				continue;
			}
			boolean newHandle = plan.skip().add(result.handle());
			if (!newHandle || !emails.add(key(result.email()))) {
				continue;
			}
			creators.save(creator(plan.productId(), result));
			saved++;
		}
		return saved;
	}

	private static RelayAffiliateCreator creator(Long productId, RelayScoutResultResponse result) {
		RelayAffiliateCreator creator = new RelayAffiliateCreator();
		creator.setProductId(productId);
		creator.setPlatform(cut(StringUtils.hasText(result.plat()) ? result.plat() : "youtube", 30));
		creator.setHandle(cut(result.handle(), 255));
		creator.setName(cut(StringUtils.hasText(result.name()) ? result.name() : result.handle(), 255));
		creator.setEmail(cut(result.email().trim(), 320));
		creator.setUrl(cut(result.url(), 2000));
		creator.setFollowers(cut(result.followers(), 50));
		creator.setLinkToken(newToken());
		return creator;
	}

	static String newToken() {
		return UUID.randomUUID().toString().replace("-", "").substring(0, 12);
	}

	static String key(String email) {
		return email.trim().toLowerCase(Locale.ROOT);
	}

	static String cut(String value, int max) {
		return value == null || value.length() <= max ? value : value.substring(0, max);
	}

	private Map<String, Object> read(RelayChannel channel) {
		String json = channel.getSettingsJson();
		if (!StringUtils.hasText(json)) {
			return new LinkedHashMap<>();
		}
		try {
			return objectMapper.readValue(json, new TypeReference<>() {
			});
		}
		catch (Exception ex) {
			throw new IllegalStateException("Could not read the affiliates settings", ex);
		}
	}

	private void write(RelayChannel channel, Map<String, Object> settings) {
		try {
			channel.setSettingsJson(objectMapper.writeValueAsString(settings));
		}
		catch (Exception ex) {
			throw new IllegalStateException("Could not save the affiliates settings", ex);
		}
	}
}
