package com.expnai.relay.features.distribute.growth;

import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Locale;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.expnai.relay.common.exception.BusinessRuleException;
import com.expnai.relay.common.exception.ResourceNotFoundException;
import com.expnai.relay.common.security.CredentialEncryptionService;
import com.expnai.relay.domain.entity.RelayChannel;
import com.expnai.relay.domain.entity.RelayServiceConnection;
import com.expnai.relay.domain.entity.RelaySubscriber;
import com.expnai.relay.domain.enums.RelayServiceStatus;
import com.expnai.relay.domain.repository.RelayProductRepository;
import com.expnai.relay.domain.repository.RelayServiceConnectionRepository;
import com.expnai.relay.domain.repository.RelaySubscriberRepository;
import com.expnai.relay.features.beehiiv.BeehiivClient;

import lombok.RequiredArgsConstructor;

/** Sign-up, confirmation and unsubscribe for product samples and the weekly discovery email. */
@Service
@RequiredArgsConstructor
public class SubscriberService {

	/** Product id used for the weekly discovery list. */
	public static final long DISCOVERY = 0L;

	private static final Logger log = LoggerFactory.getLogger(SubscriberService.class);
	private static final Pattern EMAIL = Pattern.compile("^[^\\s@]+@[^\\s@]+\\.[^\\s@]{2,}$");
	private static final int SIGNUPS_PER_DAY = 50;
	/** All lists together; the mailbox also sends sign-in codes. */
	private static final int CONFIRMATIONS_PER_DAY = 50;
	private static final SecureRandom RANDOM = new SecureRandom();

	private final RelaySubscriberRepository subscribers;
	private final RelayProductRepository products;
	private final RelayServiceConnectionRepository connections;
	private final CredentialEncryptionService encryption;
	private final BeehiivClient beehiiv;
	private final DistributeMailService mail;
	private final DistributeProductReader reader;
	private final DistributeLinks links;
	private final LeadSequenceService sequence;

	@Transactional
	public void signup(Long productId, String rawEmail, String source) {
		String email = rawEmail == null ? "" : rawEmail.trim().toLowerCase(Locale.ROOT);
		if (email.length() > 320 || !EMAIL.matcher(email).matches()) {
			throw new BusinessRuleException("Enter a valid email address.");
		}
		String subject = "Confirm your email";
		String what = "the weekly RelayGuy \"new products\" email";
		if (productId != DISCOVERY) {
			if (reader.channel(productId, "leads") == null) {
				throw new ResourceNotFoundException("This sample is not available.");
			}
			String title = reader.title(products.findById(productId)
					.orElseThrow(() -> new ResourceNotFoundException("This sample is not available.")));
			subject = "Confirm to get your free sample of " + title;
			what = "the free sample of \"" + title + "\" and a few emails about it and the author's next product";
		}
		if (!mail.isConfigured()) {
			throw new BusinessRuleException("Email sign-up is not available right now.");
		}
		RelaySubscriber existing = subscribers.findByProductIdAndEmail(productId, email).orElse(null);
		if (existing != null && (existing.isActive()
				|| existing.getUpdatedAt().isAfter(Instant.now().minus(Duration.ofHours(1))))) {
			return;
		}
		if (subscribers.countByProductIdAndCreatedAtAfter(productId,
				Instant.now().minus(Duration.ofDays(1))) >= SIGNUPS_PER_DAY) {
			throw new BusinessRuleException("Too many sign-ups today. Try again tomorrow.");
		}
		if (subscribers.countByUpdatedAtAfterAndConfirmedAtIsNull(
				Instant.now().minus(Duration.ofDays(1))) >= CONFIRMATIONS_PER_DAY) {
			throw new BusinessRuleException("Too many sign-ups today. Try again tomorrow.");
		}
		RelaySubscriber subscriber = existing != null ? existing : new RelaySubscriber();
		subscriber.setProductId(productId);
		subscriber.setEmail(email);
		subscriber.setToken(newToken());
		subscriber.setSource(source != null && source.matches("[a-z]{1,30}") ? source : null);
		subscriber.setUnsubscribedAt(null);
		subscriber.setConfirmedAt(null);
		subscribers.save(subscriber);
		mail.send(email, subject, "You asked for " + what + ".\n\nConfirm your email:\n"
				+ links.confirm(subscriber.getToken()) + "\n\nIf this was not you, ignore this message.",
				subscriber.getToken());
	}

	/** Returns the product the address signed up for. */
	@Transactional
	public Long confirm(String token) {
		RelaySubscriber subscriber = require(token);
		if (subscriber.getConfirmedAt() == null) {
			subscriber.setConfirmedAt(Instant.now());
			subscriber.setUnsubscribedAt(null);
			subscribers.save(subscriber);
			if (subscriber.getProductId() != DISCOVERY) {
				addToBeehiiv(subscriber);
				RelayChannel leads = reader.channel(subscriber.getProductId(), "leads");
				// Nothing is mailed before the seller has approved the sequence once.
				if (leads != null && leads.getWeekNumber() != null && leads.getWeekNumber() > 0) {
					sequence.start(subscriber);
				}
			}
		}
		return subscriber.getProductId();
	}

	@Transactional
	public void unsubscribe(String token) {
		RelaySubscriber subscriber = require(token);
		if (subscriber.getUnsubscribedAt() == null) {
			subscriber.setUnsubscribedAt(Instant.now());
			subscribers.save(subscriber);
		}
	}

	private RelaySubscriber require(String token) {
		return subscribers.findByToken(token == null ? "" : token)
				.orElseThrow(() -> new ResourceNotFoundException("This link is no longer valid."));
	}

	/** Puts the reader on the seller's own list. A failure does not stop the sample. */
	private void addToBeehiiv(RelaySubscriber subscriber) {
		try {
			Long userId = products.findById(subscriber.getProductId()).orElseThrow().getUser().getId();
			RelayServiceConnection conn = connections
					.findFirstByUserIdAndServiceIdIgnoreCaseAndStatusOrderByCreatedAtDesc(
							userId, "beehiiv", RelayServiceStatus.CONNECTED)
					.orElse(null);
			if (conn == null || conn.getExternalAccountId() == null) {
				return;
			}
			beehiiv.createSubscription(encryption.decrypt(conn.getEncryptedCredential()),
					conn.getExternalAccountId(), subscriber.getEmail());
		}
		catch (Exception ex) {
			log.warn("Could not add a subscriber to beehiiv productId={}: {}",
					subscriber.getProductId(), ex.getMessage());
		}
	}

	private static String newToken() {
		byte[] bytes = new byte[24];
		RANDOM.nextBytes(bytes);
		return HexFormat.of().formatHex(bytes);
	}
}
