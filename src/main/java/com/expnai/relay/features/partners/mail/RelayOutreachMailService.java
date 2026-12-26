package com.expnai.relay.features.partners.mail;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.MailException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import com.expnai.relay.common.exception.BadGatewayException;
import com.expnai.relay.common.exception.BusinessRuleException;

import jakarta.mail.internet.MimeMessage;
import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
public class RelayOutreachMailService {

	private static final Logger log = LoggerFactory.getLogger(RelayOutreachMailService.class);

	private final JavaMailSender mailSender;

	@Autowired(required = false)
	private OutreachUnsubscribeTokenService unsubscribeTokenService;

	@Value("${spring.mail.username:}")
	private String mailUsername;

	@Value("${spring.mail.password:}")
	private String mailPassword;

	@Value("${relay.mail.from:}")
	private String mailFrom;

	@Value("${relay.mail.reply-sync-enabled:true}")
	private boolean replySyncEnabled;

	public boolean isConfigured() {
		return StringUtils.hasText(mailUsername) && StringUtils.hasText(mailPassword);
	}

	/** Follow-ups must stop on a reply, so they are only sent when the inbox is read. */
	public boolean readsReplies() {
		return isConfigured() && replySyncEnabled;
	}

	public String fromAddress() {
		if (StringUtils.hasText(mailFrom)) {
			return mailFrom.trim();
		}
		return mailUsername != null ? mailUsername.trim() : "";
	}

	/** Sends one message and returns its Message-ID header (used later to match the creator's reply). */
	public String send(String to, String subject, String body) {
		return send(to, subject, body, null);
	}

	public String send(String to, String subject, String body, String postalAddress) {
		return send(to, subject, body, postalAddress, null);
	}

	public String send(String to, String subject, String body, String postalAddress, Long userId) {
		return send(to, subject, body, postalAddress, userId, null);
	}

	public String send(String to, String subject, String body, String postalAddress, Long userId, String inReplyTo) {
		if (!isConfigured()) {
			throw new BusinessRuleException(
					"Mailbox SMTP is not configured. Set SPRING_MAIL_USERNAME and SPRING_MAIL_PASSWORD.");
		}
		String from = fromAddress();
		if (!StringUtils.hasText(from)) {
			throw new BusinessRuleException("Mailbox From address is empty. Set RELAY_MAIL_FROM or SPRING_MAIL_USERNAME.");
		}
		try {
			MimeMessage message = mailSender.createMimeMessage();
			MimeMessageHelper helper = new MimeMessageHelper(message, false, "UTF-8");
			helper.setFrom(from);
			helper.setTo(to);
			helper.setSubject(subject);
			helper.setText(OutreachComplianceFooter.append(body, from, postalAddress), false);
			String oneClick = unsubscribeTokenService != null ? unsubscribeTokenService.oneClickUrl(userId, to) : null;
			String listUnsub = OutreachComplianceFooter.listUnsubscribeHeader(from, oneClick);
			if (listUnsub != null) {
				message.setHeader("List-Unsubscribe", listUnsub);
				if (OutreachComplianceFooter.hasOneClickUrl(listUnsub)) {
					message.setHeader("List-Unsubscribe-Post", OutreachComplianceFooter.LIST_UNSUBSCRIBE_POST);
				}
			}
			if (StringUtils.hasText(inReplyTo)) {
				message.setHeader("In-Reply-To", inReplyTo);
				message.setHeader("References", inReplyTo);
			}
			mailSender.send(message);
			log.info("Outreach email sent to recipient domain={}", domainOf(to));
			return message.getMessageID();
		}
		catch (MailException | jakarta.mail.MessagingException ex) {
			log.warn("Outreach email failed for domain={}: {}", domainOf(to), ex.getClass().getSimpleName());
			throw new BadGatewayException("Failed to send outreach email via SMTP.");
		}
	}

	private static String domainOf(String email) {
		if (email == null) {
			return "";
		}
		int at = email.lastIndexOf('@');
		return at >= 0 ? email.substring(at + 1) : "";
	}
}
