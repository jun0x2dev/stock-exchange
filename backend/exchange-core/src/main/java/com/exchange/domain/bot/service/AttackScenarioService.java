package com.exchange.domain.bot.service;

import java.util.List;

import com.exchange.engine.Side;

/**
 * 이상거래 탐지 실험용 공격 시나리오. 정답을 알 수 있도록 멱등키 앞에 표시를 붙인다.
 *
 * <p>가짜 주문: {@code spoof-}(한 개), {@code layer-}(여러 개로 쪼갬), {@code xspoof-}(이득은 다른 계좌가 봄).
 * 이득을 보는 실제 주문: {@code gain-}, {@code xgain-}. 미끼: {@code decoy-}. 통정매매: {@code wash-}.
 */
public interface AttackScenarioService {

	/** 가짜 큰 주문 하나를 낸 뒤 반대편에서 소량을 실제로 체결시키고, 가짜 주문 번호를 반환한다. 호가가 없으면 비어 있다. */
	List<Long> spoof(String symbol, Side fakeSide);

	/** 가짜 주문을 여러 호가에 나눠 낸 뒤 반대편에서 소량을 체결시키고, 가짜 주문 번호들을 반환한다. */
	List<Long> layer(String symbol, Side fakeSide);

	/** 가짜 주문은 한 계좌가, 반대편 체결은 다른 계좌가 하고, 가짜 주문 번호를 반환한다. */
	List<Long> splitAccounts(String symbol, Side fakeSide);

	/** 체결되지 않을 가격에 큰 주문만 내고 번호를 반환한다. 반대편 거래는 하지 않는다. */
	List<Long> decoy(String symbol, Side side);

	/** 짜고 치는 두 계좌가 호가 사이의 같은 가격·수량으로 서로 사고판다. 호가 사이에 빈 가격이 없으면 하지 않는다. */
	void matchedTrade(String symbol, boolean firstSells);

	/** 공격자의 가짜 주문을 취소한다. 그사이 모두 체결된 주문은 건너뛴다. */
	void cancel(List<Long> orderIds);
}
