package com.exchange.domain.order.dto;

import java.time.Instant;

import com.exchange.domain.order.entity.Order;
import com.exchange.domain.order.entity.OrderStatus;
import com.exchange.domain.order.entity.OrderType;
import com.exchange.engine.Side;

/** 주문 조회 결과. 시장가의 가격은 체결 상한(매수 상한가, 매도 하한가)이다. */
public record OrderResponse(long orderId, long accountId, String symbol, Side side, OrderType orderType, long price,
		long quantity, long filledQuantity, OrderStatus status, boolean cancelRequested, Instant createdAt) {

	/** 엔티티에서 만든다. */
	public static OrderResponse from(Order order) {
		return new OrderResponse(order.getOrderId(), order.getAccountId(), order.getSymbol(), order.getSide(),
			order.getOrderType(), order.getPrice(), order.getQuantity(), order.getFilledQuantity(), order.getStatus(),
			order.getCancelRequestedAt() != null, order.getCreatedAt());
	}
}
