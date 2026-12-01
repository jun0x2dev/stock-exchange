package com.exchange.domain.execution.entity;

import java.time.Instant;

import com.exchange.engine.EngineEvent;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

/** 체결. 종목별 이벤트 순번으로 이중 반영을 막으며 INSERT만 한다. */
@Entity
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Execution {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long executionId;

	private String symbol;

	private long eventSeq;

	private long buyOrderId;

	private long sellOrderId;

	private long price;

	private long quantity;

	private long buyFee;

	private long sellFee;

	private long transactionTax;

	private long ruralTax;

	// 앱 시계가 아니라 DB 시계로 남긴다.
	@Column(insertable = false, updatable = false)
	private Instant executedAt;

	/** 엔진의 체결 이벤트와 이 체결에 매긴 수수료·세금으로 만든다. */
	public static Execution of(String symbol, EngineEvent.Traded event, Costs costs) {
		Execution execution = new Execution();
		execution.symbol = symbol;
		execution.eventSeq = event.seq();
		execution.buyOrderId = event.buyOrderId();
		execution.sellOrderId = event.sellOrderId();
		execution.price = event.price();
		execution.quantity = event.quantity();
		execution.buyFee = costs.buyFee();
		execution.sellFee = costs.sellFee();
		execution.transactionTax = costs.transactionTax();
		execution.ruralTax = costs.ruralTax();
		return execution;
	}

	/** 체결 한 건의 수수료와 세금. 세금은 매도자만 낸다. */
	public record Costs(long buyFee, long sellFee, long transactionTax, long ruralTax) {

		/** 매도자가 내는 세금의 합. */
		public long tax() {
			return Math.addExact(transactionTax, ruralTax);
		}
	}
}
