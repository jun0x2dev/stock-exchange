package com.exchange.engine;

/**
 * 엔진에 보내는 명령. 명령 ID로 중복을 구분한다. 취소는 주문 ID만 쓴다.
 *
 * <p>정정은 새 가격과 새 잔량을 담는다. {@code immediate}가 참이면 시장가처럼 바로 체결되지 않은 잔량을 남기지 않고
 * 취소한다. 엔진은 명령 기록을 처음부터 다시 읽는데 이 필드가 없던 때의 명령도 있으므로, 값이 없으면(null) 지정가다.
 */
public record EngineCommand(long commandId, Type type, String symbol, long orderId, long accountId, Side side,
		long price, long quantity, Boolean immediate) {

	/** 남은 수량을 바로 취소하는 주문인지. 값이 없던 예전 명령은 지정가다. */
	public boolean immediateOrCancel() {
		return Boolean.TRUE.equals(immediate);
	}

	/** 명령의 종류. */
	public enum Type {
		PLACE, CANCEL, AMEND
	}
}
