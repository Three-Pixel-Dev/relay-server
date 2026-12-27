package com.expnai.relay.domain.entity;

import java.math.BigDecimal;
import java.time.Instant;

import com.expnai.relay.common.persistence.MasterEntity;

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
@Table(name = "relay_order")
public class RelayOrder extends MasterEntity {

	@ManyToOne(fetch = FetchType.LAZY, optional = false)
	@JoinColumn(name = "product_id", nullable = false)
	private RelayProduct product;

	/** Customer paid, in USD. Whop {@code usd_total}, else {@code total}. */
	@Column(name = "amount", nullable = false, precision = 12, scale = 2)
	private BigDecimal amount;

	/** Creator payout after Whop fees, in USD. Whop {@code amount_after_fees}. Null until Whop reports it. */
	@Column(name = "net_amount", precision = 12, scale = 2)
	private BigDecimal netAmount;

	@Column(name = "source", length = 255)
	private String source;

	@Column(name = "external_id", length = 255)
	private String externalId;

	/** Distribute channel that brought the buyer. Null until Whop has been asked. */
	@Column(name = "sale_channel", length = 30)
	private String saleChannel;

	/** The affiliate creator whose link the buyer used. Null for every other sale. */
	@Column(name = "affiliate_creator_id")
	private Long affiliateCreatorId;

	@Column(name = "ordered_at", nullable = false)
	private Instant orderedAt;
}
