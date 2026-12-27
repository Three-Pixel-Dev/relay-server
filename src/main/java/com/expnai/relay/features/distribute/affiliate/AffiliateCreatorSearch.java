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

	/** The most one search adds. */
	public static final int CREATORS = 20;
	/** False in the channel settings when Whop did not switch the programme on. */
	public static final String PROGRAMME_ON = "programmeOn";
	static final String STARTED_AT = "creatorSearchStartedAt";

	private static final Logger log = LoggerFactory.getLogger(AffiliateCreatorSearch.class);
	private static final List<String> PLATFORMS = List.of("youtube", "instagram");
	private static final int QUERIES = 5;
	/** Each week starts further down, because the same words return the same creators. */
	private static final List<String> ANGLES = List.of("", " tips", " for beginners", " guide", " how to",
			" ideas", " advice", " coach", " blog", " mistakes",
			" routine", " community", " course", " review", " expert");
	/** A search this old was cut off by a restart. */
	private static final Duration GIVE_UP = Duration.ofMinutes(30);

	private final RelayAffiliateCreatorRepository creators;
	private final RelayChannelRepository channels;
	private final RelayProspectRepository prospects;
	private final RelayCreatorScoutService scout;
	private final TransactionTemplate transactions;
	private final ObjectMapper objectMapper;

	private record Plan(Long productId, String niche, int week, Set<String> skip) {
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

	@Async("affiliateSearchExecutor")
	public void findAsync(Long channelId) {
		find(channelId);
	}

	void find(Long channelId) {
		Plan plan = transactions.execute(status -> channels.findById(channelId)
				.filter(RelayChannel::isEnabled)
				.map(channel -> {
					// Again here: an earlier search in the queue clears the mark when it ends.
					start(channel);
					channels.save(channel);
					return plan(channel);
				})
				.orElse(null));
		if (plan == null) {
			return;
		}
		int added = 0;
		int failed = 0;
		for (int i = 0; i < QUERIES && added < CREATORS; i++) {
			String query = plan.niche() + ANGLES.get((plan.week() * QUERIES + i) % ANGLES.size());
			try {
				List<RelayScoutResultResponse> found = scout.scout(query, PLATFORMS, new ArrayList<>(plan.skip()));
				int room = CREATORS - added;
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
				? "The creator search did not work this time. It runs again when you approve the next week."
				: "No new creators found this time. RelayGuy looks again when you approve the next week.";
	}

	private Plan plan(RelayChannel channel) {
		RelayProduct product = channel.getProduct();
		String niche = product.getChosenPocket() != null && StringUtils.hasText(product.getChosenPocket().getNiche())
				? product.getChosenPocket().getNiche()
				: product.getName();
		if (!StringUtils.hasText(niche)) {
			niche = "digital products";
		}
		Set<String> skip = new HashSet<>();
		creators.findByProductId(product.getId()).forEach(creator -> skip.add(creator.getHandle()));
		prospects.findByUserIdOrderByCreatedAtDesc(product.getUser().getId()).stream()
				.map(RelayProspect::getHandle)
				.filter(StringUtils::hasText)
				.forEach(skip::add);
		return new Plan(product.getId(), niche.trim(),
				channel.getWeekNumber() != null ? channel.getWeekNumber() : 0, skip);
	}

	/** How many were new; -1 when the channel was turned off meanwhile. */
	private int save(Long channelId, Plan plan, List<RelayScoutResultResponse> found, int room) {
		RelayChannel channel = channels.findById(channelId).orElse(null);
		if (channel == null || !channel.isEnabled()) {
			return -1;
		}
		Set<String> emails = new HashSet<>();
		creators.findByProductId(plan.productId()).forEach(creator -> emails.add(key(creator.getEmail())));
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
		creator.setLinkToken(UUID.randomUUID().toString().replace("-", "").substring(0, 12));
		return creator;
	}

	private static String key(String email) {
		return email.trim().toLowerCase(Locale.ROOT);
	}

	private static String cut(String value, int max) {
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
