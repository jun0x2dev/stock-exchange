package com.exchange.domain.apikey.exception;

import com.exchange.global.error.BusinessException;
import com.exchange.global.error.ErrorCode;

/** API 키 발급·인증 중 규칙을 어겼을 때 던지는 예외. */
public class ApiKeyException extends BusinessException {

	/** 응답에 쓸 에러 코드로 예외를 만든다. */
	public ApiKeyException(ErrorCode errorCode) {
		super(errorCode);
	}
}
