package com.exchange.domain.apikey.dto;

/** 새로 발급한 API 키. 비밀키는 이 응답에서만 볼 수 있다. */
public record IssuedApiKey(String keyId, String secret) {
}
