package com.expnai.relay.domain.entity;

import java.time.Instant;

import com.expnai.relay.common.persistence.MasterEntity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
@Entity
@Table(name = "relay_discovery_digest")
public class RelayDiscoveryDigest extends MasterEntity {

	@Column(name = "week_key", nullable = false, length = 16)
	private String weekKey;

	@Column(name = "subject", length = 500)
	private String subject;

	@Column(name = "body_html", columnDefinition = "text")
	private String bodyHtml;

	@Column(name = "status", nullable = false, length = 32)
	private String status = "composed";

	@Column(name = "feature_count", nullable = false)
	private int featureCount;

	@Column(name = "sent_at")
	private Instant sentAt;
}
