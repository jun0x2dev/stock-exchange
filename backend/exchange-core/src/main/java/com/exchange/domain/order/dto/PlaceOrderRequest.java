package com.exchange.domain.order.dto;

import com.exchange.domain.order.entity.OrderType;
import com.exchange.engine.Side;
import com.exchange.global.util.RequestHash;

import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

/** 주문 접수 요청. 지정가는 가격이 있어야 하고, 시장가는 가격을 보내지 않는다. */
public record PlaceOrderRequest(@NotNull Long accountId, @NotBlank @Size(max = 12) String symbol, @NotNull Side side,
		@NotNull OrderType orderType, @Positive @Max(1_000_000_000) Long price,
		@NotNull @Positive @Max(1_000_000) Long quantity) {

	/** 지정가에만 가격이 있다. 시장가에 가격이 오면 사용자가 그 가격을 기대한 것이므로 받지 않는다. */
	@AssertTrue
	public boolean isPriceMatchingType() {
		return orderType == null || (orderType == OrderType.LIMIT) == (price != null);
	}

	/** 같은 멱등키로 온 요청이 같은 내용인지 비교할 해시. */
	public String hash() {
		return RequestHash.of(accountId, symbol, side, orderType, price, quantity);
	}
}
