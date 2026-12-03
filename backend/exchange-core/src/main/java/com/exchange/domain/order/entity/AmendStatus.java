package com.exchange.domain.order.entity;

/** 정정 요청의 상태. 엔진이 처리하면 반영되거나, 주문이 이미 끝나 거부된다. */
public enum AmendStatus {
	REQUESTED, APPLIED, REJECTED
}
