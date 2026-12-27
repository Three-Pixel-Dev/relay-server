package com.expnai.relay.features.gmail.followup;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.expnai.relay.domain.entity.RelayGmailMailbox;
import com.expnai.relay.domain.entity.RelayOutreachMessage;
import com.expnai.relay.domain.entity.RelayOutreachTemplate;
import com.expnai.relay.domain.entity.RelayProspect;
import com.expnai.relay.domain.entity.RelayUser;
import com.expnai.relay.domain.enums.RelayGmailMailboxStatus;
import com.expnai.relay.domain.enums.RelayProspectStatus;
import com.expnai.relay.domain.repository.RelayOutreachMessageRepository;
import com.expnai.relay.domain.repository.RelayOutreachTemplateRepository;
import com.expnai.relay.domain.repository.RelaySuppressionRepository;
import com.expnai.relay.features.gmail.client.GmailApiClient;
import com.expnai.relay.features.gmail.client.GmailApiException;
import com.expnai.relay.features.gmail.client.GmailMessageView;
import com.expnai.relay.features.gmail.client.GmailSendResult;
import com.expnai.relay.features.gmail.oauth.GmailReauthRequiredException;
import com.expnai.relay.features.gmail.service.GmailSendService;
import com.expnai.relay.features.gmail.service.GmailTokenService;
import com.expnai.relay.features.gmail.sync.GmailHistorySyncService;
import com.expnai.relay.features.partners.mail.RelayOutreachMailService;
import com.expnai.relay.features.subscription.service.SubscriptionAccessService;

class PartnerFollowUpSenderTest {

	private final RelayOutreachMessageRepository messages = mock(RelayOutreachMessageRepository.class);
	private final RelayOutreachTemplateRepository templates = mock(RelayOutreachTemplateRepository.class);
	private final RelaySuppressionRepository suppressions = mock(RelaySuppressionRepository.class);
	private final GmailTokenService tokens = mock(GmailTokenService.class);
	private final GmailHistorySyncService sync = mock(GmailHistorySyncService.class);
	private final GmailApiClient gmailApi = mock(GmailApiClient.class);
	private final RelayOutreachMailService smtp = mock(RelayOutreachMailService.class);

	private final RelayProspect prospect = new RelayProspect();
	private final RelayGmailMailbox mailbox = new RelayGmailMailbox();
	private final List<RelayOutreachMessage> rows = new ArrayList<>();
	private RelayOutreachMessage first;
	private PartnerFollowUpSender sender;

	@BeforeEach
	void aCreatorWhoGotTheFirstEmailThreeDaysAgo() {
		RelayUser user = new RelayUser();
		user.setId(1L);
		prospect.setId(2L);
		prospect.setUser(user);
		prospect.setEmail("creator@example.com");
		prospect.setStatus(RelayProspectStatus.SENT);
		prospect.setOutreachStep(1);
		mailbox.setEmail("me@example.com");
		mailbox.setStatus(RelayGmailMailboxStatus.CONNECTED);

		first = row(1, "SENT");
		first.setSubject("An idea");
		first.setSentAt(Instant.now().minus(Duration.ofHours(73)));
		first.setGmailMessageId("m1");
		first.setGmailThreadId("t1");

		RelayOutreachTemplate template = new RelayOutreachTemplate();
		template.setPostalAddress("1 Main St");
		when(templates.findFirstByUserIdOrderByCreatedAtAsc(1L)).thenReturn(Optional.of(template));
		when(messages.findByProspectIdOrderByStepAsc(2L)).thenReturn(rows);
		when(messages.findById(anyLong())).thenAnswer(call -> rows.stream()
				.filter(m -> m.getId().equals(call.getArgument(0)))
				.findFirst());
		when(messages.findDueFollowUps(any())).thenAnswer(call -> rows.stream()
				.filter(m -> "PENDING".equals(m.getSendStatus()) && !m.getScheduledAt().isAfter(call.getArgument(0)))
				.toList());
		when(messages.claim(anyLong(), any())).thenAnswer(call -> {
			RelayOutreachMessage row = messages.findById(call.getArgument(0)).orElseThrow();
			row.setSendStatus("SENDING");
			return 1;
		});
		when(tokens.requireAccessToken(mailbox)).thenReturn("token");
		when(sync.syncThread(mailbox, "token", "t1")).thenReturn(List.of(new GmailMessageView("m1", "t1", "1",
				"me@example.com", "creator@example.com", "An idea", "", "", List.of(), false, "<first@mail>")));
		when(gmailApi.send(any(), any(), any())).thenReturn(new GmailSendResult("m2", "t1"));

		SubscriptionAccessService access = mock(SubscriptionAccessService.class);
		when(access.hasActivePlan(any())).thenReturn(true);

		sender = new PartnerFollowUpSender(messages, templates, new GmailFollowUpService(messages, suppressions), tokens,
				sync, new GmailSendService(gmailApi, tokens, messages, suppressions), smtp,
				new TransactionTemplate(mock(PlatformTransactionManager.class)),
				access);
	}

	private RelayOutreachMessage row(int step, String status) {
		RelayOutreachMessage row = new RelayOutreachMessage();
		row.setId((long) (10 + step));
		row.setProspect(prospect);
		row.setMailbox(mailbox);
		row.setStep(step);
		row.setBody("Step " + step);
		row.setSendStatus(status);
		row.setScheduledAt(Instant.now().minusSeconds(30));
		rows.add(row);
		return row;
	}

	@Test
	void theFollowUpIsAReplyInTheSameConversation() {
		RelayOutreachMessage day3 = row(2, "PENDING");

		sender.sendDue();

		ArgumentCaptor<String> raw = ArgumentCaptor.forClass(String.class);
		verify(gmailApi).send(eq("token"), raw.capture(), eq("t1"));
		assertThat(raw.getValue()).contains("Subject: Re: An idea", "In-Reply-To: <first@mail>", "Step 2", "1 Main St");
		assertThat(day3.getSendStatus()).isEqualTo("SENT");
		assertThat(day3.getSentAt()).isNotNull();
		assertThat(prospect.getOutreachStep()).isEqualTo(2);
	}

	@Test
	void aConversationDeletedInGmailStillGetsTheFollowUp() {
		RelayOutreachMessage day3 = row(2, "PENDING");
		when(sync.syncThread(any(), any(), any()))
				.thenThrow(new GmailApiException("not found", 404, true, false, false, null));

		sender.sendDue();

		verify(gmailApi).send(eq("token"), anyString(), isNull());
		assertThat(day3.getSendStatus()).isEqualTo("SENT");
	}

	@Test
	void aReplyTheSyncMissedStopsIt() {
		RelayOutreachMessage day3 = row(2, "PENDING");
		when(sync.syncThread(any(), any(), any())).thenAnswer(call -> {
			prospect.setStatus(RelayProspectStatus.REPLIED);
			return List.of();
		});

		sender.sendDue();

		verify(gmailApi, never()).send(any(), any(), any());
		assertThat(day3.getSendStatus()).isEqualTo("CANCELLED");
	}

	@Test
	void aBusyGmailIsTriedAgainLater() {
		RelayOutreachMessage day3 = row(2, "PENDING");
		doThrow(new GmailApiException("busy", 503, false, false, false, null)).when(gmailApi).send(any(), any(), any());

		sender.sendDue();
		assertThat(day3.getSendStatus()).isEqualTo("PENDING");
		assertThat(day3.getScheduledAt()).isAfter(Instant.now().plusSeconds(500));

		for (int i = 0; i < 4; i++) {
			day3.setScheduledAt(Instant.now().minusSeconds(1));
			sender.sendDue();
		}
		assertThat(day3.getSendStatus()).isEqualTo("FAILED");
	}

	@Test
	void aLostConnectionIsNotTriedAgainBecauseItMayHaveGoneOut() {
		RelayOutreachMessage day3 = row(2, "PENDING");
		doThrow(new GmailApiException("read timed out", 0, false, false, false, null))
				.when(gmailApi).send(any(), any(), any());

		sender.sendDue();

		assertThat(day3.getSendStatus()).isEqualTo("FAILED");
	}

	@Test
	void itWaitsUntilGmailIsConnectedAgain() {
		RelayOutreachMessage day3 = row(2, "PENDING");
		mailbox.setStatus(RelayGmailMailboxStatus.REAUTH_REQUIRED);
		sender.sendDue();
		assertThat(day3.getSendStatus()).isEqualTo("PENDING");

		mailbox.setStatus(RelayGmailMailboxStatus.CONNECTED);
		doThrow(new GmailReauthRequiredException("revoked")).when(tokens).requireAccessToken(mailbox);
		sender.sendDue();
		assertThat(day3.getSendStatus()).isEqualTo("PENDING");
	}

	@Test
	void aLateDayThreeDoesNotArriveTogetherWithDaySeven() {
		first.setSentAt(Instant.now().minus(Duration.ofDays(8)));
		RelayOutreachMessage day3 = row(2, "PENDING");
		RelayOutreachMessage day7 = row(3, "PENDING");

		sender.sendDue();

		assertThat(day3.getSendStatus()).isEqualTo("SENT");
		assertThat(day7.getSendStatus()).isEqualTo("PENDING");
		assertThat(day7.getScheduledAt()).isAfter(Instant.now().plus(Duration.ofDays(2)));
	}

	@Test
	void aWeekTooLateIsDropped() {
		RelayOutreachMessage day3 = row(2, "PENDING");
		day3.setScheduledAt(Instant.now().minus(Duration.ofDays(8)));

		sender.sendDue();

		assertThat(day3.getCancelReason()).isEqualTo("TOO_LATE");
		verify(gmailApi, never()).send(any(), any(), any());
	}

	@Test
	void noPlanKeepsFollowUpPending() {
		RelayOutreachMessage day3 = row(2, "PENDING");
		day3.setScheduledAt(Instant.now().minusSeconds(30));
		com.expnai.relay.features.subscription.service.SubscriptionAccessService access =
				mock(com.expnai.relay.features.subscription.service.SubscriptionAccessService.class);
		when(access.hasActivePlan(1L)).thenReturn(false);
		// Rebuild sender with the access service so prepare() checks it.
		sender = new PartnerFollowUpSender(messages, templates, new GmailFollowUpService(messages, suppressions), tokens,
				sync, new GmailSendService(gmailApi, tokens, messages, suppressions), smtp,
				new TransactionTemplate(mock(PlatformTransactionManager.class)), access);

		sender.sendDue();

		assertThat(day3.getSendStatus()).isEqualTo("PENDING");
		verify(gmailApi, never()).send(any(), any(), any());
	}

	@Test
	void smtpFollowUpsGoOutOnlyWhenRepliesAreRead() {
		RelayOutreachMessage day3 = row(2, "PENDING");
		rows.forEach(m -> m.setMailbox(null));
		first.setProviderId("<smtp-first@mail>");
		when(smtp.send(any(), any(), any(), any(), any(), any())).thenReturn("<smtp-second@mail>");

		sender.sendDue();
		assertThat(day3.getSendStatus()).isEqualTo("PENDING");

		when(smtp.readsReplies()).thenReturn(true);
		sender.sendDue();
		verify(smtp).send("creator@example.com", "Re: An idea", "Step 2", "1 Main St", 1L, "<smtp-first@mail>");
		assertThat(day3.getSendStatus()).isEqualTo("SENT");
		assertThat(day3.getProviderId()).isEqualTo("<smtp-second@mail>");
	}
}
