package com.expnai.relay.features.gmail.followup;

import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.StringUtils;

import com.expnai.relay.common.exception.BadGatewayException;
import com.expnai.relay.domain.entity.RelayGmailMailbox;
import com.expnai.relay.domain.entity.RelayOutreachMessage;
import com.expnai.relay.domain.entity.RelayOutreachTemplate;
import com.expnai.relay.domain.entity.RelayProspect;
import com.expnai.relay.domain.enums.RelayGmailMailboxStatus;
import com.expnai.relay.domain.repository.RelayOutreachMessageRepository;
import com.expnai.relay.domain.repository.RelayOutreachTemplateRepository;
import com.expnai.relay.features.gmail.client.GmailApiException;
import com.expnai.relay.features.gmail.client.GmailMessageView;
import com.expnai.relay.features.gmail.client.GmailSendResult;
import com.expnai.relay.features.gmail.oauth.GmailReauthRequiredException;
import com.expnai.relay.features.gmail.service.GmailSendService;
import com.expnai.relay.features.gmail.service.GmailTokenService;
import com.expnai.relay.features.gmail.sync.GmailHistorySyncService;
import com.expnai.relay.features.partners.mail.RelayOutreachMailService;
import com.expnai.relay.features.subscription.service.SubscriptionAccessService;

import lombok.RequiredArgsConstructor;

/**
 * Sends the day 3 and day 7 partner emails. A row is marked SENDING before the email goes out, so a
 * database problem afterwards can never send the same email twice.
 */
@Component
@RequiredArgsConstructor
public class PartnerFollowUpSender {

	private static final Logger log = LoggerFactory.getLogger(PartnerFollowUpSender.class);

	/** A follow-up that could not go out for this long is dropped: the creator has forgotten the first email. */
	private static final Duration TOO_LATE = Duration.ofDays(7);
	private static final Duration FIRST_RETRY = Duration.ofMinutes(10);
	private static final int MAX_ATTEMPTS = 5;

	private final RelayOutreachMessageRepository messages;
	private final RelayOutreachTemplateRepository templates;
	private final GmailFollowUpService followUps;
	private final GmailTokenService tokens;
	private final GmailHistorySyncService gmailSync;
	private final GmailSendService gmail;
	private final RelayOutreachMailService smtp;
	private final TransactionTemplate transactions;
	private final SubscriptionAccessService subscriptionAccess;

	private record Email(Long messageId, int step, Long prospectId, Long userId, String accessToken, String from,
			String to, String subject, String body, String postalAddress, String threadId, String inReplyTo) {
	}

	public void sendDue() {
		List<Long> dueIds = messages.findDueFollowUps(Instant.now()).stream()
				.map(RelayOutreachMessage::getId)
				.toList();
		for (Long id : dueIds) {
			try {
				Email email = transactions.execute(status -> prepare(id));
				if (email != null) {
					send(email);
				}
			}
			catch (RuntimeException ex) {
				log.warn("Follow-up messageId={} could not be handled: {}", id, ex.toString());
			}
		}
	}

	/** Checks that the email may go out and takes it. Null when it waits or was cancelled. */
	private Email prepare(Long id) {
		RelayOutreachMessage message = messages.findById(id).orElse(null);
		if (message == null || !"PENDING".equals(message.getSendStatus())) {
			return null;
		}
		Instant now = Instant.now();
		if (message.getProspect() != null && message.getProspect().getUser() != null
				&& !subscriptionAccess.hasActivePlan(message.getProspect().getUser().getId())) {
			return null;
		}
		if (!followUps.canSendFollowUp(message)) {
			return cancel(message, "PRE_SEND_RECHECK");
		}
		if (message.getScheduledAt().isBefore(now.minus(TOO_LATE))) {
			return cancel(message, "TOO_LATE");
		}
		RelayProspect prospect = message.getProspect();
		Long userId = prospect.getUser().getId();
		String postalAddress = templates.findFirstByUserIdOrderByCreatedAtAsc(userId)
				.map(RelayOutreachTemplate::getPostalAddress)
				.orElse(null);
		if (!StringUtils.hasText(postalAddress)) {
			return cancel(message, "MISSING_POSTAL_ADDRESS");
		}

		List<RelayOutreachMessage> all = messages.findByProspectIdOrderByStepAsc(prospect.getId());
		if (all.stream().anyMatch(m -> m.getStep() < message.getStep() && "PENDING".equals(m.getSendStatus()))) {
			return null;
		}
		RelayOutreachMessage last = all.stream()
				.filter(m -> "SENT".equals(m.getSendStatus()) && m.getSentAt() != null)
				.max(Comparator.comparing(RelayOutreachMessage::getSentAt))
				.orElse(null);
		if (last == null) {
			return cancel(message, "NO_FIRST_EMAIL");
		}
		if (last.getSentAt().plus(followUps.minGap()).isAfter(now)) {
			message.setScheduledAt(last.getSentAt().plus(followUps.minGap()));
			messages.save(message);
			return null;
		}

		String accessToken = null;
		String from = null;
		String threadId = null;
		String inReplyTo = null;
		RelayGmailMailbox mailbox = message.getMailbox();
		if (mailbox != null) {
			if (mailbox.getStatus() != RelayGmailMailboxStatus.CONNECTED) {
				return null;
			}
			try {
				accessToken = tokens.requireAccessToken(mailbox);
			}
			catch (GmailReauthRequiredException ex) {
				log.info("Follow-up messageId={} waits until Gmail is connected again", id);
				return null;
			}
			from = mailbox.getEmail();
			if (StringUtils.hasText(last.getGmailThreadId())) {
				List<GmailMessageView> thread = readThread(mailbox, accessToken, last.getGmailThreadId());
				// Reading the thread also applies a reply the regular sync has not seen.
				if (!"PENDING".equals(message.getSendStatus()) || !followUps.canSendFollowUp(message)) {
					return "PENDING".equals(message.getSendStatus()) ? cancel(message, "HUMAN_REPLY") : null;
				}
				if (!thread.isEmpty()) {
					threadId = last.getGmailThreadId();
					inReplyTo = thread.stream()
							.filter(view -> view.id() != null && view.id().equals(last.getGmailMessageId()))
							.map(GmailMessageView::messageIdHeader)
							.findFirst()
							.orElse(null);
				}
			}
		}
		else {
			if (!smtp.readsReplies()) {
				return null;
			}
			inReplyTo = last.getProviderId() != null && last.getProviderId().startsWith("<") ? last.getProviderId() : null;
		}

		Email email = new Email(id, message.getStep(), prospect.getId(), userId, accessToken, from,
				prospect.getEmail(), replySubject(all), message.getBody(), postalAddress, threadId, inReplyTo);
		return messages.claim(id, now) == 1 ? email : null;
	}

	/** The conversation so far; empty when the user deleted it from Gmail. */
	private List<GmailMessageView> readThread(RelayGmailMailbox mailbox, String accessToken, String threadId) {
		try {
			return gmailSync.syncThread(mailbox, accessToken, threadId);
		}
		catch (GmailApiException ex) {
			if (ex.getStatusCode() == 404) {
				return List.of();
			}
			throw ex;
		}
	}

	private void send(Email email) {
		String providerId = "gmail";
		GmailSendResult sent = null;
		try {
			if (email.accessToken() != null) {
				sent = gmail.sendFollowUp(email.accessToken(), email.from(), email.to(), email.userId(), email.subject(),
						email.body(), email.postalAddress(), email.threadId(), email.inReplyTo());
			}
			else {
				String messageId = smtp.send(email.to(), email.subject(), email.body(), email.postalAddress(),
						email.userId(), email.inReplyTo());
				providerId = StringUtils.hasText(messageId) && messageId.length() <= 255 ? messageId : "smtp";
			}
		}
		catch (RuntimeException ex) {
			boolean retry = canRetry(ex);
			log.warn("Follow-up step={} prospectId={} failed: {}", email.step(), email.prospectId(), ex.toString());
			transactions.executeWithoutResult(status -> release(email.messageId(), retry));
			return;
		}
		GmailSendResult result = sent;
		String provider = providerId;
		transactions.executeWithoutResult(status -> markSent(email, provider, result));
		log.info("Follow-up step={} sent prospectId={}", email.step(), email.prospectId());
	}

	/** Only when the mail service clearly refused it. After a lost connection the email may have gone out. */
	private static boolean canRetry(RuntimeException ex) {
		if (ex instanceof GmailApiException api) {
			return api.isRateLimited() || api.isAuthRevoked() || api.getStatusCode() >= 500;
		}
		return ex instanceof BadGatewayException;
	}

	private void release(Long id, boolean retry) {
		RelayOutreachMessage message = messages.findById(id).orElseThrow();
		int attempts = (message.getAttempts() == null ? 0 : message.getAttempts()) + 1;
		message.setAttempts(attempts);
		if (retry && attempts < MAX_ATTEMPTS) {
			message.setSendStatus("PENDING");
			message.setScheduledAt(Instant.now().plus(FIRST_RETRY.multipliedBy(1L << (attempts - 1))));
		}
		else {
			message.setSendStatus("FAILED");
		}
		messages.save(message);
	}

	private void markSent(Email email, String providerId, GmailSendResult result) {
		RelayOutreachMessage message = messages.findById(email.messageId()).orElseThrow();
		message.setSendStatus("SENT");
		message.setSentAt(Instant.now());
		message.setSubject(email.subject());
		message.setProviderId(providerId);
		if (result != null) {
			message.setGmailMessageId(result.messageId());
			message.setGmailThreadId(result.threadId());
		}
		message.getProspect().setOutreachStep(email.step());
		messages.save(message);
	}

	private Email cancel(RelayOutreachMessage message, String reason) {
		message.setSendStatus("CANCELLED");
		message.setCancelledAt(Instant.now());
		message.setCancelReason(reason);
		messages.save(message);
		log.info("Follow-up messageId={} cancelled: {}", message.getId(), reason);
		return null;
	}

	/** Mail apps keep a reply in the conversation only when the subject matches. */
	private static String replySubject(List<RelayOutreachMessage> all) {
		String first = all.stream()
				.filter(m -> m.getStep() == 1 && StringUtils.hasText(m.getSubject()))
				.map(m -> m.getSubject().trim())
				.findFirst()
				.orElse("");
		return first.toLowerCase().startsWith("re:") ? first : ("Re: " + first).trim();
	}
}
