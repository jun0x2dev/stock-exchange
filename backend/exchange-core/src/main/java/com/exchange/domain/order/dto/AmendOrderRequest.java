package com.exchange.domain.order.dto;

import com.exchange.global.util.RequestHash;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;

/** 주문 정정 요청. 가격을 바꾸거나 남은 수량을 줄인다. 수량을 늘리려면 새로 주문한다. */
public record AmendOrderRequest(@NotNull @Positive @Max(1_000_000_000) Long price,
		@NotNull @Positive @Max(1_000_000) Long remaining) {

	/** 같은 멱등키로 온 요청이 같은 내용인지 비교할 해시. */
	public String hash() {
		return RequestHash.of("AMEND", price, remaining);
	}
}
