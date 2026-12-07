package com.exchange.domain.totp.dto;

/** 인증 앱에 넣을 비밀값(Base32)과 등록 주소. 이 응답에서만 볼 수 있다. */
public record TotpEnrollment(String secret, String otpauthUri) {
}
