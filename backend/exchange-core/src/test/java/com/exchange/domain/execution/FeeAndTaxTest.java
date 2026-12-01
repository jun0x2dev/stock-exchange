package com.exchange.domain.execution;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import com.exchange.IntegrationTest;
import com.exchange.domain.execution.dto.ExecutionResponse;
import com.exchange.domain.execution.service.ExecutionService;
import com.exchange.engine.Side;
import com.exchange.global.error.BusinessException;
import com.exchange.global.error.ErrorCode;

/** 수수료(0.015%)와 매도 세금이 원 미만을 버려 계산되고, 복식부기와 예약금이 어긋나지 않는지 검증한다. */
class FeeAndTaxTest extends IntegrationTest {

	@Autowired
	private ExecutionService executionService;

	// 어떤 경우에도 불변식이 깨지지 않아야 한다.
	@AfterEach
	void invariants() {
		assertInvariants();
	}

	@Test
	@DisplayName("코스닥은 증권거래세 0.20%만 내고, 수수료와 세금은 각각 시스템 계정으로 간다")
	void kosdaqTax() {
		String symbol = stock("KOSDAQ");
		Trader seller = trader(0);
		giveStock(seller, symbol, 10);
		Trader buyer = trader(1_000_000);
		place(seller, symbol, Side.SELL, 71_000, 10);
		place(buyer, symbol, Side.BUY, 71_000, 10);
		awaitProcessed(symbol);

		// 대금 710,000원. 수수료 106원(106.5), 증권거래세 1,420원, 농어촌특별세 0원.
		assertThat(jdbc.queryForObject("SELECT buy_fee || ' ' || sell_fee || ' ' || transaction_tax || ' ' || rural_tax "
			+ "FROM execution WHERE symbol = ?", String.class, symbol)).isEqualTo("106 106 1420 0");
		assertThat(cash(seller)).isEqualTo(710_000 - 106 - 1_420);
		assertThat(cash(buyer)).isEqualTo(1_000_000 - 710_000 - 106);
		assertThat(systemLedger("FEE", symbol)).isEqualTo(212);
		assertThat(systemLedger("TAX", symbol)).isEqualTo(1_420);
	}

	@Test
	@DisplayName("세율은 체결일에 시행 중인 것을 쓰고, 아직 시행 전인 세율은 쓰지 않는다")
	void usesRateInEffect() {
		String symbol = stock("KOSDAQ");
		jdbc.update("INSERT INTO tax_rate VALUES ('KOSDAQ', CAST(timezone('Asia/Seoul', now()) AS date) + 1, 0.009, 0, 'test')");
		try {
			trade(symbol, 1);
			assertThat(tax(symbol)).isEqualTo(142);
			jdbc.update("INSERT INTO tax_rate VALUES ('KOSDAQ', CAST(timezone('Asia/Seoul', now()) AS date), 0.003, 0, 'test')");
			trade(symbol, 1);
			// 71,000원 × 0.3% = 213원
			assertThat(tax(symbol)).isEqualTo(142 + 213);
		} finally {
			jdbc.update("DELETE FROM tax_rate WHERE source = 'test'");
		}
	}

	@Test
	@DisplayName("수수료까지 낼 돈이 없으면 주문하지 못한다")
	void reservesFee() {
		String symbol = stock();
		Trader short1 = trader(71_009);
		assertThatThrownBy(() -> place(short1, symbol, Side.BUY, 71_000, 1)).isInstanceOfSatisfying(
			BusinessException.class, e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.INSUFFICIENT_CASH));
		Trader enough = trader(71_010);
		place(enough, symbol, Side.BUY, 71_000, 1);
		assertThat(jdbc.queryForObject("SELECT fee_rate FROM orders WHERE account_id = ?", String.class,
			enough.accountId())).isEqualTo("0.000150");
	}

	@Test
	@DisplayName("여러 번 나눠 체결돼도 예약금으로 대금과 수수료를 모두 내고, 남은 예약은 정확히 풀린다")
	void partialFillsStayWithinReserve() {
		String symbol = stock();
		Trader seller = trader(0);
		giveStock(seller, symbol, 10);
		Trader buyer = trader(710_106);
		place(buyer, symbol, Side.BUY, 71_000, 10);
		for (int i = 0; i < 10; i++) {
			place(seller, symbol, Side.SELL, 70_900, 1);
			awaitProcessed(symbol);
		}
		// 체결가는 먼저 걸려 있던 매수 주문의 가격(71,000원)이다. 한 주씩 사서 수수료는 10원(10.65)씩 모두 100원,
		// 예약은 한 번에 계산한 수수료 106원(106.5)을 잡았으므로 버림이 많아진 6원이 남아 풀린다.
		assertThat(cash(buyer)).isEqualTo(710_106 - 710_000 - 100);
		assertThat(accountService.get(buyer.userId(), buyer.accountId()).reservedCash()).isZero();
	}

	@Test
	@DisplayName("내 체결 내역에 내가 낸 수수료와 세금이 나온다")
	void showsMyCosts() {
		String symbol = stock();
		Trader seller = trader(0);
		giveStock(seller, symbol, 10);
		Trader buyer = trader(1_000_000);
		place(seller, symbol, Side.SELL, 70_500, 10);
		place(buyer, symbol, Side.BUY, 70_500, 10);
		awaitProcessed(symbol);
		ExecutionResponse bought = executionService.findMine(buyer.userId(), buyer.accountId(), null, 10).items().getFirst();
		ExecutionResponse sold = executionService.findMine(seller.userId(), seller.accountId(), null, 10).items().getFirst();
		assertThat(List.of(bought.fee(), bought.tax(), sold.fee(), sold.tax())).containsExactly(105L, 0L, 105L, 352L + 1_057L);
	}

	// 한 주를 사고판다.
	private void trade(String symbol, long quantity) {
		Trader seller = trader(0);
		giveStock(seller, symbol, quantity);
		place(seller, symbol, Side.SELL, 71_000, quantity);
		place(trader(1_000_000), symbol, Side.BUY, 71_000, quantity);
		awaitProcessed(symbol);
	}

	// 종목에서 낸 세금의 합.
	private long tax(String symbol) {
		return jdbc.queryForObject("SELECT sum(transaction_tax + rural_tax) FROM execution WHERE symbol = ?", Long.class, symbol);
	}

	// 계좌의 예수금.
	private long cash(Trader trader) {
		return accountService.get(trader.userId(), trader.accountId()).cashBalance();
	}

	// 이 종목의 체결로 시스템 계정이 받은 금액.
	private long systemLedger(String type, String symbol) {
		return jdbc.queryForObject("""
			SELECT sum(l.cash_delta) FROM cash_ledger l JOIN account a USING (account_id)
			  JOIN execution e ON e.execution_id = l.ref_id AND l.ref_type = 'EXECUTION'
			 WHERE a.account_type = ? AND e.symbol = ?
			""", Long.class, type, symbol);
	}
}
