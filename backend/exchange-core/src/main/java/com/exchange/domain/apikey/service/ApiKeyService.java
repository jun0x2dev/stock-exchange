package com.exchange.domain.apikey.service;

import java.util.List;

import com.exchange.domain.apikey.dto.ApiKeyResponse;
import com.exchange.domain.apikey.dto.IssuedApiKey;
import com.exchange.domain.user.dto.LoginUser;

/** API 키의 발급·폐기와 서명한 요청의 인증. */
public interface ApiKeyService {

	/** 2단계 인증 코드를 확인하고 키를 발급한다. 비밀키는 이때만 알려 주며 저장하지 않는다. */
	IssuedApiKey issue(long userId, String totpCode);

	/** 내 키 목록. */
	List<ApiKeyResponse> findMine(long userId);

	/** 내 키를 폐기한다. 이후 그 키로 서명한 요청은 거부된다. */
	void revoke(long userId, String keyId);

	/**
	 * 서명한 요청을 인증하고 키 주인을 반환한다. 서명, 시각, nonce 중 하나라도 맞지 않으면 예외를 던진다.
	 *
	 * @param pathAndQuery 요청 경로와 쿼리 문자열(있으면 {@code ?} 포함)
	 * @param body 요청 본문. 없으면 빈 배열
	 */
	LoginUser authenticate(String keyId, String timestamp, String nonce, String signature, String method,
		String pathAndQuery, byte[] body);

	/** 허용 시간이 지난 nonce를 지운다. */
	int cleanNonces();
}
