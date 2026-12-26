package com.expnai.relay.features.gmail.followup;

import java.time.Instant;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import com.expnai.relay.domain.entity.RelayOutreachMessage;
import com.expnai.relay.domain.repository.RelayOutreachMessageRepository;
import com.expnai.relay.features.gmail.service.GmailSendService;

import lombok.RequiredArgsConstructor;

@Component
@RequiredArgsConstructor
public class GmailDueFollowUps {

	private static final Logger log = LoggerFactory.getLogger(GmailDueFollowUps.class);

	private final RelayOutreachMessageRepository outreachMessageRepository;
	private final GmailSendService gmailSendService;

	public void sendDue() {
		List<Long> dueIds = outreachMessageRepository.findDueFollowUps(Instant.now()).stream()
				.map(RelayOutreachMessage::getId)
				.toList();
		for (Long messageId : dueIds) {
			try {
				gmailSendService.processDueFollowUp(messageId);
			}
			catch (Exception ex) {
				log.warn("Follow-up send failed messageId={}: {}", messageId, ex.getClass().getSimpleName());
			}
		}
	}
}
