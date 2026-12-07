package com.exchange.domain.totp.exception;

import com.exchange.global.error.BusinessException;
import com.exchange.global.error.ErrorCode;

/** 2단계 인증에 실패했을 때 던지는 예외. */
public class TotpException extends BusinessException {

	/** 응답에 쓸 에러 코드로 예외를 만든다. */
	public TotpException(ErrorCode errorCode) {
		super(errorCode);
	}
}
