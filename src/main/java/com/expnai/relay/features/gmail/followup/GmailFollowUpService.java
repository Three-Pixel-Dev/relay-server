package com.expnai.relay.features.gmail.followup;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.expnai.relay.domain.entity.RelayGmailMailbox;
import com.expnai.relay.domain.entity.RelayOutreachMessage;
import com.expnai.relay.domain.entity.RelayProspect;
import com.expnai.relay.domain.enums.RelayProspectStatus;
import com.expnai.relay.domain.repository.RelayOutreachMessageRepository;
import com.expnai.relay.domain.repository.RelaySuppressionRepository;

import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
public class GmailFollowUpService {

	private final RelayOutreachMessageRepository outreachMessageRepository;
	private final RelaySuppressionRepository suppressionRepository;

	/** One day; shorter only to test the follow-ups. */
	@Value("${relay.partners.follow-up-day:1d}")
	private Duration day = Duration.ofDays(1);

	/** Least time between two emails, so a late day 3 does not arrive together with day 7. */
	public Duration minGap() {
		return day.multipliedBy(3);
	}

	/** Plans the day 3 and day 7 emails. {@code mailbox} is null when the first email went out over SMTP. */
	@Transactional
	public void schedule(RelayProspect prospect, RelayGmailMailbox mailbox, String day3, String day7) {
		Instant now = Instant.now();
		plan(prospect, mailbox, 2, day3, now.plus(day.multipliedBy(3)));
		plan(prospect, mailbox, 3, day7, now.plus(day.multipliedBy(7)));
	}

	private void plan(RelayProspect prospect, RelayGmailMailbox mailbox, int step, String body, Instant when) {
		String key = "fu-" + prospect.getId() + "-" + step;
		if (outreachMessageRepository.findByIdempotencyKey(key).isPresent()) {
			return;
		}
		RelayOutreachMessage pending = new RelayOutreachMessage();
		pending.setProspect(prospect);
		pending.setMailbox(mailbox);
		pending.setStep(step);
		pending.setBody(body);
		pending.setSendStatus("PENDING");
		pending.setScheduledAt(when);
		pending.setIdempotencyKey(key);
		outreachMessageRepository.save(pending);
	}

	@Transactional
	public void cancelPendingForProspect(Long prospectId, String reason) {
		List<RelayOutreachMessage> pending = outreachMessageRepository.findPendingFollowUpsForProspect(prospectId);
		Instant now = Instant.now();
		for (RelayOutreachMessage message : pending) {
			message.setSendStatus("CANCELLED");
			message.setCancelledAt(now);
			message.setCancelReason(reason);
			outreachMessageRepository.save(message);
		}
	}

	/**
	 * Returns true if this follow-up is still allowed to send (rechecked immediately before send).
	 */
	@Transactional(readOnly = true)
	public boolean canSendFollowUp(RelayOutreachMessage message) {
		if (message.getCancelledAt() != null || !"PENDING".equals(message.getSendStatus())) {
			return false;
		}
		var prospect = message.getProspect();
		if (prospect.getStatus() == RelayProspectStatus.INTERESTED
				|| prospect.getStatus() == RelayProspectStatus.DECLINED
				|| prospect.getStatus() == RelayProspectStatus.PARTNERED
				|| prospect.getStatus() == RelayProspectStatus.REPLIED) {
			return false;
		}
		String email = prospect.getEmail();
		if (email != null
				&& suppressionRepository.existsByUserIdAndEmailIgnoreCase(prospect.getUser().getId(), email)) {
			return false;
		}
		return true;
	}
}
