package com.expnai.relay.features.promote.music;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Configuration for royalty-free background music in flip-through promo Shorts.
 * Downloads CC0/public-domain tracks from Openverse and mixes them into rendered videos.
 */
@Component
public class MusicProperties {

	@Value("${relay.promote.music.enabled:true}")
	private boolean enabled = true;

	@Value("${relay.promote.music.dir:${relay.storage.root:./storage}/music}")
	private String dir;

	@Value("${relay.promote.music.fetch.enabled:true}")
	private boolean fetchEnabled = true;

	@Value("${relay.promote.music.fetch.per-day:20}")
	private int fetchPerDay = 20;

	@Value("${relay.promote.music.fetch.max-total:100}")
	private int fetchMaxTotal = 100;

	@Value("${relay.promote.music.volume:0.8}")
	private double volume = 0.8;

	@Value("${relay.promote.music.fade-in-sec:1.0}")
	private double fadeInSec = 1.0;

	@Value("${relay.promote.music.fade-out-sec:1.5}")
	private double fadeOutSec = 1.5;

	public boolean isEnabled() {
		return enabled;
	}

	public void setEnabled(boolean enabled) {
		this.enabled = enabled;
	}

	public String getDir() {
		return dir == null || dir.isBlank() ? "./storage/music" : dir.trim();
	}

	public void setDir(String dir) {
		this.dir = dir;
	}

	public boolean isFetchEnabled() {
		return fetchEnabled;
	}

	public void setFetchEnabled(boolean fetchEnabled) {
		this.fetchEnabled = fetchEnabled;
	}

	public int getFetchPerDay() {
		return Math.max(1, fetchPerDay);
	}

	public void setFetchPerDay(int fetchPerDay) {
		this.fetchPerDay = fetchPerDay;
	}

	public int getFetchMaxTotal() {
		return Math.max(1, fetchMaxTotal);
	}

	public void setFetchMaxTotal(int fetchMaxTotal) {
		this.fetchMaxTotal = fetchMaxTotal;
	}

	public double getVolume() {
		return Math.max(0.0, Math.min(1.0, volume));
	}

	public void setVolume(double volume) {
		this.volume = volume;
	}

	public double getFadeInSec() {
		return Math.max(0.0, fadeInSec);
	}

	public void setFadeInSec(double fadeInSec) {
		this.fadeInSec = fadeInSec;
	}

	public double getFadeOutSec() {
		return Math.max(0.0, fadeOutSec);
	}

	public void setFadeOutSec(double fadeOutSec) {
		this.fadeOutSec = fadeOutSec;
	}
}