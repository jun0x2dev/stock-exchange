package com.exchange.global.util;

import java.math.BigDecimal;
import java.math.RoundingMode;

/** 금액에 비율을 곱하는 계산. 비율 계산에만 BigDecimal을 쓰고 결과는 원 단위로 버린다. */
public final class Rates {

	private Rates() {
	}

	/** 금액 × 비율에서 원 미만을 버린다(프로젝트 정책). 음수가 아닌 금액만 받는다. */
	public static long floor(long amount, BigDecimal rate) {
		return BigDecimal.valueOf(amount).multiply(rate).setScale(0, RoundingMode.DOWN).longValueExact();
	}
}
