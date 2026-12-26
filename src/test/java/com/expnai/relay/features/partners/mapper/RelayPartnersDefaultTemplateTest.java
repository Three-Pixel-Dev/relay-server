package com.expnai.relay.features.partners.mapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Locale;

import org.junit.jupiter.api.Test;

import com.expnai.relay.domain.entity.RelayOutreachTemplate;
import com.expnai.relay.domain.entity.RelayProspect;

class RelayPartnersDefaultTemplateTest {

	private final RelayPartnersMapper mapper = new RelayPartnersMapper();

	@Test
	void defaultsClaimNothingRelayGuyCannotKnow() {
		for (String template : List.of(RelayPartnersMapper.DEFAULT_SUBJECT, RelayPartnersMapper.DEFAULT_BODY,
				RelayPartnersMapper.DEFAULT_F1, RelayPartnersMapper.DEFAULT_F2)) {
			String email = mapper.fillTemplate(template, new RelayProspect(), 50, "Sam");
			assertFalse(email.contains("{{"), email);
			assertFalse(email.contains("  "), email);
			for (String claim : List.of("followed", "email list", "your list", "sketched", "trusts you",
					"your videos", "no product")) {
				assertFalse(email.toLowerCase(Locale.ROOT).contains(claim), claim + " in: " + email);
			}
		}
	}

	@Test
	void savedOldDefaultIsReplacedButEditedTextIsKept() {
		RelayOutreachTemplate template = new RelayOutreachTemplate();
		template.setSubject("{{first_name}}, your email list is missing one thing");
		template.setBody("My own words");
		template.setFollowUp1("Hi {{first_name}}, floating this back up. I sketched three product ideas "
				+ "from your last month of content. Want me to send them?");

		assertTrue(mapper.upgradeLegacyDefaults(template));

		assertEquals(RelayPartnersMapper.DEFAULT_SUBJECT, template.getSubject());
		assertEquals("My own words", template.getBody());
		assertEquals(RelayPartnersMapper.DEFAULT_F1, template.getFollowUp1());
		assertFalse(mapper.upgradeLegacyDefaults(template));
	}

	@Test
	void savedOldBodyWithWindowsLineEndingsIsReplaced() {
		RelayOutreachTemplate template = new RelayOutreachTemplate();
		template.setBody("""
				Hi {{first_name}},

				I’ve followed your {{niche}} content for a while. You have an audience that trusts you and an email list, and as far as I can see no product of your own to offer them yet.

				I build digital products (guides, workbooks, planners) from a creator’s existing content. I’d write and design one from your videos, you approve every page, and we sell it to your list through one checkout and split the revenue {{split}}. No cost to you and no work beyond approving it.

				Want me to send a one-page outline of what I’d build for you? Reply “yes” and I’ll have it to you in two days.

				{{your_name}}""".replace("\n", "\r\n"));

		assertTrue(mapper.upgradeLegacyDefaults(template));

		assertEquals(RelayPartnersMapper.DEFAULT_BODY, template.getBody());
	}

	@Test
	void theDayThreeEmailGreetsACreatorWithoutAName() {
		org.junit.jupiter.api.Assertions.assertEquals(
				"Hi there, floating this back up. Want me to send that one-page outline?",
				new RelayPartnersMapper().fillTemplate(RelayPartnersMapper.DEFAULT_F1, new RelayProspect(), 50, "Me"));
	}
}
