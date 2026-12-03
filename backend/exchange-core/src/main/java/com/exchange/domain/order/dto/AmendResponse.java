package com.exchange.domain.order.dto;

import com.exchange.domain.order.entity.AmendStatus;
import com.exchange.domain.order.entity.OrderAmend;

/** 정정 요청의 결과. 엔진이 처리하면 상태가 바뀌고 주문 조회에 반영된다. */
public record AmendResponse(long amendId, long orderId, long price, long remaining, AmendStatus status) {

	/** 엔티티에서 만든다. */
	public static AmendResponse from(OrderAmend amend) {
		return new AmendResponse(amend.getAmendId(), amend.getOrderId(), amend.getPrice(), amend.getRemaining(),
			amend.getStatus());
	}
}
