package com.expnai.relay.features.gmail.followup;

import java.time.Instant;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import com.expnai.relay.domain.entity.RelayOutreachMessage;
import com.expnai.relay.domain.repository.RelayOutreachMessageRepository;
import com.expnai.relay.features.gmail.service.GmailSendService;

import lombok.RequiredArgsConstructor;

@Component
@ConditionalOnProperty(prefix = "relay.gmail", name = "scheduling-enabled", havingValue = "true", matchIfMissing = true)
@RequiredArgsConstructor
public class GmailFollowUpScheduler {

	private static final Logger log = LoggerFactory.getLogger(GmailFollowUpScheduler.class);

	private final RelayOutreachMessageRepository outreachMessageRepository;
	private final GmailFollowUpService followUpService;
	private final GmailSendService gmailSendService;

	@Scheduled(fixedDelayString = "${relay.gmail.followup-interval-ms:60000}")
	public void tick() {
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
