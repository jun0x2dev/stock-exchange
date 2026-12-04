package com.exchange.domain.apikey.service.impl;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.util.Assert;

/**
 * API 키의 비밀키를 만들고 요청 서명을 계산한다.
 *
 * <p>비밀키는 서버 비밀값으로 키 ID에 HMAC을 계산한 값이다. 그래서 DB가 새어도 비밀키는 나오지 않는다.
 * 서버 비밀값을 바꾸면 모든 키가 무효가 된다.
 */
@Component
public class ApiKeySigner {

	private static final int MIN_SECRET_BYTES = 32;
	private static final SecureRandom RANDOM = new SecureRandom();

	private final SecretKeySpec master;

	/** Base64로 된 32바이트 이상의 서버 비밀값을 받는다. */
	public ApiKeySigner(@Value("${exchange.api-key.secret}") String secret) {
		Assert.hasText(secret, "EXCHANGE_API_KEY_SECRET를 설정해야 한다");
		byte[] bytes = Base64.getDecoder().decode(secret);
		Assert.isTrue(bytes.length >= MIN_SECRET_BYTES, "API 키 서버 비밀값은 32바이트 이상이어야 한다");
		this.master = new SecretKeySpec(bytes, "HmacSHA256");
	}

	/** 추측할 수 없는 새 키 ID. */
	public String newKeyId() {
		byte[] bytes = new byte[15];
		RANDOM.nextBytes(bytes);
		return "ak_" + HexFormat.of().formatHex(bytes);
	}

	/** 키 ID의 비밀키. 발급할 때 한 번 보여 주고, 검증할 때 다시 계산한다. */
	public String secretOf(String keyId) {
		return Base64.getUrlEncoder().withoutPadding().encodeToString(hmac(master, "api-key:" + keyId));
	}

	/**
	 * 요청의 서명을 계산한다. 서명 대상은 메서드, 경로·쿼리, 시각, nonce, 본문의 SHA-256을 줄바꿈으로 이은 문자열이다.
	 *
	 * @return 소문자 16진수 HMAC-SHA256
	 */
	public String sign(String keyId, String method, String pathAndQuery, String timestamp, String nonce, byte[] body) {
		String canonical = String.join("\n", method, pathAndQuery, timestamp, nonce, sha256(body));
		SecretKeySpec key = new SecretKeySpec(secretOf(keyId).getBytes(StandardCharsets.UTF_8), "HmacSHA256");
		return HexFormat.of().formatHex(hmac(key, canonical));
	}

	/** 걸린 시간으로 서명을 알아낼 수 없도록 항상 끝까지 비교한다. */
	public static boolean matches(String expected, String actual) {
		return MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8), actual.getBytes(StandardCharsets.UTF_8));
	}

	// HMAC-SHA256을 계산한다.
	private static byte[] hmac(SecretKeySpec key, String message) {
		try {
			Mac mac = Mac.getInstance("HmacSHA256");
			mac.init(key);
			return mac.doFinal(message.getBytes(StandardCharsets.UTF_8));
		} catch (GeneralSecurityException e) {
			throw new IllegalStateException(e);
		}
	}

	// 본문의 SHA-256(소문자 16진수).
	private static String sha256(byte[] body) {
		try {
			return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(body));
		} catch (GeneralSecurityException e) {
			throw new IllegalStateException(e);
		}
	}
}
