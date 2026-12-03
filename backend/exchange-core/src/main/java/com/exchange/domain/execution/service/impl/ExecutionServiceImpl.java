package com.exchange.domain.execution.service.impl;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.exchange.domain.account.entity.Account;
import com.exchange.domain.account.entity.Position;
import com.exchange.domain.account.entity.AccountType;
import com.exchange.domain.account.repository.AccountRepository;
import com.exchange.domain.account.repository.PositionRepository;
import com.exchange.domain.account.service.AccountAccess;
import com.exchange.domain.execution.dto.ExecutionResponse;
import com.exchange.domain.execution.dto.TradeResponse;
import com.exchange.domain.execution.entity.Execution;
import com.exchange.domain.execution.exception.EngineMismatchException;
import com.exchange.domain.execution.repository.ExecutionRepository;
import com.exchange.domain.execution.service.ExecutionService;
import com.exchange.domain.execution.service.Settled;
import com.exchange.domain.ledger.entity.LedgerRef;
import com.exchange.domain.ledger.entity.LedgerType;
import com.exchange.domain.ledger.entity.RefType;
import com.exchange.domain.ledger.service.LedgerService;
import com.exchange.domain.order.entity.AmendStatus;
import com.exchange.domain.order.entity.Order;
import com.exchange.domain.order.entity.OrderAmend;
import com.exchange.domain.order.entity.OrderStatus;
import com.exchange.domain.order.repository.OrderAmendRepository;
import com.exchange.domain.order.repository.OrderRepository;
import com.exchange.domain.stock.exception.StockException;
import com.exchange.domain.stock.repository.StockRepository;
import com.exchange.engine.EngineEvent;
import com.exchange.engine.EngineResult;
import com.exchange.engine.Side;
import com.exchange.global.error.ErrorCode;
import com.exchange.global.response.CursorPage;

import com.exchange.global.util.Rates;
import lombok.RequiredArgsConstructor;

/** 체결 반영. 잠금 순서를 계좌(ID 순) → 보유 종목 → 주문으로 고정해 데드락을 막는다. */
@Service
@Transactional(readOnly = true)
@RequiredArgsConstructor
public class ExecutionServiceImpl implements ExecutionService {

	private static final int RECENT_TRADES = 100;

	private final ExecutionRepository executionRepository;
	private final OrderRepository orderRepository;
	private final AccountRepository accountRepository;
	private final PositionRepository positionRepository;
	private final StockRepository stockRepository;
	private final LedgerService ledgerService;
	private final AccountAccess accountAccess;
	private final ApplicationEventPublisher eventPublisher;
	private final OrderAmendRepository amendRepository;

	@Override
	@Transactional
	public void settle(String symbol, List<EngineResult> results) {
		long applied = stockRepository.findLastEventSeq(symbol)
			.orElseThrow(() -> new StockException(ErrorCode.STOCK_NOT_FOUND));
		List<EngineEvent> events = new ArrayList<>();
		long expected = applied;
		for (EngineResult result : results) {
			if (result.events().getFirst().seq() <= applied) {
				verifyApplied(symbol, result);
				continue;
			}
			for (EngineEvent event : result.toEngineEvents()) {
				// 순번이 비면 결과를 잃은 것이다. 건너뛰면 잔고가 틀어진다.
				if (event.seq() != ++expected) {
					throw new EngineMismatchException("이벤트 순번 누락: symbol=" + symbol + ", seq=" + event.seq());
				}
				events.add(event);
			}
		}
		if (events.isEmpty()) {
			return;
		}
		Locked locked = lock(symbol, events);
		// 세율은 체결일(DB 시계, 한국 시간)에 시행 중인 것을 쓴다. 없으면 반영하지 않고 종목을 멈추게 한다.
		StockRepository.TaxRate taxRate = stockRepository.findTaxRate(symbol)
			.orElseThrow(() -> new IllegalStateException("시행 중인 세율이 없음: symbol=" + symbol));
		Charges charges = new Charges(taxRate, accountRepository.findSystemId(AccountType.FEE),
			accountRepository.findSystemId(AccountType.TAX));
		events.forEach(event -> apply(symbol, event, locked, charges));
		// 같은 순번을 다른 스레드가 먼저 반영했다면 전체를 되돌린다.
		if (stockRepository.advanceEventSeq(symbol, applied, expected) != 1) {
			throw new IllegalStateException("이벤트가 동시에 반영됨: symbol=" + symbol);
		}
		eventPublisher.publishEvent(new Settled(symbol,
			locked.accounts().values().stream().map(Account::getUserId).collect(Collectors.toSet())));
	}

	@Override
	public List<TradeResponse> recentTrades(String symbol) {
		return executionRepository.findBySymbolOrderByEventSeqDesc(symbol, Limit.of(RECENT_TRADES)).stream()
			.map(TradeResponse::from).toList();
	}

	@Override
	public CursorPage<ExecutionResponse> findMine(long userId, long accountId, Long cursor, int size) {
		accountAccess.requireOwned(userId, accountId);
		List<ExecutionResponse> rows = executionRepository
			.findByAccount(accountId, cursor == null ? Long.MAX_VALUE : cursor, size + 1)
			.stream().map(ExecutionResponse::from).toList();
		return CursorPage.of(rows, size, ExecutionResponse::executionId);
	}

	// 중복이라면 같은 주문이 같은 순번으로 반영돼 있어야 한다. 아니라면 Kafka 기록이 바뀐 것이다.
	private void verifyApplied(String symbol, EngineResult result) {
		EngineEvent first = result.toEngineEvents().getFirst();
		boolean same = switch (first) {
			case EngineEvent.Accepted e -> orderRepository.existsByOrderIdAndEngineSeq(e.orderId(), e.seq());
			case EngineEvent.Canceled e -> orderRepository.existsByOrderIdAndStatus(e.orderId(), OrderStatus.CANCELED);
			case EngineEvent.Traded e -> false;
			case EngineEvent.Amended e -> amendRepository.existsByOrderIdAndEventSeq(e.orderId(), e.seq());
			case EngineEvent.AmendRejected e -> amendRepository.existsByOrderIdAndEventSeq(e.orderId(), e.seq());
		};
		if (!same) {
			throw new EngineMismatchException("반영한 순번과 다른 결과: symbol=" + symbol + ", seq=" + first.seq());
		}
	}

	// 관련된 행을 정해진 순서로 잠그고 읽는다.
	private Locked lock(String symbol, List<EngineEvent> events) {
		Set<Long> orderIds = events.stream().flatMap(ExecutionServiceImpl::orderIds).collect(Collectors.toSet());
		// 처음 사는 종목의 행을 만드는 INSERT는 행을 새로 만들 뿐이라 잠금 순서에 영향을 주지 않는다.
		List<Long> accountIds = orderRepository.findAccountIds(orderIds);
		Map<Long, Account> accounts = accountRepository.lockAll(accountIds).stream()
			.collect(Collectors.toMap(Account::getAccountId, Function.identity()));
		accountIds.stream().sorted().forEach(id -> positionRepository.insertIfAbsent(id, symbol));
		Map<Long, Position> positions = positionRepository.lockAll(symbol, accountIds).stream()
			.collect(Collectors.toMap(p -> p.getId().accountId(), Function.identity()));
		Map<Long, Order> orders = orderRepository.lockAll(orderIds).stream()
			.collect(Collectors.toMap(Order::getOrderId, Function.identity()));
		return new Locked(accounts, positions, orders);
	}

	// 이벤트 종류에 맞게 주문, 잔고, 보유 종목, 원장을 바꾼다.
	private void apply(String symbol, EngineEvent event, Locked locked, Charges charges) {
		switch (event) {
			case EngineEvent.Accepted accepted -> locked.order(accepted.orderId()).accept(accepted.seq());
			case EngineEvent.Traded traded -> trade(symbol, traded, locked, charges);
			case EngineEvent.Canceled canceled -> cancel(symbol, locked.order(canceled.orderId()), locked);
			case EngineEvent.Amended amended -> amend(symbol, amended, locked);
			case EngineEvent.AmendRejected rejected -> rejectAmend(rejected, locked);
		}
	}

	// 체결 한 건을 복식부기로 반영한다. 수수료와 세금은 원 미만을 버리고(프로젝트 정책) FEE·TAX 계정으로 보낸다.
	private void trade(String symbol, EngineEvent.Traded event, Locked locked, Charges charges) {
		Order buy = locked.order(event.buyOrderId());
		Order sell = locked.order(event.sellOrderId());
		long quantity = event.quantity();
		long amount = Math.multiplyExact(event.price(), quantity);
		Execution.Costs costs = new Execution.Costs(Rates.floor(amount, buy.getFeeRate()),
			Rates.floor(amount, sell.getFeeRate()), Rates.floor(amount, charges.taxRate().getTransactionRate()),
			Rates.floor(amount, charges.taxRate().getRuralRate()));
		Execution execution = executionRepository.save(Execution.of(symbol, event, costs));

		// 예약금은 남은 수량의 대금과 수수료다. 체결가가 지정가 이하이고 버림은 나눠 할수록 크지 않으므로
		// 풀리는 예약금은 항상 이번 대금과 수수료보다 크거나 같다. 차액은 주문 가능 금액으로 돌아온다.
		long released = buy.fill(quantity);
		sell.fill(quantity);
		long paid = Math.addExact(amount, costs.buyFee());
		long received = Math.subtractExact(Math.subtractExact(amount, costs.sellFee()), costs.tax());
		locked.account(buy).payForBuy(paid, released);
		locked.account(sell).receive(received);
		// 매수 수수료는 매입 원가에 넣고, 매도 수수료와 세금은 실현손익에서 뺀다(프로젝트 정책).
		locked.position(buy).buy(quantity, paid);
		locked.position(sell).sell(quantity, received);

		LedgerRef ref = ledgerService.open(LedgerType.BUY, RefType.EXECUTION, execution.getExecutionId());
		ledgerService.cash(ref, buy.getAccountId(), -amount, -released);
		ledgerService.cash(ref.as(LedgerType.SELL), sell.getAccountId(), amount, 0);
		long fees = Math.addExact(costs.buyFee(), costs.sellFee());
		if (costs.buyFee() > 0) {
			ledgerService.cash(ref.as(LedgerType.FEE), buy.getAccountId(), -costs.buyFee(), 0);
		}
		if (costs.sellFee() > 0) {
			ledgerService.cash(ref.as(LedgerType.FEE), sell.getAccountId(), -costs.sellFee(), 0);
		}
		if (fees > 0) {
			ledgerService.cash(ref.as(LedgerType.FEE), charges.feeAccountId(), fees, 0);
		}
		if (costs.tax() > 0) {
			ledgerService.cash(ref.as(LedgerType.TAX), sell.getAccountId(), -costs.tax(), 0);
			ledgerService.cash(ref.as(LedgerType.TAX), charges.taxAccountId(), costs.tax(), 0);
		}
		ledgerService.stock(ref, buy.getAccountId(), symbol, quantity, 0);
		ledgerService.stock(ref.as(LedgerType.SELL), sell.getAccountId(), symbol, -quantity, -quantity);
	}

	// 남은 수량의 예약을 풀고 취소한다.
	private void cancel(String symbol, Order order, Locked locked) {
		long remaining = order.remaining();
		long released = order.cancel();
		LedgerRef ref = ledgerService.open(LedgerType.RELEASE, RefType.ORDER, order.getOrderId());
		if (order.getSide() == Side.BUY) {
			locked.account(order).release(released);
			ledgerService.cash(ref, order.getAccountId(), 0, -released);
			return;
		}
		locked.position(order).release(remaining);
		ledgerService.stock(ref, order.getAccountId(), symbol, 0, -remaining);
	}

	// 정정을 반영한다. 매수면 새 가격으로 다시 계산한 예약금과, 미리 잡아 둔 예약금의 차이를 푼다.
	private void amend(String symbol, EngineEvent.Amended event, Locked locked) {
		Order order = locked.order(event.orderId());
		OrderAmend amend = pendingAmend(order.getOrderId());
		long removed = order.remaining() - event.remaining();
		long shrunk = order.amend(event.price(), event.remaining());
		LedgerRef ref = ledgerService.open(LedgerType.RELEASE, RefType.AMEND, amend.getAmendId());
		if (order.getSide() == Side.BUY) {
			// 미리 잡은 예약금은 남은 수량이 그사이 줄었어도 새 가격과 옛 가격의 차이보다 작지 않다.
			long released = Math.addExact(amend.getReservedExtra(), shrunk);
			if (released < 0) {
				throw new IllegalStateException("정정 예약금 부족: amendId=" + amend.getAmendId());
			}
			if (released > 0) {
				locked.account(order).release(released);
				ledgerService.cash(ref, order.getAccountId(), 0, -released);
			}
		} else if (removed > 0) {
			locked.position(order).release(removed);
			ledgerService.stock(ref, order.getAccountId(), symbol, 0, -removed);
		}
		finish(amend, AmendStatus.APPLIED, event.seq());
	}

	// 주문이 이미 끝나 정정하지 못했다. 미리 잡아 둔 예약금을 푼다.
	private void rejectAmend(EngineEvent.AmendRejected event, Locked locked) {
		Order order = locked.order(event.orderId());
		OrderAmend amend = pendingAmend(order.getOrderId());
		if (amend.getReservedExtra() > 0) {
			locked.account(order).release(amend.getReservedExtra());
			ledgerService.cash(ledgerService.open(LedgerType.RELEASE, RefType.AMEND, amend.getAmendId()),
				order.getAccountId(), 0, -amend.getReservedExtra());
		}
		finish(amend, AmendStatus.REJECTED, event.seq());
	}

	// 진행 중인 정정. 엔진이 정정을 처리했는데 없다면 DB와 엔진이 어긋난 것이다.
	private OrderAmend pendingAmend(long orderId) {
		return amendRepository.findByOrderIdAndStatus(orderId, AmendStatus.REQUESTED)
			.orElseThrow(() -> new EngineMismatchException("진행 중인 정정이 없음: orderId=" + orderId));
	}

	// 정정 요청을 끝낸다.
	private void finish(OrderAmend amend, AmendStatus status, long seq) {
		if (amendRepository.decide(amend.getAmendId(), status.name(), seq) != 1) {
			throw new IllegalStateException("정정이 동시에 처리됨: amendId=" + amend.getAmendId());
		}
	}

	// 이벤트와 관련된 주문 ID.
	private static Stream<Long> orderIds(EngineEvent event) {
		return switch (event) {
			case EngineEvent.Accepted e -> Stream.of(e.orderId());
			case EngineEvent.Traded e -> Stream.of(e.buyOrderId(), e.sellOrderId());
			case EngineEvent.Canceled e -> Stream.of(e.orderId());
			case EngineEvent.Amended e -> Stream.of(e.orderId());
			case EngineEvent.AmendRejected e -> Stream.of(e.orderId());
		};
	}

	/** 체결마다 쓰는 세율과 수수료·세금을 받는 계정. */
	private record Charges(StockRepository.TaxRate taxRate, long feeAccountId, long taxAccountId) {
	}

	/** 한 트랜잭션에서 잠근 행들. */
	private record Locked(Map<Long, Account> accounts, Map<Long, Position> positions, Map<Long, Order> orders) {

		// 잠근 주문을 찾는다.
		Order order(long orderId) {
			return orders.get(orderId);
		}

		// 주문의 계좌를 찾는다.
		Account account(Order order) {
			return accounts.get(order.getAccountId());
		}

		// 주문의 보유 종목을 찾는다.
		Position position(Order order) {
			return positions.get(order.getAccountId());
		}
	}
}
