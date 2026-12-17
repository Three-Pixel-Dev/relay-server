package com.expnai.relay.domain.entity;

import java.math.BigDecimal;
import java.time.Instant;

import com.expnai.relay.common.persistence.MasterEntity;
import com.expnai.relay.domain.enums.RelaySubscriptionPlan;
import com.expnai.relay.domain.enums.RelaySubscriptionStatus;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
@Entity
@Table(name = "relay_subscription")
public class RelaySubscription extends MasterEntity {

	@ManyToOne(fetch = FetchType.LAZY, optional = false)
	@JoinColumn(name = "user_id", nullable = false)
	private RelayUser user;

	@Enumerated(EnumType.STRING)
	@Column(name = "plan", nullable = false, length = 20)
	private RelaySubscriptionPlan plan;

	/** No trial — new paid subscriptions start ACTIVE (payment provider TBD). */
	@Enumerated(EnumType.STRING)
	@Column(name = "status", nullable = false, length = 20)
	private RelaySubscriptionStatus status = RelaySubscriptionStatus.ACTIVE;

	@Column(name = "stripe_customer_id", length = 255)
	private String stripeCustomerId;

	@Column(name = "stripe_subscription_id", length = 255)
	private String stripeSubscriptionId;

	@Column(name = "current_period_start")
	private Instant currentPeriodStart;

	@Column(name = "current_period_end")
	private Instant currentPeriodEnd;

	@Column(name = "cancel_at_period_end", nullable = false)
	private boolean cancelAtPeriodEnd = false;

	@Column(name = "canceled_at")
	private Instant canceledAt;

	/** Captured checkout total. Null on older rows and on free admin grants. */
	@Column(name = "amount_usd", precision = 12, scale = 2)
	private BigDecimal amountUsd;

	/** PADDLE, STRIPE, or FREE. */
	@Column(name = "payment_provider", length = 20)
	private String paymentProvider;

	/** Paddle transaction id (txn_…) or Stripe checkout/subscription id. */
	@Column(name = "payment_reference", length = 255)
	private String paymentReference;

	@Column(name = "refunded_at")
	private Instant refundedAt;

	/**
	 * When an admin asked Paddle for a refund. Stays set while Paddle still shows the
	 * adjustment as requested. {@link #refundedAt} is set only after Paddle approves it.
	 */
	@Column(name = "refund_requested_at")
	private Instant refundRequestedAt;

	/** Paddle adjustment id (adj_…) for the refund request, once one exists. */
	@Column(name = "refund_adjustment_id", length = 64)
	private String refundAdjustmentId;

	/**
	 * IANA zone from the browser when the user activated this plan (for example Asia/Yangon).
	 * Not used to compute {@link #currentPeriodStart} or {@link #currentPeriodEnd}.
	 */
	@Column(name = "submitted_timezone", length = 64)
	private String submittedTimezone;

	/**
	 * Wall-clock ISO-8601 datetime with numeric offset at that submit
	 * (for example 2026-12-18T00:15:30.123+06:30). Text so UTC JDBC cannot shift it.
	 */
	@Column(name = "submitted_local_at", length = 40)
	private String submittedLocalAt;
}
