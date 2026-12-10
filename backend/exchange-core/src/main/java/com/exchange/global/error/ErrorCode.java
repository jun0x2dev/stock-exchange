package com.exchange.global.error;

import org.springframework.http.HttpStatus;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

/** API 에러 코드와 HTTP 상태, 사용자 메시지를 관리한다. */
@Getter
@RequiredArgsConstructor
public enum ErrorCode {

	INVALID_REQUEST(HttpStatus.BAD_REQUEST, "요청 값이 올바르지 않습니다."),
	// 계정 존재 여부와 잠금 여부를 구분해 알려 주지 않는다.
	LOGIN_FAILED(HttpStatus.UNAUTHORIZED, "아이디 또는 비밀번호가 맞지 않거나 잠긴 계정입니다."),
	UNAUTHORIZED(HttpStatus.UNAUTHORIZED, "로그인이 필요합니다."),
	LOGIN_RATE_LIMITED(HttpStatus.TOO_MANY_REQUESTS, "이 네트워크에서 로그인 실패가 너무 많습니다. 10분 뒤 다시 시도하세요."),
	ORDER_RATE_LIMITED(HttpStatus.TOO_MANY_REQUESTS, "주문 요청이 너무 잦습니다. 잠시 뒤 다시 시도하세요."),
	FORBIDDEN(HttpStatus.FORBIDDEN, "접근 권한이 없습니다."),
	NOT_FOUND(HttpStatus.NOT_FOUND, "요청한 주소를 찾을 수 없습니다."),
	METHOD_NOT_ALLOWED(HttpStatus.METHOD_NOT_ALLOWED, "지원하지 않는 요청 방식입니다."),
	INTERNAL_ERROR(HttpStatus.INTERNAL_SERVER_ERROR, "요청을 처리하지 못했습니다. 잠시 후 다시 시도하세요."),

	TOTP_REQUIRED(HttpStatus.FORBIDDEN, "인증 앱의 6자리 코드가 필요한 작업입니다."),
	TOTP_NOT_ENROLLED(HttpStatus.FORBIDDEN, "2단계 인증을 먼저 등록하세요."),
	TOTP_NOT_ENROLLING(HttpStatus.CONFLICT, "등록 중인 2단계 인증이 없습니다. 등록을 다시 시작하세요."),
	TOTP_ALREADY_ENROLLED(HttpStatus.CONFLICT, "이미 2단계 인증을 등록했습니다."),
	TOTP_INVALID(HttpStatus.FORBIDDEN, "인증 코드가 맞지 않습니다."),
	TOTP_REUSED(HttpStatus.FORBIDDEN, "이미 쓴 인증 코드입니다. 다음 코드가 나오면 다시 시도하세요."),
	TOTP_LOCKED(HttpStatus.FORBIDDEN, "인증 코드를 여러 번 틀려 잠시 막았습니다. 15분 뒤 다시 시도하세요."),
	API_SIGNATURE_INVALID(HttpStatus.UNAUTHORIZED, "API 키나 서명이 올바르지 않습니다."),
	API_REQUEST_EXPIRED(HttpStatus.UNAUTHORIZED, "서명 시각이 허용 범위를 벗어났습니다. 서버 시각과 맞춰 다시 서명하세요."),
	API_REQUEST_REPLAYED(HttpStatus.UNAUTHORIZED, "이미 쓴 nonce입니다. 요청마다 새 nonce로 서명하세요."),
	API_KEY_NOT_ALLOWED(HttpStatus.FORBIDDEN, "API 키로는 쓸 수 없는 기능입니다."),
	API_KEY_LIMIT(HttpStatus.CONFLICT, "API 키는 5개까지 만들 수 있습니다. 쓰지 않는 키를 폐기하세요."),
	API_KEY_NOT_FOUND(HttpStatus.NOT_FOUND, "API 키를 찾을 수 없습니다."),

	ACCOUNT_NOT_FOUND(HttpStatus.NOT_FOUND, "계좌를 찾을 수 없습니다."),
	INSUFFICIENT_CASH(HttpStatus.UNPROCESSABLE_CONTENT, "주문 가능 금액이 부족합니다."),
	INSUFFICIENT_QUANTITY(HttpStatus.UNPROCESSABLE_CONTENT, "팔 수 있는 수량이 부족합니다."),
	IDEMPOTENCY_KEY_CONFLICT(HttpStatus.CONFLICT, "이미 다른 요청에 사용한 멱등키입니다."),

	STOCK_NOT_FOUND(HttpStatus.NOT_FOUND, "종목을 찾을 수 없습니다."),
	STOCK_HALTED(HttpStatus.UNPROCESSABLE_CONTENT, "거래가 정지된 종목입니다."),
	INVALID_TICK_SIZE(HttpStatus.UNPROCESSABLE_CONTENT, "호가 단위에 맞지 않는 가격입니다."),
	PRICE_OUT_OF_RANGE(HttpStatus.UNPROCESSABLE_CONTENT, "상한가와 하한가 사이의 가격을 입력하세요."),

	ORDER_NOT_FOUND(HttpStatus.NOT_FOUND, "주문을 찾을 수 없습니다."),
	ORDER_NOT_CANCELABLE(HttpStatus.CONFLICT, "이미 체결되었거나 취소된 주문입니다."),
	ORDER_NOT_AMENDABLE(HttpStatus.CONFLICT, "정정할 수 없는 주문입니다. 이미 체결·취소됐거나 취소를 요청한 주문, 시장가 주문은 정정할 수 없습니다."),
	AMEND_IN_PROGRESS(HttpStatus.CONFLICT, "처리 중인 정정이 있습니다. 결과를 확인한 뒤 다시 시도하세요."),
	AMEND_NOT_ALLOWED(HttpStatus.UNPROCESSABLE_CONTENT, "가격을 바꾸거나 남은 수량을 줄일 때만 정정할 수 있습니다. 수량을 늘리려면 새로 주문하세요."),

	DEPOSIT_NOT_FOUND(HttpStatus.NOT_FOUND, "입금·입고 기록을 찾을 수 없습니다."),
	ADJUSTMENT_NOT_FOUND(HttpStatus.NOT_FOUND, "정정 요청을 찾을 수 없습니다."),
	ADJUSTMENT_ALREADY_REQUESTED(HttpStatus.CONFLICT, "이미 정정을 요청했거나 정정한 전표입니다."),
	ADJUSTMENT_ALREADY_DECIDED(HttpStatus.CONFLICT, "이미 승인하거나 거절한 요청입니다."),
	ADJUSTMENT_SELF_DECISION(HttpStatus.FORBIDDEN, "본인이 요청한 정정은 승인하거나 거절할 수 없습니다."),
	RECONCILIATION_NOT_FOUND(HttpStatus.NOT_FOUND, "대사 기록을 찾을 수 없습니다."),
	RECONCILIATION_RUNNING(HttpStatus.CONFLICT, "다른 대사가 진행 중입니다. 잠시 후 다시 시도하세요."),
	ADJUSTMENT_NOT_REVERSIBLE(HttpStatus.UNPROCESSABLE_CONTENT, "이미 썼거나 주문에 묶여 되돌릴 잔고가 부족합니다.");

	private final HttpStatus status;
	private final String message;
}
