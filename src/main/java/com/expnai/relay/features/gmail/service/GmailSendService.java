package com.expnai.relay.features.gmail.service;

import java.time.Instant;
import java.time.temporal.ChronoUnit;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import com.expnai.relay.common.exception.BusinessRuleException;
import com.expnai.relay.domain.entity.RelayGmailMailbox;
import com.expnai.relay.domain.entity.RelayOutreachMessage;
import com.expnai.relay.domain.entity.RelayOutreachTemplate;
import com.expnai.relay.domain.entity.RelayProspect;
import com.expnai.relay.domain.enums.RelayGmailMailboxStatus;
import com.expnai.relay.domain.repository.RelayOutreachMessageRepository;
import com.expnai.relay.domain.repository.RelayOutreachTemplateRepository;
import com.expnai.relay.domain.repository.RelaySuppressionRepository;
import com.expnai.relay.features.gmail.client.GmailApiClient;
import com.expnai.relay.features.gmail.client.GmailSendResult;
import com.expnai.relay.features.gmail.client.GoogleGmailApiClient;
import com.expnai.relay.features.gmail.followup.GmailFollowUpService;
import com.expnai.relay.features.partners.mail.OutreachComplianceFooter;
import com.expnai.relay.features.partners.mail.OutreachUnsubscribeTokenService;

import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
public class GmailSendService {

	private final GmailApiClient gmailApiClient;
	private final GmailTokenService tokenService;
	private final RelayOutreachMessageRepository outreachMessageRepository;
	private final RelaySuppressionRepository suppressionRepository;
	private final GmailFollowUpService followUpService;

	@Autowired(required = false)
	private RelayOutreachTemplateRepository outreachTemplateRepository;

	@Autowired(required = false)
	private OutreachUnsubscribeTokenService unsubscribeTokenService;

	private String listUnsubscribeFor(String from, RelayProspect prospect) {
		String oneClick = null;
		if (unsubscribeTokenService != null && prospect != null && prospect.getUser() != null) {
			oneClick = unsubscribeTokenService.oneClickUrl(prospect.getUser().getId(), prospect.getEmail());
		}
		return OutreachComplianceFooter.listUnsubscribeHeader(from, oneClick);
	}

	@Transactional
	public RelayOutreachMessage sendInitial(
			RelayGmailMailbox mailbox,
			RelayProspect prospect,
			String subject,
			String body,
			String idempotencyKey) {
		return sendInitial(mailbox, prospect, subject, body, idempotencyKey, null);
	}

	@Transactional
	public RelayOutreachMessage sendInitial(
			RelayGmailMailbox mailbox,
			RelayProspect prospect,
			String subject,
			String body,
			String idempotencyKey,
			String postalAddress) {
		if (mailbox.getStatus() != RelayGmailMailboxStatus.CONNECTED) {
			throw new BusinessRuleException("Gmail mailbox is not connected.");
		}
		if (StringUtils.hasText(idempotencyKey)) {
			var existing = outreachMessageRepository.findByIdempotencyKey(idempotencyKey);
			if (existing.isPresent()) {
				return existing.get();
			}
		}
		if (suppressionRepository.existsByUserIdAndEmailIgnoreCase(
				prospect.getUser().getId(), prospect.getEmail())) {
			throw new BusinessRuleException("Recipient is suppressed.");
		}

		try {
			String access = tokenService.requireAccessToken(mailbox);
			String from = mailbox.getEmail();
			String bodyWithUnsub = OutreachComplianceFooter.append(body, from, postalAddress);
			String raw = GoogleGmailApiClient.buildRfc822(
					from,
					prospect.getEmail(),
					subject,
					bodyWithUnsub,
					null,
					null,
					listUnsubscribeFor(from, prospect));
			GmailSendResult sent = gmailApiClient.send(access, raw);

			RelayOutreachMessage message = new RelayOutreachMessage();
			message.setProspect(prospect);
			message.setMailbox(mailbox);
			message.setStep(1);
			message.setSentAt(Instant.now());
			message.setProviderId("gmail");
			message.setSubject(subject);
			message.setBody(body);
			message.setGmailMessageId(sent.messageId());
			message.setGmailThreadId(sent.threadId());
			message.setSendStatus("SENT");
			message.setIdempotencyKey(idempotencyKey);
			return outreachMessageRepository.save(message);
		}
		catch (BusinessRuleException ex) {
			throw ex;
		}
		catch (Exception ex) {
			throw new BusinessRuleException("Failed to send via Gmail API.");
		}
	}

	@Transactional
	public void scheduleFollowUps(RelayProspect prospect, RelayGmailMailbox mailbox, String f1, String f2) {
		Instant now = Instant.now();
		createPending(prospect, mailbox, 2, f1, now.plus(3, ChronoUnit.DAYS));
		createPending(prospect, mailbox, 3, f2, now.plus(7, ChronoUnit.DAYS));
	}

	@Transactional(propagation = Propagation.REQUIRES_NEW)
	public void processDueFollowUp(Long messageId) {
		if (messageId == null) {
			return;
		}
		RelayOutreachMessage message = outreachMessageRepository.findById(messageId).orElse(null);
		if (message == null || !"PENDING".equals(message.getSendStatus())) {
			return;
		}
		sendPendingFollowUp(message);
	}

	@Transactional(propagation = Propagation.REQUIRES_NEW)
	public void sendPendingFollowUp(RelayOutreachMessage message) {
		if (!followUpService.canSendFollowUp(message)) {
			message.setSendStatus("CANCELLED");
			message.setCancelledAt(Instant.now());
			message.setCancelReason("PRE_SEND_RECHECK");
			outreachMessageRepository.save(message);
			return;
		}
		RelayGmailMailbox mailbox = message.getMailbox();
		if (mailbox == null || mailbox.getStatus() != RelayGmailMailboxStatus.CONNECTED) {
			message.setSendStatus("FAILED");
			outreachMessageRepository.save(message);
			return;
		}
		try {
			String access = tokenService.requireAccessToken(mailbox);
			RelayProspect prospect = message.getProspect();
			String from = mailbox.getEmail();
			String postalAddress = resolvePostalAddress(prospect);
			if (!StringUtils.hasText(postalAddress)) {
				message.setSendStatus("CANCELLED");
				message.setCancelledAt(Instant.now());
				message.setCancelReason("MISSING_POSTAL_ADDRESS");
				outreachMessageRepository.save(message);
				return;
			}
			String bodyWithUnsub = OutreachComplianceFooter.append(message.getBody(), from, postalAddress);
			String raw = GoogleGmailApiClient.buildRfc822(
					from,
					prospect.getEmail(),
					message.getSubject() != null ? message.getSubject() : "(follow-up)",
					bodyWithUnsub,
					message.getGmailThreadId(),
					null,
					listUnsubscribeFor(from, prospect));
			GmailSendResult sent = gmailApiClient.send(access, raw);
			message.setGmailMessageId(sent.messageId());
			if (StringUtils.hasText(sent.threadId())) {
				message.setGmailThreadId(sent.threadId());
			}
			message.setSentAt(Instant.now());
			message.setSendStatus("SENT");
			message.setProviderId("gmail");
			outreachMessageRepository.save(message);
		}
		catch (Exception ex) {
			message.setSendStatus("FAILED");
			outreachMessageRepository.save(message);
		}
	}

	private void createPending(
			RelayProspect prospect,
			RelayGmailMailbox mailbox,
			int step,
			String body,
			Instant when) {
		String key = "fu-" + prospect.getId() + "-" + step;
		if (outreachMessageRepository.findByIdempotencyKey(key).isPresent()) {
			return;
		}
		RelayOutreachMessage pending = new RelayOutreachMessage();
		pending.setProspect(prospect);
		pending.setMailbox(mailbox);
		pending.setStep(step);
		pending.setBody(body);
		pending.setSubject(null);
		pending.setSendStatus("PENDING");
		pending.setScheduledAt(when);
		pending.setIdempotencyKey(key);
		pending.setProviderId("gmail");
		outreachMessageRepository.save(pending);
	}

	private String resolvePostalAddress(RelayProspect prospect) {
		if (outreachTemplateRepository == null || prospect == null || prospect.getUser() == null) {
			return null;
		}
		return outreachTemplateRepository.findFirstByUserIdOrderByCreatedAtAsc(prospect.getUser().getId())
				.map(RelayOutreachTemplate::getPostalAddress)
				.orElse(null);
	}
}
