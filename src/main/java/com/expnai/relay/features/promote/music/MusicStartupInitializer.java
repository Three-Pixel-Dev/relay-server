package com.expnai.relay.features.promote.music;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * Creates music directories on startup. Disables music feature if directory is not writable.
 */
@Component
public class MusicStartupInitializer {

	private static final Logger log = LoggerFactory.getLogger(MusicStartupInitializer.class);

	private final MusicProperties properties;
	private final MusicLibrary library;

	public MusicStartupInitializer(MusicProperties properties, MusicLibrary library) {
		this.properties = properties;
		this.library = library;
	}

	@EventListener(ApplicationReadyEvent.class)
	public void onApplicationReady() {
		if (!properties.isEnabled()) {
			log.info("Music feature is disabled");
			return;
		}
		library.ensureDirectories();
		if (properties.isEnabled()) {
			log.info("Music library initialized at {}", library.getDir());
		}
	}
}