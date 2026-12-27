package com.expnai.relay.domain.entity;

import com.expnai.relay.common.persistence.MasterEntity;
import com.expnai.relay.domain.enums.AffiliateLinkStatus;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

/** A creator found for a product's affiliate programme, with their own link to the Whop checkout. */
@Getter
@Setter
@Entity
@Table(name = "relay_affiliate_creator", indexes = @Index(columnList = "product_id"))
public class RelayAffiliateCreator extends MasterEntity {

	@Column(name = "product_id", nullable = false)
	private Long productId;

	@Column(name = "platform", nullable = false, length = 30)
	private String platform;

	@Column(name = "handle", nullable = false, length = 255)
	private String handle;

	@Column(name = "name", nullable = false, length = 255)
	private String name;

	@Column(name = "email", nullable = false, length = 320)
	private String email;

	@Column(name = "url", length = 2000)
	private String url;

	@Column(name = "followers", length = 50)
	private String followers;

	/** The public part of the creator's link. */
	@Column(name = "link_token", nullable = false, unique = true, length = 32)
	private String linkToken;

	@Enumerated(EnumType.STRING)
	@Column(name = "link_status", nullable = false, length = 20)
	private AffiliateLinkStatus linkStatus = AffiliateLinkStatus.NOT_ASKED;

	/** Whop pays the commission to this user. */
	@Column(name = "whop_username", length = 255)
	private String whopUsername;

	@Column(name = "whop_checkout_url", length = 2000)
	private String whopCheckoutUrl;

	@Column(name = "whop_checkout_id", length = 255)
	private String whopCheckoutId;

	/** The price plan the checkout sells. A product published again gets a new plan and needs a new checkout. */
	@Column(name = "whop_checkout_plan_id", length = 255)
	private String whopCheckoutPlanId;

	@Column(name = "clicks", nullable = false)
	private int clicks;
}
