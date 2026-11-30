package com.exchange.domain.fds.entity;

/** 이상거래 탐지 규칙. */
public enum FdsRule {
	/** 허수성 호가: 체결 의사 없이 큰 주문을 냈다가, 반대편에서 거래한 뒤 바로 취소한다. */
	SPOOFING,
	/** 통정매매: 서로 다른 두 계좌가 같은 가격·수량의 반대 주문을 거의 동시에 내 서로 체결한다. */
	MATCHED_TRADE,
	/** 비정상 로그인: 한 IP가 여러 계정을 노리거나, 연속 실패 직후 로그인에 성공한다. */
	LOGIN_ATTACK
}
