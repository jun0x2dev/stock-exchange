package com.exchange.domain.totp.service;

import com.exchange.domain.totp.dto.TotpEnrollment;
import com.exchange.domain.totp.dto.TotpStatus;

/** 2단계 인증(TOTP). 고위험 작업 전에 인증 앱의 코드를 확인한다. */
public interface TotpService {

	/** 등록 상태. */
	TotpStatus status(long userId);

	/** 등록을 시작한다. 새 비밀값은 이 응답에서만 보여 준다. 이미 등록을 마쳤으면 거부한다. */
	TotpEnrollment enroll(long userId, String loginId);

	/** 인증 앱의 코드를 처음 맞혀 등록을 마친다. */
	void confirm(long userId, String code);

	/**
	 * 고위험 작업 전에 코드를 확인한다. 등록을 마치지 않았거나, 틀렸거나, 이미 쓴 코드면 예외를 던진다.
	 * 호출한 작업의 트랜잭션 안에서 쓴 코드를 기록하므로, 작업이 롤백되면 그 코드는 다시 쓸 수 있다.
	 */
	void verify(long userId, String code);
}
