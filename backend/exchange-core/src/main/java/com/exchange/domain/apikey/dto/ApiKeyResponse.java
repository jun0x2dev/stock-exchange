package com.exchange.domain.apikey.dto;

import java.time.Instant;

import com.exchange.domain.apikey.entity.ApiKey;

/** API 키 목록의 한 줄. 비밀키는 없다. */
public record ApiKeyResponse(String keyId, Instant createdAt, Instant revokedAt) {

	/** 엔티티에서 만든다. */
	public static ApiKeyResponse from(ApiKey key) {
		return new ApiKeyResponse(key.getKeyId(), key.getCreatedAt(), key.getRevokedAt());
	}
}
