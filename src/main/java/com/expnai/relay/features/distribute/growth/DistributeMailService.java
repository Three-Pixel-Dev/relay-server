package com.expnai.relay.features.distribute.growth;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import com.expnai.relay.domain.repository.RelayDistributeJobRepository;

import jakarta.mail.internet.MimeMessage;

/**
 * Plain-text subscriber mail through the configured SMTP server. The daily limit protects that
 * mailbox, which also sends sign-in codes.
 */
@Service
public class DistributeMailService {

	private static final List<String> MAIL_JOBS = List.of("lead_email", "discovery_email");

	private final JavaMailSender mailSender;
	private final RelayDistributeJobRepository jobs;
	private final DistributeLinks links;
	private final String from;
	private final int dailyCap;

	public DistributeMailService(
			JavaMailSender mailSender,
			RelayDistributeJobRepository jobs,
			DistributeLinks links,
			@Value("${relay.mail.from:}") String from,
			@Value("${relay.distribute.mail-daily-cap:150}") int dailyCap) {
		this.mailSender = mailSender;
		this.jobs = jobs;
		this.links = links;
		this.from = from;
		this.dailyCap = dailyCap;
	}

	public boolean isConfigured() {
		return StringUtils.hasText(from) && links.isPublic();
	}

	/** For scheduled mail: waits for tomorrow once today's limit is used. */
	public void sendScheduled(String to, String subject, String body, String token) {
		if (jobs.countByJobTypeInAndStatusAndUpdatedAtAfter(
				MAIL_JOBS, "DONE", Instant.now().minus(Duration.ofDays(1))) >= Math.max(1, dailyCap - 50)) {
			throw new DeferJobException("Daily email limit reached", Duration.ofHours(1));
		}
		send(to, subject, body, token);
	}

	public void send(String to, String subject, String body, String token) {
		if (!isConfigured()) {
			throw new IllegalStateException("Email sending is not configured on this server");
		}
		try {
			MimeMessage message = mailSender.createMimeMessage();
			MimeMessageHelper helper = new MimeMessageHelper(message, false, "UTF-8");
			helper.setFrom(from.trim());
			helper.setTo(to);
			helper.setSubject(subject);
			String unsubscribe = links.unsubscribe(token);
			helper.setText(body + "\n\n--\nYou asked for this email. Unsubscribe: " + unsubscribe, false);
			message.setHeader("List-Unsubscribe", "<" + unsubscribe + ">");
			mailSender.send(message);
		}
		catch (jakarta.mail.MessagingException | org.springframework.mail.MailException ex) {
			throw new IllegalStateException("Email could not be sent");
		}
	}
}
