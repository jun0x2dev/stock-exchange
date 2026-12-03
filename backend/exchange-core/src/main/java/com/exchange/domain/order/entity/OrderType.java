package com.exchange.domain.order.entity;

/** 주문 유형. 시장가는 보호 가격(매수 상한가, 매도 하한가)까지 체결하고 남은 수량은 취소한다(프로젝트 정책). */
public enum OrderType {
	LIMIT, MARKET
}
