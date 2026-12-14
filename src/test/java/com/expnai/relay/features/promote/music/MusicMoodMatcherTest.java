package com.expnai.relay.features.promote.music;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

class MusicMoodMatcherTest {

	private final MusicMoodMatcher matcher = new MusicMoodMatcher();

	@Test
	void techTitleMatchesTech() {
		assertEquals(MusicMoodMatcher.Mood.TECH, matcher.match("Surviving the Autonomous Agent Swarm", null, null));
	}

	@Test
	void calmTitleMatchesCalm() {
		assertEquals(MusicMoodMatcher.Mood.CALM, matcher.match("30-Day Gratitude Journal", null, null));
	}

	@Test
	void upbeatTitleMatchesUpbeat() {
		assertEquals(MusicMoodMatcher.Mood.UPBEAT, matcher.match("Etsy Side Hustle Playbook", null, null));
	}

	@Test
	void playfulTitleMatchesPlayful() {
		assertEquals(MusicMoodMatcher.Mood.PLAYFUL, matcher.match("Kids Baking Recipes", null, null));
	}

	@Test
	void untitledFallsBackToDefault() {
		assertEquals(MusicMoodMatcher.Mood.DEFAULT, matcher.match("Untitled", null, null));
	}

	@Test
	void nullInputsReturnDefault() {
		assertEquals(MusicMoodMatcher.Mood.DEFAULT, matcher.match(null, null, null));
	}

	@Test
	void clipTitleContributesToMatch() {
		assertEquals(MusicMoodMatcher.Mood.TECH, matcher.match("Generic Product", null, "AI Automation Demo"));
	}

	@Test
	void topicContributesToMatch() {
		assertEquals(MusicMoodMatcher.Mood.CALM, matcher.match("My Book", "mindfulness meditation", null));
	}
}