package com.exchange.domain.order;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.ArrayList;
import java.util.List;

import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;

import com.exchange.IntegrationTest;
import com.exchange.domain.account.dto.AccountResponse;
import com.exchange.domain.order.dto.AmendOrderRequest;
import com.exchange.domain.order.dto.AmendResponse;
import com.exchange.domain.order.dto.OrderResponse;
import com.exchange.domain.order.dto.PlaceOrderRequest;
import com.exchange.domain.order.entity.OrderStatus;
import com.exchange.domain.order.entity.OrderType;
import com.exchange.engine.BookSnapshot.Level;
import com.exchange.engine.Side;
import com.exchange.global.error.BusinessException;
import com.exchange.global.error.ErrorCode;

/** 시장가 주문과 주문 정정이 예약금·원장과 어긋나지 않고, 정해 둔 우선순위를 지키는지 검증한다. */
class MarketAndAmendTest extends IntegrationTest {

	// 기준가 71,000원 종목의 상한가와 하한가.
	private static final long UPPER = 92_300;

	// 어떤 경우에도 불변식이 깨지지 않아야 한다.
	@AfterEach
	void invariants() {
		assertInvariants();
	}

	@Test
	@DisplayName("시장가 매수는 싼 매도 호가부터 차례로 받고, 남은 수량은 취소하며 쓰지 않은 예약금을 돌려준다")
	void marketBuy() {
		String symbol = stock();
		Trader seller = trader(0);
		giveStock(seller, symbol, 5);
		place(seller, symbol, Side.SELL, 71_000, 2);
		place(seller, symbol, Side.SELL, 71_100, 2);
		Trader buyer = trader(1_000_000);
		OrderResponse order = market(buyer, symbol, Side.BUY, 5);
		// 상한가로 예약한다: 92,300원 × 5주 = 461,500원과 수수료 69원.
		assertThat(order.price()).isEqualTo(UPPER);
		awaitProcessed(symbol);

		OrderResponse done = orderService.get(buyer.userId(), order.orderId());
		assertThat(done.status()).isEqualTo(OrderStatus.CANCELED);
		assertThat(done.filledQuantity()).isEqualTo(4);
		// 142,000원(수수료 21원)과 142,200원(수수료 21원)만 나갔다.
		assertThat(account(buyer)).isEqualTo(new AccountResponse(buyer.accountId(), 1_000_000 - 284_200 - 42, 0,
			1_000_000 - 284_200 - 42));
		assertThat(orderService.book(symbol).asks()).isEmpty();
	}

	@Test
	@DisplayName("상대 호가가 없으면 시장가는 바로 취소된다")
	void marketWithoutBook() {
		String symbol = stock();
		Trader buyer = trader(1_000_000);
		OrderResponse order = market(buyer, symbol, Side.BUY, 1);
		awaitProcessed(symbol);
		assertThat(orderService.get(buyer.userId(), order.orderId()).status()).isEqualTo(OrderStatus.CANCELED);
		assertThat(account(buyer).availableCash()).isEqualTo(1_000_000);
	}

	@Test
	@DisplayName("시장가 매수는 상한가로 예약하므로, 더 싸게 살 수 있어도 상한가만큼 돈이 있어야 한다")
	void marketBuyNeedsUpperLimitCash() {
		String symbol = stock();
		Trader buyer = trader(92_000);
		assertError(ErrorCode.INSUFFICIENT_CASH, () -> market(buyer, symbol, Side.BUY, 1));
	}

	@Test
	@DisplayName("시장가 매도는 높은 매수 호가부터 받는다")
	void marketSell() {
		String symbol = stock();
		Trader buyer = trader(1_000_000);
		place(buyer, symbol, Side.BUY, 70_900, 1);
		place(buyer, symbol, Side.BUY, 71_000, 1);
		Trader seller = trader(0);
		giveStock(seller, symbol, 2);
		market(seller, symbol, Side.SELL, 2);
		awaitProcessed(symbol);
		assertThat(jdbc.queryForList("SELECT price FROM execution WHERE symbol = ? ORDER BY event_seq", Long.class, symbol))
			.containsExactly(71_000L, 70_900L);
	}

	@Test
	@DisplayName("시장가에 가격을 보내거나 지정가에 가격이 없으면 거부한다")
	void validatesPriceByType() throws Exception {
		Trader trader = trader(1_000_000);
		MockHttpSession session = new MockHttpSession();
		mockMvc.perform(post("/api/v1/auth/login").session(session).with(csrf()).param("loginId", trader.loginId())
			.param("password", PASSWORD)).andExpect(status().isOk());
		String body = "{\"accountId\":%d,\"symbol\":\"900010\",\"side\":\"BUY\",\"orderType\":\"%s\",%s\"quantity\":1}";
		for (String content : List.of(body.formatted(trader.accountId(), "MARKET", "\"price\":71000,"),
			body.formatted(trader.accountId(), "LIMIT", ""))) {
			mockMvc.perform(post("/api/v1/orders").session(session).with(csrf()).header("Idempotency-Key", key())
				.contentType(MediaType.APPLICATION_JSON).content(content)).andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.error.code").value("INVALID_REQUEST"));
		}
	}

	@Test
	@DisplayName("매수 가격을 올리면 차액을 먼저 예약하고, 엔진이 정정하면 주문과 예약금이 새 가격으로 바뀐다")
	void amendBuyPriceUp() {
		String symbol = stock();
		Trader buyer = trader(1_000_000);
		OrderResponse order = place(buyer, symbol, Side.BUY, 70_000, 10);
		awaitProcessed(symbol);
		AmendResponse amend = amend(buyer, order, 70_500, 10);
		// 700,000원 + 수수료 105원에서 705,000원 + 수수료 105원(105.75)으로: 차액 5,000원
		assertThat(jdbc.queryForObject("SELECT reserved_extra FROM order_amend WHERE amend_id = ?", Long.class,
			amend.amendId())).isEqualTo(5_000);
		awaitAmended(amend);
		OrderResponse amended = orderService.get(buyer.userId(), order.orderId());
		assertThat(List.of(amended.price(), amended.quantity())).containsExactly(70_500L, 10L);
		assertThat(account(buyer).reservedCash()).isEqualTo(705_105);
		assertThat(orderService.book(symbol).bids()).containsExactly(new Level(70_500, 10));
	}

	@Test
	@DisplayName("정정한 가격이 상대 호가와 맞으면 바로 체결되고, 체결가는 먼저 있던 매도 가격이다")
	void amendCrossesBook() {
		String symbol = stock();
		Trader seller = trader(0);
		giveStock(seller, symbol, 3);
		place(seller, symbol, Side.SELL, 71_000, 3);
		Trader buyer = trader(1_000_000);
		OrderResponse order = place(buyer, symbol, Side.BUY, 70_000, 5);
		awaitProcessed(symbol);
		awaitAmended(amend(buyer, order, 71_100, 5));
		awaitProcessed(symbol);
		OrderResponse after = orderService.get(buyer.userId(), order.orderId());
		assertThat(after.filledQuantity()).isEqualTo(3);
		assertThat(jdbc.queryForObject("SELECT price FROM execution WHERE symbol = ?", Long.class, symbol))
			.isEqualTo(71_000);
		// 남은 2주는 71,100원으로 예약돼 있다: 142,200원 + 수수료 21원
		assertThat(account(buyer).reservedCash()).isEqualTo(142_221);
	}

	@Test
	@DisplayName("남은 수량만 줄이면 순서를 지키고, 가격을 바꾸면 그 가격의 맨 뒤로 간다")
	void priority() {
		String symbol = stock();
		Trader first = trader(1_000_000);
		Trader second = trader(1_000_000);
		OrderResponse a = place(first, symbol, Side.BUY, 70_000, 5);
		OrderResponse b = place(second, symbol, Side.BUY, 70_000, 5);
		awaitProcessed(symbol);
		awaitAmended(amend(first, a, 70_000, 2));
		Trader seller = trader(0);
		giveStock(seller, symbol, 10);
		place(seller, symbol, Side.SELL, 70_000, 1);
		awaitProcessed(symbol);
		assertThat(orderService.get(first.userId(), a.orderId()).filledQuantity()).isEqualTo(1);

		// 가격을 바꿨다가 되돌리면 맨 뒤로 간다.
		awaitAmended(amend(first, a, 69_900, 1));
		awaitAmended(amend(first, a, 70_000, 1));
		place(seller, symbol, Side.SELL, 70_000, 1);
		awaitProcessed(symbol);
		assertThat(orderService.get(second.userId(), b.orderId()).filledQuantity()).isEqualTo(1);
		assertThat(orderService.get(first.userId(), a.orderId()).filledQuantity()).isEqualTo(1);
	}

	@Test
	@DisplayName("매도 주문의 수량을 줄이면 묶인 주식이 풀린다")
	void amendSellReduces() {
		String symbol = stock();
		Trader seller = trader(0);
		giveStock(seller, symbol, 10);
		OrderResponse order = place(seller, symbol, Side.SELL, 72_000, 10);
		awaitProcessed(symbol);
		awaitAmended(amend(seller, order, 72_000, 4));
		assertThat(accountService.findPositions(seller.userId(), seller.accountId()).getFirst().sellableQuantity())
			.isEqualTo(6);
	}

	@Test
	@DisplayName("요청한 사이에 다 체결된 주문의 정정은 거부되고 미리 잡은 예약금이 풀린다")
	void rejectsWhenFilledMeanwhile() {
		String symbol = stock();
		Trader buyer = trader(1_000_000);
		OrderResponse order = place(buyer, symbol, Side.BUY, 70_000, 2);
		awaitProcessed(symbol);
		Trader seller = trader(0);
		giveStock(seller, symbol, 2);
		// 반영을 멈춰 DB에는 아직 대기 중인 상태에서 정정을 받는다. 엔진은 매도를 먼저 처리해 다 체결한다.
		stopSettlement();
		try {
			place(seller, symbol, Side.SELL, 70_000, 2);
			AmendResponse amend = amend(buyer, order, 70_500, 2);
			startSettlement();
			awaitDecided(amend);
			assertThat(amendStatus(amend)).isEqualTo("REJECTED");
		} finally {
			startSettlement();
		}
		awaitProcessed(symbol);
		assertThat(account(buyer).reservedCash()).isZero();
	}

	@Test
	@DisplayName("수량을 늘리거나, 바꾸는 것이 없거나, 처리 중인 정정이 있거나, 끝난 주문이면 정정하지 않는다")
	void validatesAmend() {
		String symbol = stock();
		Trader buyer = trader(1_000_000);
		OrderResponse order = place(buyer, symbol, Side.BUY, 70_000, 5);
		awaitProcessed(symbol);
		assertError(ErrorCode.AMEND_NOT_ALLOWED, () -> amend(buyer, order, 70_000, 6));
		assertError(ErrorCode.AMEND_NOT_ALLOWED, () -> amend(buyer, order, 70_000, 5));
		assertError(ErrorCode.INVALID_TICK_SIZE, () -> amend(buyer, order, 70_050, 5));
		assertError(ErrorCode.ORDER_NOT_FOUND, () -> orderService.amend(trader(0).userId(), order.orderId(), key(),
			new AmendOrderRequest(69_900L, 5L)));

		stopSettlement();
		try {
			String key = key();
			AmendResponse first = orderService.amend(buyer.userId(), order.orderId(), key, new AmendOrderRequest(69_900L, 5L));
			assertThat(orderService.amend(buyer.userId(), order.orderId(), key, new AmendOrderRequest(69_900L, 5L)).amendId())
				.isEqualTo(first.amendId());
			assertError(ErrorCode.IDEMPOTENCY_KEY_CONFLICT,
				() -> orderService.amend(buyer.userId(), order.orderId(), key, new AmendOrderRequest(69_800L, 5L)));
			assertError(ErrorCode.AMEND_IN_PROGRESS, () -> amend(buyer, order, 69_800, 5));
		} finally {
			startSettlement();
		}
		orderService.cancel(buyer.userId(), order.orderId());
		assertError(ErrorCode.ORDER_NOT_AMENDABLE, () -> amend(buyer, order, 69_700, 5));
		awaitProcessed(symbol);
		OrderResponse marketOrder = market(buyer, symbol, Side.BUY, 1);
		assertError(ErrorCode.ORDER_NOT_AMENDABLE, () -> amend(buyer, marketOrder, 70_000, 1));
		awaitProcessed(symbol);
	}

	@Test
	@DisplayName("정정과 체결이 겹쳐도 예약금과 원장이 어긋나지 않는다")
	void amendRacesWithFill() throws Exception {
		String symbol = stock();
		Trader seller = trader(0);
		giveStock(seller, symbol, 1_000);
		Trader buyer = trader(100_000_000);
		for (int i = 0; i < 15; i++) {
			OrderResponse order = place(buyer, symbol, Side.BUY, 70_000, 3);
			awaitProcessed(symbol);
			List<Runnable> tasks = new ArrayList<>();
			tasks.add(() -> place(seller, symbol, Side.SELL, 70_000, 1 + (order.orderId() % 3)));
			tasks.add(() -> amend(buyer, order, 70_000 + 100 * (1 + order.orderId() % 2), 2));
			runConcurrently(tasks);
			awaitProcessed(symbol);
			await(() -> jdbc.queryForObject("SELECT count(*) FROM order_amend WHERE status = 'REQUESTED'", Integer.class) == 0);
			// 다 체결됐으면 취소할 것이 없다.
			if (orderService.get(buyer.userId(), order.orderId()).status().isActive()) {
				orderService.cancel(buyer.userId(), order.orderId());
			}
		}
		awaitProcessed(symbol);
		assertThat(account(buyer).reservedCash()).isZero();
	}

	// 정정을 요청한다.
	private AmendResponse amend(Trader trader, OrderResponse order, long price, long remaining) {
		return orderService.amend(trader.userId(), order.orderId(), key(), new AmendOrderRequest(price, remaining));
	}

	// 시장가로 주문한다.
	private OrderResponse market(Trader trader, String symbol, Side side, long quantity) {
		return orderService.place(trader.userId(), key(),
			new PlaceOrderRequest(trader.accountId(), symbol, side, OrderType.MARKET, null, quantity));
	}

	// 정정이 반영되길 기다린다.
	private void awaitAmended(AmendResponse amend) {
		awaitDecided(amend);
		assertThat(amendStatus(amend)).isEqualTo("APPLIED");
	}

	// 엔진이 정정을 처리하길 기다린다.
	private void awaitDecided(AmendResponse amend) {
		await(() -> !"REQUESTED".equals(amendStatus(amend)));
	}

	// 정정 요청의 상태.
	private String amendStatus(AmendResponse amend) {
		return jdbc.queryForObject("SELECT status FROM order_amend WHERE amend_id = ?", String.class, amend.amendId());
	}

	// 계좌 잔고.
	private AccountResponse account(Trader trader) {
		return accountService.get(trader.userId(), trader.accountId());
	}

	// 정해진 에러 코드로 실패하는지 확인한다.
	private static void assertError(ErrorCode code, ThrowingCallable call) {
		assertThatThrownBy(call).isInstanceOfSatisfying(BusinessException.class,
			e -> assertThat(e.getErrorCode()).isEqualTo(code));
	}
}
