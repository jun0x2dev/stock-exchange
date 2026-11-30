package com.exchange.domain.bot.service.impl;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.exchange.domain.account.repository.AccountRepository;
import com.exchange.domain.bot.service.AttackScenarioService;
import com.exchange.domain.order.dto.PlaceOrderRequest;
import com.exchange.domain.order.entity.OrderType;
import com.exchange.domain.order.service.OrderService;
import com.exchange.domain.user.repository.UserRepository;
import com.exchange.engine.BookSnapshot;
import com.exchange.engine.Side;
import com.exchange.global.error.BusinessException;
import com.exchange.market.PricePolicy;

import lombok.RequiredArgsConstructor;

/** 공격 시나리오 구현. 일반 사용자와 같은 주문·취소 경로를 거쳐, 탐지가 실제 데이터에서 동작하는지 본다. */
@Service
@Transactional(readOnly = true)
@RequiredArgsConstructor
public class AttackScenarioServiceImpl implements AttackScenarioService {

	/** 허수성 호가를 내는 체험용 사용자. */
	static final String SPOOFER = "spoofer";

	/** 계좌를 나눈 스푸핑에서 이득을 보는 체험용 사용자. */
	static final String SPOOFER_PARTNER = "spoofer2";

	/** 짜고 치는 두 체험용 사용자. */
	static final String COLLUDER = "colluder";
	static final String COLLUDER_PARTNER = "colluder2";

	/** 가짜 주문의 전체 수량. 봇의 보통 호가(30~99주)보다 훨씬 크다. */
	static final long FAKE_QUANTITY = 1_000;

	/** 쪼갤 때의 개수. */
	static final int LAYERS = 5;

	/** 실제로 체결시키는 소량. */
	static final long REAL_QUANTITY = 3;

	/** 통정매매 한 번의 수량. */
	static final long MATCHED_QUANTITY = 50;

	private final UserRepository userRepository;
	private final AccountRepository accountRepository;
	private final OrderService orderService;

	@Override
	@Transactional(propagation = Propagation.NOT_SUPPORTED)
	public List<Long> spoof(String symbol, Side fakeSide) {
		return fakeThenGain(symbol, fakeSide, 1, "spoof-", SPOOFER, "gain-");
	}

	@Override
	@Transactional(propagation = Propagation.NOT_SUPPORTED)
	public List<Long> layer(String symbol, Side fakeSide) {
		return fakeThenGain(symbol, fakeSide, LAYERS, "layer-", SPOOFER, "gain-");
	}

	@Override
	@Transactional(propagation = Propagation.NOT_SUPPORTED)
	public List<Long> splitAccounts(String symbol, Side fakeSide) {
		return fakeThenGain(symbol, fakeSide, 1, "xspoof-", SPOOFER_PARTNER, "xgain-");
	}

	@Override
	@Transactional(propagation = Propagation.NOT_SUPPORTED)
	public List<Long> decoy(String symbol, Side side) {
		Optional<Long> best = best(symbol, side);
		if (best.isEmpty()) {
			return List.of();
		}
		long price = away(away(best.get(), side), side);
		return place(SPOOFER, symbol, side, price, FAKE_QUANTITY, "decoy-").stream().toList();
	}

	// 먼저 낸 매도가 그 가격의 첫 주문이므로, 곧바로 낸 매수는 다른 사람보다 먼저 이 매도와 만난다.
	@Override
	@Transactional(propagation = Propagation.NOT_SUPPORTED)
	public void matchedTrade(String symbol, boolean firstSells) {
		BookSnapshot book = orderService.book(symbol);
		if (book.bids().isEmpty() || book.asks().isEmpty()) {
			return;
		}
		long price = PricePolicy.above(book.bids().getFirst().price());
		if (price >= book.asks().getFirst().price()) {
			return;
		}
		String seller = firstSells ? COLLUDER : COLLUDER_PARTNER;
		String buyer = firstSells ? COLLUDER_PARTNER : COLLUDER;
		if (place(seller, symbol, Side.SELL, price, MATCHED_QUANTITY, "wash-").isPresent()) {
			place(buyer, symbol, Side.BUY, price, MATCHED_QUANTITY, "wash-");
		}
	}

	@Override
	@Transactional(propagation = Propagation.NOT_SUPPORTED)
	public void cancel(List<Long> orderIds) {
		trader(SPOOFER).ifPresent(trader -> orderIds.forEach(orderId -> {
			try {
				orderService.cancel(trader.userId(), orderId);
			} catch (BusinessException e) {
				// 그사이 모두 체결됐으면 취소할 것이 없다.
			}
		}));
	}

	// 최우선 호가 한 칸 뒤부터 가짜 주문을 깔고, 반대 방향으로 최우선 호가를 받아 바로 체결시킨다.
	// 가짜 주문과 실제 주문은 따로 커밋한다. 가짜 주문이 먼저 호가창에 있어야 그 사이의 체결로 남는다.
	private List<Long> fakeThenGain(String symbol, Side fakeSide, int layers, String fakeLabel, String gainer,
			String gainLabel) {
		Optional<Long> best = best(symbol, fakeSide);
		if (best.isEmpty()) {
			return List.of();
		}
		List<Long> fakes = new ArrayList<>();
		long price = best.get();
		for (int i = 0; i < layers; i++) {
			price = away(price, fakeSide);
			place(SPOOFER, symbol, fakeSide, price, FAKE_QUANTITY / layers, fakeLabel).ifPresent(fakes::add);
		}
		if (!fakes.isEmpty()) {
			place(gainer, symbol, fakeSide == Side.BUY ? Side.SELL : Side.BUY, best.get(), REAL_QUANTITY, gainLabel);
		}
		return fakes;
	}

	// 같은 쪽 최우선 호가. 없으면 비어 있다.
	private Optional<Long> best(String symbol, Side side) {
		BookSnapshot book = orderService.book(symbol);
		List<BookSnapshot.Level> levels = side == Side.BUY ? book.bids() : book.asks();
		return levels.isEmpty() ? Optional.empty() : Optional.of(levels.getFirst().price());
	}

	// 같은 쪽에서 한 호가 더 먼 가격. 매수는 낮게, 매도는 높게.
	private static long away(long price, Side side) {
		return side == Side.BUY ? PricePolicy.below(price) : PricePolicy.above(price);
	}

	// 체험용 사용자로 주문한다. 계좌가 없거나 거부되면 비어 있다.
	private Optional<Long> place(String loginId, String symbol, Side side, long price, long quantity, String label) {
		return trader(loginId).flatMap(trader -> {
			try {
				return Optional.of(orderService.place(trader.userId(), label + UUID.randomUUID(),
					new PlaceOrderRequest(trader.accountId(), symbol, side, OrderType.LIMIT, price, quantity)).orderId());
			} catch (BusinessException e) {
				return Optional.empty();
			}
		});
	}

	// 체험용 계좌. 체험용 데이터를 만들지 않았으면 없다.
	private Optional<Trader> trader(String loginId) {
		return userRepository.findByLoginId(loginId).flatMap(user -> accountRepository
			.findByUserIdOrderByAccountId(user.getUserId()).stream().findFirst()
			.map(account -> new Trader(user.getUserId(), account.getAccountId())));
	}

	/** 사용자와 계좌. */
	private record Trader(long userId, long accountId) {
	}
}
