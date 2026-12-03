package com.exchange.domain.order.service.impl;

import java.math.BigDecimal;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.exchange.domain.account.repository.AccountRepository;
import com.exchange.domain.account.repository.PositionRepository;
import com.exchange.domain.account.service.AccountAccess;
import com.exchange.domain.audit.service.AuditService;
import com.exchange.domain.ledger.entity.LedgerRef;
import com.exchange.domain.ledger.entity.LedgerType;
import com.exchange.domain.ledger.entity.RefType;
import com.exchange.domain.ledger.service.LedgerService;
import com.exchange.domain.order.dto.AmendOrderRequest;
import com.exchange.domain.order.dto.AmendResponse;
import com.exchange.domain.order.dto.OrderResponse;
import com.exchange.domain.order.dto.PlaceOrderRequest;
import com.exchange.domain.order.entity.Order;
import com.exchange.domain.order.entity.OrderAmend;
import com.exchange.domain.order.entity.OrderStatus;
import com.exchange.domain.order.entity.OrderType;
import com.exchange.domain.order.exception.OrderException;
import com.exchange.domain.order.repository.OrderAmendRepository;
import com.exchange.domain.order.repository.OrderRepository;
import com.exchange.domain.order.service.OrderService;
import com.exchange.domain.outbox.service.OutboxService;
import com.exchange.domain.stock.entity.Stock;
import com.exchange.domain.stock.service.StockService;
import com.exchange.engine.BookSnapshot;
import com.exchange.engine.EngineCommand;
import com.exchange.engine.Side;
import com.exchange.global.error.ErrorCode;
import com.exchange.global.response.CursorPage;
import com.exchange.market.PricePolicy;

import lombok.extern.slf4j.Slf4j;

/** 주문 서비스 구현. 주문 저장, 예약, 원장 기록, 엔진에 보낼 명령 저장을 한 트랜잭션에서 한다. */
@Slf4j
@Service
@Transactional(readOnly = true)
public class OrderServiceImpl implements OrderService {

	private static final int BOOK_DEPTH = 10;

	private final OrderRepository orderRepository;
	private final AccountRepository accountRepository;
	private final PositionRepository positionRepository;
	private final AccountAccess accountAccess;
	private final StockService stockService;
	private final LedgerService ledgerService;
	private final AuditService auditService;
	private final OutboxService outboxService;
	private final OrderAmendRepository amendRepository;

	/** 수수료율(프로젝트 정책). 주문마다 저장해, 바뀌어도 이미 낸 주문에는 주문할 때의 비율을 쓴다. */
	private final BigDecimal feeRate;

	/** 저장소와 협력 서비스, 수수료율을 받는다. */
	public OrderServiceImpl(OrderRepository orderRepository, AccountRepository accountRepository,
			PositionRepository positionRepository, AccountAccess accountAccess, StockService stockService,
			LedgerService ledgerService, AuditService auditService, OutboxService outboxService,
			OrderAmendRepository amendRepository,
			@Value("${exchange.fee.rate}") BigDecimal feeRate) {
		this.orderRepository = orderRepository;
		this.accountRepository = accountRepository;
		this.positionRepository = positionRepository;
		this.accountAccess = accountAccess;
		this.stockService = stockService;
		this.ledgerService = ledgerService;
		this.auditService = auditService;
		this.outboxService = outboxService;
		this.amendRepository = amendRepository;
		this.feeRate = feeRate;
	}

	@Override
	@Transactional
	public OrderResponse place(long userId, String idempotencyKey, PlaceOrderRequest request) {
		long accountId = request.accountId();
		accountAccess.requireOwned(userId, accountId);

		// 재시도는 그 사이 종목이 정지되는 등 조건이 바뀌었더라도 처음 결과를 돌려준다.
		Optional<Order> existing = orderRepository.findByAccountIdAndIdempotencyKey(accountId, idempotencyKey);
		if (existing.isPresent()) {
			return replay(existing.get(), request);
		}
		Stock stock = stockService.get(request.symbol());
		// 시장가는 보호 가격(매수 상한가, 매도 하한가)까지 체결하므로 그 가격으로 저장하고 예약한다(프로젝트 정책).
		long price = request.orderType() == OrderType.MARKET
			? (request.side() == Side.BUY ? PricePolicy.upperLimit(stock.getBasePrice())
				: PricePolicy.lowerLimit(stock.getBasePrice()))
			: request.price();
		stock.validateOrder(price);

		long reserved = request.side() == Side.BUY ? Order.reserveAmount(price, request.quantity(), feeRate) : 0;
		Long orderId = orderRepository.insertIfAbsent(accountId, request.symbol(), request.side().name(),
			request.orderType().name(), price, request.quantity(), reserved, feeRate, idempotencyKey, request.hash())
			.orElse(null);
		if (orderId == null) {
			// 같은 키의 동시 요청이 먼저 커밋됐다.
			return replay(orderRepository.findByAccountIdAndIdempotencyKey(accountId, idempotencyKey)
				.orElseThrow(() -> new OrderException(ErrorCode.ORDER_NOT_FOUND)), request);
		}
		reserve(orderId, request, reserved);
		auditService.recordSuccess("PLACE_ORDER", "order=" + orderId);
		outboxService.append(EngineCommand.Type.PLACE, request.symbol(), orderId);
		log.info("주문 접수: orderId={}, accountId={}, symbol={}", orderId, accountId, request.symbol());
		return OrderResponse.from(orderRepository.findById(orderId)
			.orElseThrow(() -> new OrderException(ErrorCode.ORDER_NOT_FOUND)));
	}

	@Override
	@Transactional
	public OrderResponse cancel(long userId, long orderId) {
		Order order = owned(userId, orderId);
		boolean requested = orderRepository.requestCancel(orderId) == 1;
		// 체결과 겹쳤을 수 있으므로 갱신 이후의 값을 다시 읽는다.
		order = owned(userId, orderId);
		if (!requested && !order.getStatus().isActive()) {
			throw new OrderException(ErrorCode.ORDER_NOT_CANCELABLE);
		}
		if (requested) {
			auditService.recordSuccess("CANCEL_ORDER", "order=" + orderId);
			outboxService.append(EngineCommand.Type.CANCEL, order.getSymbol(), orderId);
			log.info("취소 요청: orderId={}", orderId);
		}
		return OrderResponse.from(order);
	}

	@Override
	@Transactional
	public AmendResponse amend(long userId, long orderId, String idempotencyKey, AmendOrderRequest request) {
		Order order = owned(userId, orderId);
		Optional<OrderAmend> existing = amendRepository.findByKey(orderId, idempotencyKey);
		if (existing.isPresent()) {
			return replay(existing.get(), request);
		}
		if (order.getOrderType() != OrderType.LIMIT || !order.getStatus().isActive()
				|| order.getCancelRequestedAt() != null) {
			throw new OrderException(ErrorCode.ORDER_NOT_AMENDABLE);
		}
		long price = request.price();
		long remaining = request.remaining();
		if (remaining > order.remaining() || (price == order.getPrice() && remaining == order.remaining())) {
			throw new OrderException(ErrorCode.AMEND_NOT_ALLOWED);
		}
		stockService.get(order.getSymbol()).validateOrder(price);

		// 매수 가격을 올리면 늘어나는 예약금을 먼저 잡는다. 남은 수량이 그사이 체결로 줄어도 필요한 차액은 늘지 않는다.
		long extra = order.getSide() == Side.BUY ? Math.max(0, Math.subtractExact(
			Order.reserveAmount(price, remaining, order.getFeeRate()),
			Order.reserveAmount(order.getPrice(), remaining, order.getFeeRate()))) : 0;
		Long amendId = amendRepository.insertIfAbsent(orderId, price, remaining, extra, idempotencyKey, request.hash())
			.orElse(null);
		if (amendId == null) {
			// 같은 키의 동시 요청이 먼저 커밋됐거나, 처리 중인 다른 정정이 있다.
			return amendRepository.findByKey(orderId, idempotencyKey).map(amend -> replay(amend, request))
				.orElseThrow(() -> new OrderException(ErrorCode.AMEND_IN_PROGRESS));
		}
		if (extra > 0) {
			if (accountRepository.reserve(order.getAccountId(), extra) != 1) {
				throw new OrderException(ErrorCode.INSUFFICIENT_CASH);
			}
			ledgerService.cash(ledgerService.open(LedgerType.RESERVE, RefType.AMEND, amendId), order.getAccountId(), 0,
				extra);
		}
		auditService.recordSuccess("AMEND_ORDER", "order=" + orderId + " amend=" + amendId);
		outboxService.appendAmend(order.getSymbol(), orderId, amendId);
		log.info("정정 요청: orderId={}, amendId={}", orderId, amendId);
		return AmendResponse.from(amendRepository.findByAmendId(amendId)
			.orElseThrow(() -> new OrderException(ErrorCode.ORDER_NOT_FOUND)));
	}

	@Override
	public OrderResponse get(long userId, long orderId) {
		return OrderResponse.from(owned(userId, orderId));
	}

	@Override
	public BookSnapshot book(String symbol) {
		Stock stock = stockService.get(symbol);
		// ponytail: 조회할 때마다 합산한다. 조회가 많아지면 결과를 반영할 때 만든 스냅샷을 쓴다.
		return new BookSnapshot(symbol, stock.getLastEventSeq(), levels(orderRepository.findBids(symbol, BOOK_DEPTH)),
			levels(orderRepository.findAsks(symbol, BOOK_DEPTH)));
	}

	@Override
	public CursorPage<OrderResponse> find(long userId, long accountId, boolean activeOnly, Long cursor, int size) {
		accountAccess.requireOwned(userId, accountId);
		Set<OrderStatus> statuses = activeOnly ? OrderStatus.ACTIVE : EnumSet.allOf(OrderStatus.class);
		List<OrderResponse> rows = orderRepository
			.findByAccountIdAndStatusInAndOrderIdLessThanOrderByOrderIdDesc(accountId, statuses,
				cursor == null ? Long.MAX_VALUE : cursor, Limit.of(size + 1))
			.stream().map(OrderResponse::from).toList();
		return CursorPage.of(rows, size, OrderResponse::orderId);
	}

	// 조회 결과를 호가창 줄로 바꾼다.
	private static List<BookSnapshot.Level> levels(List<OrderRepository.PriceLevel> rows) {
		return rows.stream().map(r -> new BookSnapshot.Level(r.getPrice(), r.getQuantity())).toList();
	}

	// 매수는 금액을, 매도는 수량을 예약하고 원장에 남긴다.
	private void reserve(long orderId, PlaceOrderRequest request, long amount) {
		long accountId = request.accountId();
		LedgerRef ref = ledgerService.open(LedgerType.RESERVE, RefType.ORDER, orderId);
		if (request.side() == Side.BUY) {
			if (accountRepository.reserve(accountId, amount) != 1) {
				throw new OrderException(ErrorCode.INSUFFICIENT_CASH);
			}
			ledgerService.cash(ref, accountId, 0, amount);
			return;
		}
		if (positionRepository.reserve(accountId, request.symbol(), request.quantity()) != 1) {
			throw new OrderException(ErrorCode.INSUFFICIENT_QUANTITY);
		}
		ledgerService.stock(ref, accountId, request.symbol(), 0, request.quantity());
	}

	// 같은 멱등키의 이전 주문을 돌려준다. 본문이 다르면 거부한다.
	private OrderResponse replay(Order order, PlaceOrderRequest request) {
		if (!order.getRequestHash().equals(request.hash())) {
			throw new OrderException(ErrorCode.IDEMPOTENCY_KEY_CONFLICT);
		}
		return OrderResponse.from(order);
	}

	// 같은 멱등키의 이전 정정을 돌려준다. 본문이 다르면 거부한다.
	private AmendResponse replay(OrderAmend amend, AmendOrderRequest request) {
		if (!amend.getRequestHash().equals(request.hash())) {
			throw new OrderException(ErrorCode.IDEMPOTENCY_KEY_CONFLICT);
		}
		return AmendResponse.from(amend);
	}

	// 다른 사용자의 주문이면 존재 여부를 숨긴다.
	private Order owned(long userId, long orderId) {
		return orderRepository.findOwned(orderId, userId)
			.orElseThrow(() -> new OrderException(ErrorCode.ORDER_NOT_FOUND));
	}
}
