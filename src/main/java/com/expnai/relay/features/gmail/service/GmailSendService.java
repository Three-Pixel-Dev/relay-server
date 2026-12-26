package com.expnai.relay.features.gmail.service;

import java.time.Instant;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import com.expnai.relay.common.exception.BusinessRuleException;
import com.expnai.relay.domain.entity.RelayGmailMailbox;
import com.expnai.relay.domain.entity.RelayOutreachMessage;
import com.expnai.relay.domain.entity.RelayProspect;
import com.expnai.relay.domain.enums.RelayGmailMailboxStatus;
import com.expnai.relay.domain.repository.RelayOutreachMessageRepository;
import com.expnai.relay.domain.repository.RelaySuppressionRepository;
import com.expnai.relay.features.gmail.client.GmailApiClient;
import com.expnai.relay.features.gmail.client.GmailSendResult;
import com.expnai.relay.features.gmail.client.GoogleGmailApiClient;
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

	@Autowired(required = false)
	private OutreachUnsubscribeTokenService unsubscribeTokenService;

	private String listUnsubscribeFor(String from, Long userId, String to) {
		String oneClick = unsubscribeTokenService != null ? unsubscribeTokenService.oneClickUrl(userId, to) : null;
		return OutreachComplianceFooter.listUnsubscribeHeader(from, oneClick);
	}

	/** Own transaction: the record of an email that went out stays when a later one in the batch fails. */
	@Transactional(propagation = Propagation.REQUIRES_NEW)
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
					listUnsubscribeFor(from, prospect.getUser().getId(), prospect.getEmail()));
			GmailSendResult sent = gmailApiClient.send(access, raw, null);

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

	/** Sends a follow-up as a reply in the first email's conversation. */
	public GmailSendResult sendFollowUp(String accessToken, String from, String to, Long userId, String subject,
			String body, String postalAddress, String threadId, String inReplyTo) {
		String raw;
		try {
			raw = GoogleGmailApiClient.buildRfc822(from, to, subject,
					OutreachComplianceFooter.append(body, from, postalAddress), inReplyTo,
					listUnsubscribeFor(from, userId, to));
		}
		catch (Exception ex) {
			throw new BusinessRuleException("The follow-up email could not be written: " + ex.getMessage());
		}
		return gmailApiClient.send(accessToken, raw, threadId);
	}
}
