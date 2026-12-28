package com.expnai.relay.domain.entity;

import java.time.Instant;

import com.expnai.relay.common.persistence.MasterEntity;
import com.expnai.relay.domain.enums.RelayPromoAssetStatus;
import com.expnai.relay.domain.enums.RelayPromoAssetType;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
@Entity
@Table(name = "relay_promo_asset")
public class RelayPromoAsset extends MasterEntity {

	@ManyToOne(fetch = FetchType.LAZY, optional = false)
	@JoinColumn(name = "product_id", nullable = false)
	private RelayProduct product;

	@Column(name = "asset_type", nullable = false, length = 20)
	private RelayPromoAssetType assetType;

	@Column(name = "status", nullable = false, length = 20)
	private RelayPromoAssetStatus status = RelayPromoAssetStatus.TODO;

	@Column(name = "title", length = 500)
	private String title;

	@Column(name = "duration", length = 50)
	private String duration;

	@Column(name = "url", length = 2000)
	private String url;

	/** When Schedule was pressed: day this Short should post (one/day). Null until scheduled. */
	@Column(name = "scheduled_for")
	private Instant scheduledFor;

	/** First successful platform post time. */
	@Column(name = "posted_at")
	private Instant postedAt;

	/** Per-platform post ids / errors JSON, e.g. {"youtube":"abc","tiktok":"err:…"}. */
	@Column(name = "post_results_json", columnDefinition = "text")
	private String postResultsJson;

	/** Upstream provider request id (e.g. Higgsfield request_id). */
	@Column(name = "provider_request_id", length = 120)
	private String providerRequestId;

	/** Latest upstream provider status (queued, in_progress, completed, failed, nsfw, canceled, timeout). */
	@Column(name = "provider_status", length = 60)
	private String providerStatus;

	/** Actionable error message when generation fails. */
	@Column(name = "error_message", columnDefinition = "text")
	private String errorMessage;

	/** JSON summary of grounded product media (cover + representative interior pages) used to generate this asset. */
	@Column(name = "source_media_json", columnDefinition = "text")
	private String sourceMediaJson;

	/** Optional caption metadata (used for pin graphics and social posts). */
	@Column(name = "caption", columnDefinition = "text")
	private String caption;

	/** Comma-separated reach platforms selected when scheduling (e.g. "youtube,tiktok"). */
	@Column(name = "schedule_platforms", length = 100)
	private String schedulePlatforms;

	/** Started render attempts; null means 0. Incremented in a committed transaction before rendering. */
	@Column(name = "render_attempts")
	private Integer renderAttempts;
}