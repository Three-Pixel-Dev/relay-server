package com.expnai.relay.features.admin.service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;

import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.expnai.relay.domain.entity.RelayOrder;
import com.expnai.relay.domain.entity.RelayProduct;
import com.expnai.relay.domain.entity.RelayUser;
import com.expnai.relay.domain.repository.RelayOrderRepository;
import com.expnai.relay.features.admin.dto.RelayAdminSalesResponse;
import com.expnai.relay.features.admin.dto.RelayAdminSalesResponse.RelayAdminSaleRow;

@Service
public class RelayAdminSalesService {

	private static final int MAX_ROWS = 200;

	private final RelayOrderRepository orderRepository;

	public RelayAdminSalesService(RelayOrderRepository orderRepository) {
		this.orderRepository = orderRepository;
	}

	@Transactional(readOnly = true)
	public RelayAdminSalesResponse list() {
		BigDecimal total = orderRepository.sumAmount();
		String revenue = "$" + (total == null
				? "0.00"
				: total.setScale(2, RoundingMode.HALF_UP).toPlainString());
		List<RelayAdminSaleRow> items = orderRepository
				.findAllByOrderByOrderedAtDesc(PageRequest.of(0, MAX_ROWS))
				.stream()
				.map(RelayAdminSalesService::toRow)
				.toList();
		return new RelayAdminSalesResponse(revenue, orderRepository.count(), items);
	}

	private static RelayAdminSaleRow toRow(RelayOrder order) {
		RelayProduct product = order.getProduct();
		RelayUser seller = product != null ? product.getUser() : null;
		BigDecimal amount = order.getAmount() == null ? BigDecimal.ZERO : order.getAmount();
		return new RelayAdminSaleRow(
				order.getId(),
				product != null ? product.getId() : null,
				product != null && product.getName() != null ? product.getName() : "Product",
				seller != null && seller.getEmail() != null ? seller.getEmail() : "",
				amount.setScale(2, RoundingMode.HALF_UP).toPlainString(),
				order.getSource() != null ? order.getSource() : "",
				order.getExternalId() != null ? order.getExternalId() : "",
				order.getOrderedAt() != null ? order.getOrderedAt().toString() : null);
	}
}
