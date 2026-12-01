package com.exchange.domain.stock.dto;

import java.math.BigDecimal;

import com.exchange.market.PricePolicy;
import com.exchange.domain.stock.entity.StockStatus;
import com.exchange.domain.stock.repository.StockRepository.StockPrice;

/** 종목과 현재가, 수수료율과 매도 세율. 체결이 없으면 기준가를 현재가로 쓴다. 비율은 화면의 안내용이다. */
public record StockResponse(String symbol, String name, String market, StockStatus status, long basePrice,
		long lastPrice, long upperLimit, long lowerLimit, BigDecimal feeRate, BigDecimal sellTaxRate) {

	/** 조회 결과에서 만든다. */
	public static StockResponse of(StockPrice row, BigDecimal feeRate) {
		long lastPrice = row.getLastPrice() == null ? row.getBasePrice() : row.getLastPrice();
		return new StockResponse(row.getSymbol(), row.getName(), row.getMarket(), StockStatus.valueOf(row.getStatus()),
			row.getBasePrice(), lastPrice, PricePolicy.upperLimit(row.getBasePrice()),
			PricePolicy.lowerLimit(row.getBasePrice()), feeRate, row.getSellTaxRate());
	}
}
