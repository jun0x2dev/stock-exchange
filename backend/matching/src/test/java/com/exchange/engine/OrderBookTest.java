package com.exchange.engine;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import com.exchange.engine.EngineEvent.Accepted;
import com.exchange.engine.EngineEvent.AmendRejected;
import com.exchange.engine.EngineEvent.Amended;
import com.exchange.engine.EngineEvent.Canceled;
import com.exchange.engine.EngineEvent.Traded;

/** 매칭 규칙과 결정성을 검증한다. */
class OrderBookTest {

	private final OrderBook book = new OrderBook("T", 0);

	@Test
	@DisplayName("가격이 맞지 않으면 체결하지 않고 호가창에 올린다")
	void restsWhenNotCrossed() {
		book.place(1, 10, Side.SELL, 101, 5, false);
		assertThat(book.place(2, 20, Side.BUY, 100, 3, false)).containsExactly(new Accepted(2, 2));
		assertThat(book.snapshot(10)).isEqualTo(new BookSnapshot("T", 2,
			List.of(new BookSnapshot.Level(100, 3)), List.of(new BookSnapshot.Level(101, 5))));
	}

	@Test
	@DisplayName("먼저 있던 주문의 가격으로 체결하고 남은 수량을 호가창에 올린다")
	void tradesAtMakerPrice() {
		book.place(1, 10, Side.SELL, 100, 5, false);
		assertThat(book.place(2, 20, Side.BUY, 105, 8, false)).containsExactly(new Accepted(2, 2), new Traded(3, 2, 1, 100, 5));
		assertThat(book.snapshot(10).bids()).containsExactly(new BookSnapshot.Level(105, 3));
		assertThat(book.snapshot(10).asks()).isEmpty();
	}

	@Test
	@DisplayName("유리한 가격부터, 같은 가격이면 먼저 온 주문부터 체결한다")
	void followsPriceTimePriority() {
		book.place(1, 10, Side.SELL, 102, 1, false);
		book.place(2, 11, Side.SELL, 101, 1, false);
		book.place(3, 12, Side.SELL, 101, 1, false);
		assertThat(book.place(4, 20, Side.BUY, 102, 3, false)).containsExactly(new Accepted(4, 4),
			new Traded(5, 4, 2, 101, 1), new Traded(6, 4, 3, 101, 1), new Traded(7, 4, 1, 102, 1));
	}

	@Test
	@DisplayName("부분 체결된 주문은 같은 가격에서 순서를 유지한다")
	void partialFillKeepsPriority() {
		book.place(1, 10, Side.BUY, 100, 5, false);
		book.place(2, 11, Side.BUY, 100, 5, false);
		book.place(3, 20, Side.SELL, 100, 2, false);
		assertThat(book.place(4, 21, Side.SELL, 100, 4, false)).containsExactly(new Accepted(5, 4),
			new Traded(6, 1, 4, 100, 3), new Traded(7, 2, 4, 100, 1));
	}

	@Test
	@DisplayName("같은 계좌의 주문을 만나면 나중 주문의 잔량만 취소한다")
	void preventsSelfTrade() {
		book.place(1, 20, Side.SELL, 100, 2, false);
		book.place(2, 10, Side.SELL, 101, 2, false);
		assertThat(book.place(3, 10, Side.BUY, 101, 5, false)).containsExactly(new Accepted(3, 3),
			new Traded(4, 3, 1, 100, 2), new Canceled(5, 3));
		assertThat(book.snapshot(10).asks()).containsExactly(new BookSnapshot.Level(101, 2));
		assertThat(book.snapshot(10).bids()).isEmpty();
	}

	@Test
	@DisplayName("취소하면 호가창에서 빠지고, 이미 빠진 주문의 취소는 아무 일도 하지 않는다")
	void cancels() {
		book.place(1, 10, Side.BUY, 100, 5, false);
		assertThat(book.cancel(1)).containsExactly(new Canceled(2, 1));
		assertThat(book.cancel(1)).isEmpty();
		assertThat(book.snapshot(10)).isEqualTo(new BookSnapshot("T", 2, List.of(), List.of()));
	}

	@Test
	@DisplayName("이미 있는 주문이나 잘못된 수량은 받지 않는다")
	void rejectsInvalidInput() {
		book.place(1, 10, Side.BUY, 100, 5, false);
		assertThatThrownBy(() -> book.place(1, 10, Side.BUY, 100, 5, false)).isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> book.place(2, 10, Side.BUY, 100, 0, false)).isInstanceOf(IllegalArgumentException.class);
	}

	@ParameterizedTest(name = "시드 {0}")
	@ValueSource(longs = { 1, 7, 42, 2026, 987654321 })
	@DisplayName("무작위 주문에서 결과가 항상 같고, 호가가 교차하지 않으며, 수량이 보존된다")
	void randomOrdersKeepInvariants(long seed) {
		List<EngineEvent> first = simulate(seed);
		assertThat(simulate(seed)).isEqualTo(first);
	}

	// 무작위 주문과 취소를 넣으면서 매번 조건을 검사하고, 나온 이벤트를 모두 반환한다.
	@Test
	@DisplayName("시장가는 보호 가격까지 상대 호가를 차례로 받고 남은 수량은 취소한다")
	void marketOrderTakesBookAndCancelsRest() {
		OrderBook book = new OrderBook("T", 0);
		book.place(1, 10, Side.SELL, 100, 2, false);
		book.place(2, 11, Side.SELL, 101, 2, false);
		assertThat(book.place(3, 20, Side.BUY, 130, 5, true)).containsExactly(new Accepted(3, 3),
			new Traded(4, 3, 1, 100, 2), new Traded(5, 3, 2, 101, 2), new Canceled(6, 3));
		assertThat(book.snapshot(10).bids()).isEmpty();
		// 상대 호가가 없으면 바로 모두 취소된다.
		assertThat(book.place(4, 20, Side.BUY, 130, 1, true)).containsExactly(new Accepted(7, 4), new Canceled(8, 4));
	}

	@Test
	@DisplayName("가격은 그대로 두고 잔량만 줄이면 순서를 지킨다")
	void reducingKeepsPriority() {
		OrderBook book = new OrderBook("T", 0);
		book.place(1, 10, Side.BUY, 100, 5, false);
		book.place(2, 11, Side.BUY, 100, 5, false);
		assertThat(book.amend(1, 100, 2)).containsExactly(new Amended(3, 1, 100, 2));
		assertThat(book.place(3, 20, Side.SELL, 100, 3, false)).containsExactly(new Accepted(4, 3),
			new Traded(5, 1, 3, 100, 2), new Traded(6, 2, 3, 100, 1));
	}

	@Test
	@DisplayName("가격을 바꾸면 새 가격의 맨 뒤로 가고, 상대 호가와 맞으면 바로 체결된다")
	void repricingLosesPriorityAndMayTrade() {
		OrderBook book = new OrderBook("T", 0);
		book.place(1, 10, Side.BUY, 99, 5, false);
		book.place(2, 11, Side.BUY, 100, 5, false);
		book.place(3, 12, Side.SELL, 101, 2, false);
		assertThat(book.amend(1, 100, 5)).containsExactly(new Amended(4, 1, 100, 5));
		assertThat(book.place(4, 20, Side.SELL, 100, 1, false)).containsExactly(new Accepted(5, 4),
			new Traded(6, 2, 4, 100, 1));
		assertThat(book.amend(1, 101, 9)).containsExactly(new Amended(7, 1, 101, 5), new Traded(8, 1, 3, 101, 2));
		assertThat(book.snapshot(10).bids().getFirst()).isEqualTo(new BookSnapshot.Level(101, 3));
	}

	@Test
	@DisplayName("없거나 끝난 주문의 정정은 거부하고, 정정으로 자기 주문과 만나면 남은 수량을 취소한다")
	void rejectsOrCancelsAmend() {
		OrderBook book = new OrderBook("T", 0);
		assertThat(book.amend(9, 100, 1)).containsExactly(new AmendRejected(1, 9));
		book.place(1, 10, Side.BUY, 99, 5, false);
		book.place(2, 10, Side.SELL, 101, 5, false);
		assertThat(book.amend(1, 101, 5)).containsExactly(new Amended(4, 1, 101, 5), new Canceled(5, 1));
		assertThat(book.amend(1, 100, 1)).containsExactly(new AmendRejected(6, 1));
	}

	private static List<EngineEvent> simulate(long seed) {
		Random random = new Random(seed);
		OrderBook book = new OrderBook("T", 0);
		List<EngineEvent> all = new ArrayList<>();
		Map<Long, Long> remaining = new HashMap<>();
		Map<Long, Long> account = new HashMap<>();
		long seq = 0;
		for (long id = 1; id <= 20_000; id++) {
			List<EngineEvent> events;
			int kind = random.nextInt(10);
			boolean market = kind == 4;
			if (kind < 2 && id > 1) {
				events = book.cancel(1 + random.nextLong(id - 1));
			} else if (kind < 4 && id > 1) {
				long target = 1 + random.nextLong(id - 1);
				long before = remaining.getOrDefault(target, 0L);
				events = book.amend(target, 90 + random.nextInt(21), 1 + random.nextInt(50));
				// 잔량은 늘지 않는다.
				events.stream().filter(Amended.class::isInstance).map(Amended.class::cast)
					.forEach(amended -> assertThat(amended.remaining()).isLessThanOrEqualTo(before));
			} else {
				long quantity = 1 + random.nextInt(50);
				Side side = random.nextBoolean() ? Side.BUY : Side.SELL;
				remaining.put(id, quantity);
				account.put(id, 1L + random.nextInt(5));
				events = book.place(id, account.get(id), side, market ? (side == Side.BUY ? 200 : 1) : 90 + random.nextInt(21),
					quantity, market);
			}
			for (EngineEvent event : events) {
				assertThat(event.seq()).isEqualTo(++seq);
				switch (event) {
					case Accepted accepted -> assertThat(remaining).containsKey(accepted.orderId());
					case Traded t -> {
						assertThat(account.get(t.buyOrderId())).isNotEqualTo(account.get(t.sellOrderId()));
						assertThat(remaining.merge(t.buyOrderId(), -t.quantity(), Long::sum)).isNotNegative();
						assertThat(remaining.merge(t.sellOrderId(), -t.quantity(), Long::sum)).isNotNegative();
					}
					case Canceled canceled -> assertThat(remaining.remove(canceled.orderId())).isPositive();
					case Amended amended -> remaining.put(amended.orderId(), amended.remaining());
					// 호가창에 없는 주문만 정정을 거부한다.
					case AmendRejected rejected -> assertThat(remaining.getOrDefault(rejected.orderId(), 0L)).isZero();
				}
			}
			if (market) {
				// 시장가는 호가창에 남지 않는다.
				assertThat(remaining.getOrDefault(id, 0L)).isZero();
			}
			all.addAll(events);
			BookSnapshot snapshot = book.snapshot(Integer.MAX_VALUE);
			if (!snapshot.bids().isEmpty() && !snapshot.asks().isEmpty()) {
				assertThat(snapshot.bids().getFirst().price()).isLessThan(snapshot.asks().getFirst().price());
			}
		}
		BookSnapshot snapshot = book.snapshot(Integer.MAX_VALUE);
		long onBook = snapshot.bids().stream().mapToLong(BookSnapshot.Level::quantity).sum()
			+ snapshot.asks().stream().mapToLong(BookSnapshot.Level::quantity).sum();
		assertThat(onBook).isEqualTo(remaining.values().stream().mapToLong(Long::longValue).sum());
		return all;
	}
}
