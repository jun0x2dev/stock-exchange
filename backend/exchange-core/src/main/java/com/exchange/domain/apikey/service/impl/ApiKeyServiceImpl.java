package com.exchange.domain.apikey.service.impl;

import java.util.List;
import java.util.regex.Pattern;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.exchange.domain.apikey.dto.ApiKeyResponse;
import com.exchange.domain.apikey.dto.IssuedApiKey;
import com.exchange.domain.apikey.exception.ApiKeyException;
import com.exchange.domain.apikey.repository.ApiKeyRepository;
import com.exchange.domain.apikey.service.ApiKeyService;
import com.exchange.domain.audit.service.AuditService;
import com.exchange.domain.totp.service.TotpService;
import com.exchange.domain.user.dto.LoginUser;
import com.exchange.domain.user.entity.Role;
import com.exchange.global.error.ErrorCode;

import lombok.extern.slf4j.Slf4j;

/** API 키 서비스 구현. 서명을 먼저 확인하고 nonce를 기록해, 서명 없는 요청으로 nonce 테이블을 채울 수 없게 한다. */
@Slf4j
@Service
@Transactional(readOnly = true)
public class ApiKeyServiceImpl implements ApiKeyService {

	/** 사용자마다 살아 있는 키의 수. */
	static final int MAX_KEYS = 5;

	private static final Pattern KEY_ID = Pattern.compile("ak_[0-9a-f]{30}");
	private static final Pattern NONCE = Pattern.compile("[A-Za-z0-9_-]{16,64}");
	private static final Pattern TIMESTAMP = Pattern.compile("\\d{1,12}");
	private static final Pattern SIGNATURE = Pattern.compile("[0-9a-f]{64}");

	private final ApiKeyRepository apiKeyRepository;
	private final ApiKeySigner signer;
	private final AuditService auditService;
	private final TotpService totpService;
	private final int windowSeconds;

	/** 저장소, 서명 계산기, 서명 시각의 허용 범위(초)를 받는다. */
	public ApiKeyServiceImpl(ApiKeyRepository apiKeyRepository, ApiKeySigner signer, AuditService auditService,
			TotpService totpService,
			@Value("${exchange.api-key.window-seconds}") int windowSeconds) {
		this.apiKeyRepository = apiKeyRepository;
		this.signer = signer;
		this.auditService = auditService;
		this.totpService = totpService;
		this.windowSeconds = windowSeconds;
	}

	@Override
	@Transactional
	public IssuedApiKey issue(long userId, String totpCode) {
		// 키 하나로 프로그램 주문을 할 수 있으므로, 세션만 탈취돼서는 키를 만들 수 없게 한다.
		totpService.verify(userId, totpCode);
		String keyId = signer.newKeyId();
		apiKeyRepository.insertIfUnderLimit(keyId, userId, MAX_KEYS)
			.orElseThrow(() -> new ApiKeyException(ErrorCode.API_KEY_LIMIT));
		auditService.recordSuccess("ISSUE_API_KEY", "key=" + keyId);
		log.info("API 키 발급: userId={}, keyId={}", userId, keyId);
		return new IssuedApiKey(keyId, signer.secretOf(keyId));
	}

	@Override
	public List<ApiKeyResponse> findMine(long userId) {
		return apiKeyRepository.findRecent(userId).stream().map(ApiKeyResponse::from).toList();
	}

	@Override
	@Transactional
	public void revoke(long userId, String keyId) {
		if (apiKeyRepository.revoke(keyId, userId) != 1) {
			throw new ApiKeyException(ErrorCode.API_KEY_NOT_FOUND);
		}
		auditService.recordSuccess("REVOKE_API_KEY", "key=" + keyId);
		log.info("API 키 폐기: userId={}, keyId={}", userId, keyId);
	}

	// 서명이 맞지 않거나 키가 없으면 같은 코드로 거부해, 어느 쪽인지 알려 주지 않는다.
	@Override
	@Transactional
	public LoginUser authenticate(String keyId, String timestamp, String nonce, String signature, String method,
			String pathAndQuery, byte[] body) {
		if (!matches(KEY_ID, keyId) || !matches(TIMESTAMP, timestamp) || !matches(NONCE, nonce)
				|| !matches(SIGNATURE, signature)) {
			throw new ApiKeyException(ErrorCode.API_SIGNATURE_INVALID);
		}
		ApiKeyRepository.Owner owner = apiKeyRepository.findOwner(keyId).orElse(null);
		if (owner == null || !ApiKeySigner.matches(signer.sign(keyId, method, pathAndQuery, timestamp, nonce, body),
				signature)) {
			reject(keyId, ErrorCode.API_SIGNATURE_INVALID);
		}
		long signedAt = Long.parseLong(timestamp);
		if (apiKeyRepository.useNonce(keyId, nonce, signedAt, windowSeconds).isEmpty()) {
			reject(keyId, apiKeyRepository.isFresh(signedAt, windowSeconds)
				? ErrorCode.API_REQUEST_REPLAYED : ErrorCode.API_REQUEST_EXPIRED);
		}
		return LoginUser.forApiKey(owner.getUserId(), owner.getLoginId(), Role.valueOf(owner.getRole()));
	}

	@Override
	@Transactional
	public int cleanNonces() {
		return apiKeyRepository.deleteExpiredNonces(windowSeconds);
	}

	// 키가 실제로 있으면 그 주인의 감사 로그에 실패를 남기고 거부한다.
	private void reject(String keyId, ErrorCode code) {
		apiKeyRepository.findUserId(keyId)
			.ifPresent(userId -> auditService.recordFailureOf(userId, "API_KEY_AUTH", code.name()));
		throw new ApiKeyException(code);
	}

	// 형식이 맞는지 본다. 헤더가 없으면 맞지 않는다.
	private static boolean matches(Pattern pattern, String value) {
		return value != null && pattern.matcher(value).matches();
	}
}
