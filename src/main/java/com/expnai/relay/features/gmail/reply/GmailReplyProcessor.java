package com.expnai.relay.features.gmail.reply;

import java.time.Instant;
import java.util.List;
import java.util.Locale;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.expnai.relay.domain.entity.RelayGmailMailbox;
import com.expnai.relay.domain.entity.RelayOutreachMessage;
import com.expnai.relay.domain.entity.RelayProspect;
import com.expnai.relay.domain.entity.RelayReply;
import com.expnai.relay.domain.entity.RelaySuppression;
import com.expnai.relay.domain.entity.RelayUser;
import com.expnai.relay.domain.enums.RelayProspectStatus;
import com.expnai.relay.domain.enums.RelayReplyLabel;
import com.expnai.relay.domain.repository.RelayOutreachMessageRepository;
import com.expnai.relay.domain.repository.RelayProspectRepository;
import com.expnai.relay.domain.repository.RelayReplyRepository;
import com.expnai.relay.domain.repository.RelaySuppressionRepository;
import com.expnai.relay.domain.repository.RelayUserRepository;
import com.expnai.relay.features.gmail.client.GmailMessageView;
import com.expnai.relay.features.gmail.followup.GmailFollowUpService;

import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
public class GmailReplyProcessor {

	private static final Logger log = LoggerFactory.getLogger(GmailReplyProcessor.class);

	private final RelayOutreachMessageRepository outreachMessageRepository;
	private final RelayProspectRepository prospectRepository;
	private final RelayReplyRepository replyRepository;
	private final RelaySuppressionRepository suppressionRepository;
	private final GmailReplyClassifier classifier;
	private final GmailFollowUpService followUpService;
	private final RelayUserRepository userRepository;

	/**
	 * Unsubscribes one recipient for one sender account (one-click List-Unsubscribe link):
	 * suppresses the address, cancels pending follow-ups and marks matching prospects declined.
	 * Idempotent; returns false when the user no longer exists.
	 */
	@Transactional
	public boolean unsubscribeByEmail(long userId, String email, String reason) {
		String normalized = email == null ? "" : email.trim().toLowerCase(Locale.ROOT);
		if (normalized.isBlank()) {
			return false;
		}
		RelayUser user = userRepository.findById(userId).orElse(null);
		if (user == null) {
			return false;
		}
		if (!suppressionRepository.existsByUserIdAndEmailIgnoreCase(userId, normalized)) {
			RelaySuppression suppression = new RelaySuppression();
			suppression.setUser(user);
			suppression.setEmail(normalized);
			suppression.setReason(reason + " at " + Instant.now());
			suppressionRepository.save(suppression);
		}
		for (RelayProspect prospect : prospectRepository.findByUserIdOrderByCreatedAtDesc(userId)) {
			if (prospect.getEmail() != null && normalized.equalsIgnoreCase(prospect.getEmail().trim())) {
				followUpService.cancelPendingForProspect(prospect.getId(), reason);
				prospect.setStatus(RelayProspectStatus.DECLINED);
				prospectRepository.save(prospect);
			}
		}
		log.info("Honoured {} for userId={}", reason, userId);
		return true;
	}

	@Transactional
	public String processIncoming(RelayGmailMailbox mailbox, GmailMessageView message) {
		List<RelayOutreachMessage> threadMessages = outreachMessageRepository
				.findByMailboxIdAndGmailThreadId(mailbox.getId(), message.threadId());
		if (threadMessages.isEmpty()) {
			if (GmailReplyClassifier.isListUnsubscribeMailto(message)) {
				return handleOutOfThreadListUnsubscribe(mailbox, message);
			}
			return "UNRELATED_THREAD";
		}

		RelayOutreachMessage seed = threadMessages.get(0);
		RelayProspect prospect = seed.getProspect();
		String prospectEmail = prospect.getEmail() != null
				? prospect.getEmail().trim().toLowerCase(Locale.ROOT)
				: "";

		ReplyClassification classification = classifier.classify(
				message,
				prospectEmail,
				mailbox.getEmail(),
				true);

		return applyClassification(prospect, message, classification);
	}

	private String handleOutOfThreadListUnsubscribe(RelayGmailMailbox mailbox, GmailMessageView message) {
		String sender = GmailReplyClassifier.extractEmail(message.from());
		if (sender.isBlank() || mailbox.getUser() == null) {
			return "UNRELATED_THREAD";
		}
		Long userId = mailbox.getUser().getId();
		List<RelayProspect> matches = prospectRepository.findByUserIdOrderByCreatedAtDesc(userId).stream()
				.filter(p -> p.getEmail() != null && sender.equalsIgnoreCase(p.getEmail().trim()))
				.toList();
		if (matches.isEmpty()) {
			return "UNRELATED_THREAD";
		}
		for (RelayProspect prospect : matches) {
			suppress(prospect, sender, "LIST_UNSUBSCRIBE");
			followUpService.cancelPendingForProspect(prospect.getId(), "LIST_UNSUBSCRIBE");
			prospect.setStatus(RelayProspectStatus.DECLINED);
			prospectRepository.save(prospect);
		}
		log.info("Honoured out-of-thread List-Unsubscribe email for userId={} matches={}", userId, matches.size());
		return ReplyClassification.UNSUBSCRIBE.name();
	}

	/** Applies a classified inbound message to the prospect; shared by Gmail API and SMTP/IMAP reply sync. */
	@Transactional
	public String applyClassification(
			RelayProspect prospect,
			GmailMessageView message,
			ReplyClassification classification) {
		String prospectEmail = prospect.getEmail() != null
				? prospect.getEmail().trim().toLowerCase(Locale.ROOT)
				: "";
		return switch (classification) {
			case UNRELATED, AUTO_REPLY -> classification.name();
			case BOUNCE, UNSUBSCRIBE -> {
				suppress(prospect, prospectEmail, classification.name());
				followUpService.cancelPendingForProspect(prospect.getId(), classification.name());
				prospect.setStatus(RelayProspectStatus.DECLINED);
				prospectRepository.save(prospect);
				yield classification.name();
			}
			case HUMAN_INTERESTED, HUMAN_DECLINED, HUMAN_OTHER -> {
				saveReply(prospect, message, classification);
				followUpService.cancelPendingForProspect(prospect.getId(), "HUMAN_REPLY");
				if (classification == ReplyClassification.HUMAN_INTERESTED) {
					prospect.setStatus(RelayProspectStatus.INTERESTED);
				}
				else if (classification == ReplyClassification.HUMAN_DECLINED) {
					prospect.setStatus(RelayProspectStatus.DECLINED);
				}
				else {
					prospect.setStatus(RelayProspectStatus.REPLIED);
				}
				prospectRepository.save(prospect);
				log.info("Processed human reply prospectId={} classification={}", prospect.getId(), classification);
				yield classification.name();
			}
		};
	}

	private void saveReply(RelayProspect prospect, GmailMessageView message, ReplyClassification classification) {
		RelayReply reply = new RelayReply();
		reply.setProspect(prospect);
		reply.setText(GmailReplyClassifier.stripQuoted(
				message.bodyText() != null && !message.bodyText().isBlank()
						? message.bodyText()
						: message.snippet()));
		reply.setLabel(switch (classification) {
			case HUMAN_INTERESTED -> RelayReplyLabel.INTERESTED;
			case HUMAN_DECLINED -> RelayReplyLabel.DECLINED;
			default -> RelayReplyLabel.OTHER;
		});
		reply.setCorrected(false);
		replyRepository.save(reply);
	}

	private void suppress(RelayProspect prospect, String email, String reason) {
		if (email == null || email.isBlank()) {
			return;
		}
		if (suppressionRepository.existsByUserIdAndEmailIgnoreCase(prospect.getUser().getId(), email)) {
			return;
		}
		RelaySuppression suppression = new RelaySuppression();
		suppression.setUser(prospect.getUser());
		suppression.setEmail(email);
		suppression.setReason(reason + " at " + Instant.now());
		suppressionRepository.save(suppression);
	}
}
