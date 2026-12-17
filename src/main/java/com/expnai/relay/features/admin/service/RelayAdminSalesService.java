package com.expnai.relay.features.admin.service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.expnai.relay.domain.entity.RelayOrder;
import com.expnai.relay.domain.entity.RelayProduct;
import com.expnai.relay.domain.entity.RelayUser;
import com.expnai.relay.domain.repository.RelayOrderRepository;
import com.expnai.relay.features.admin.dto.RelayAdminSalesResponse;
import com.expnai.relay.features.admin.dto.RelayAdminSalesResponse.RelayAdminSaleRow;
import com.expnai.relay.features.whop.service.RelayWhopNetBackfill;

@Service
public class RelayAdminSalesService {

	private static final int MAX_ROWS = 200;

	private final RelayOrderRepository orderRepository;

	@Autowired(required = false)
	private RelayWhopNetBackfill netBackfill;

	public RelayAdminSalesService(RelayOrderRepository orderRepository) {
		this.orderRepository = orderRepository;
	}

	@Transactional(readOnly = true)
	public RelayAdminSalesResponse list() {
		if (netBackfill != null) {
			netBackfill.fillRecentMissing();
		}
		BigDecimal total = orderRepository.sumAmount();
		String revenue = money(total);
		String net = orderRepository.countMissingNetAmount() == 0 ? money(orderRepository.sumNetAmount()) : null;
		List<RelayAdminSaleRow> items = orderRepository
				.findAllByOrderByOrderedAtDesc(PageRequest.of(0, MAX_ROWS))
				.stream()
				.map(RelayAdminSalesService::toRow)
				.toList();
		return new RelayAdminSalesResponse(revenue, net, orderRepository.count(), items);
	}

	private static String money(BigDecimal amount) {
		return "$" + (amount == null ? "0.00" : amount.setScale(2, RoundingMode.HALF_UP).toPlainString());
	}

	private static RelayAdminSaleRow toRow(RelayOrder order) {
		RelayProduct product = order.getProduct();
		RelayUser seller = product != null ? product.getUser() : null;
		BigDecimal amount = order.getAmount() == null ? BigDecimal.ZERO : order.getAmount();
		String net = order.getNetAmount() == null
				? null
				: order.getNetAmount().setScale(2, RoundingMode.HALF_UP).toPlainString();
		return new RelayAdminSaleRow(
				order.getId(),
				product != null ? product.getId() : null,
				product != null && product.getName() != null ? product.getName() : "Product",
				seller != null && seller.getEmail() != null ? seller.getEmail() : "",
				amount.setScale(2, RoundingMode.HALF_UP).toPlainString(),
				net,
				order.getSource() != null ? order.getSource() : "",
				order.getExternalId() != null ? order.getExternalId() : "",
				order.getOrderedAt() != null ? order.getOrderedAt().toString() : null);
	}
}
