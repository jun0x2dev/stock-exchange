package com.exchange.domain.apikey.entity;

import java.time.Instant;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

/** API 키. 비밀키는 저장하지 않는다. 저장과 폐기는 저장소의 INSERT와 조건부 UPDATE로만 한다. */
@Entity
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class ApiKey {

	@Id
	private String keyId;

	private long userId;

	@Column(insertable = false, updatable = false)
	private Instant createdAt;

	private Instant revokedAt;
}
