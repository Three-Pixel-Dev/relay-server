package com.expnai.relay.features.promote.music;

import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import com.expnai.relay.features.promote.render.PromoteRenderProperties;
import com.fasterxml.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Regression: MusicFetchJob must be creatable by Spring when multiple constructors exist.
 * Without @Autowired on the public 4-arg constructor, Spring looks for a no-arg constructor
 * and fails with BeanCreationException / NoSuchMethodException.
 */
class MusicBeansWiringTest {

	@Test
	void contextStartsAndCreatesMusicFetchJob(@TempDir Path tempDir) {
		new ApplicationContextRunner()
				.withBean(ObjectMapper.class, ObjectMapper::new)
				.withBean(MusicProperties.class)
				.withBean(PromoteRenderProperties.class)
				.withBean(MusicLibrary.class)
				.withBean(MusicMoodMatcher.class)
				.withBean(DefaultOpenverseAudioClient.class)
				.withBean(MusicStartupInitializer.class)
				.withBean(MusicFetchJob.class)
				.withPropertyValues(
						"relay.promote.music.fetch.enabled=false",
						"relay.promote.music.dir=" + tempDir.toAbsolutePath())
				.run(context -> {
					assertThat(context).hasNotFailed();
					assertThat(context).hasSingleBean(MusicFetchJob.class);
				});
	}
}