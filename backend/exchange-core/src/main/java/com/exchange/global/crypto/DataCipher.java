package com.exchange.global.crypto;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Set;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * DB에 저장할 민감한 값을 AES-256-GCM으로 암호화한다. 키는 DB 밖(환경 변수)에 있다.
 *
 * <p>키마다 버전이 있어 새 키로 암호화하면서 옛 키로 만든 값도 읽을 수 있다. 암호문은 쓰임새(AAD)에 묶어,
 * 다른 사용자의 행으로 옮겨 붙이면 풀리지 않는다.
 */
@Component
public class DataCipher {

	private static final int IV_BYTES = 12;
	private static final int TAG_BITS = 128;
	private static final SecureRandom RANDOM = new SecureRandom();

	private final KeyRing keys;

	/** 암호화한 값과 그 키의 버전. */
	public record Encrypted(int keyVersion, byte[] data) {
	}

	/**
	 * 키 목록({@code 버전:Base64}를 쉼표로 이음)과 새로 암호화할 때 쓸 버전을 받는다. 키는 32바이트여야 한다.
	 */
	@Autowired
	public DataCipher(@Value("${exchange.data-key.keys}") String keys,
			@Value("${exchange.data-key.current-version}") int currentVersion) {
		this(KeyRing.parse("EXCHANGE_DATA_KEYS", keys, currentVersion, 32, true));
	}

	/** 이미 읽은 키 목록으로 만든다. 키 교체를 시험할 때 다른 현재 버전으로 만들 수 있다. */
	public DataCipher(KeyRing keys) {
		this.keys = keys;
	}

	/** 현재 버전의 키로 암호화한다. 결과는 IV와 암호문(인증 태그 포함)을 이은 것이다. */
	public Encrypted encrypt(byte[] plain, String purpose) {
		byte[] iv = new byte[IV_BYTES];
		RANDOM.nextBytes(iv);
		byte[] sealed = run(Cipher.ENCRYPT_MODE, keys.key(keys.currentVersion()), iv, purpose, plain);
		byte[] data = new byte[IV_BYTES + sealed.length];
		System.arraycopy(iv, 0, data, 0, IV_BYTES);
		System.arraycopy(sealed, 0, data, IV_BYTES, sealed.length);
		return new Encrypted(keys.currentVersion(), data);
	}

	/** 버전에 맞는 키로 푼다. 바뀌었거나 다른 쓰임새의 값이면 예외를 던진다. */
	public byte[] decrypt(Encrypted encrypted, String purpose) {
		byte[] key = keys.key(encrypted.keyVersion());
		if (key == null) {
			throw new IllegalStateException("데이터 키 버전이 없음: " + encrypted.keyVersion());
		}
		byte[] data = encrypted.data();
		byte[] iv = Arrays.copyOfRange(data, 0, IV_BYTES);
		return run(Cipher.DECRYPT_MODE, key, iv, purpose, Arrays.copyOfRange(data, IV_BYTES, data.length));
	}

	/** 새로 암호화할 때 쓰는 키 버전. */
	public int currentVersion() {
		return keys.currentVersion();
	}

	/** 읽을 수 있는 키 버전. */
	public Set<Integer> versions() {
		return keys.versions();
	}

	// GCM으로 암호화하거나 푼다. 쓰임새를 추가 인증 데이터로 넣는다.
	private static byte[] run(int mode, byte[] key, byte[] iv, String purpose, byte[] input) {
		try {
			Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
			cipher.init(mode, new SecretKeySpec(key, "AES"), new GCMParameterSpec(TAG_BITS, iv));
			cipher.updateAAD(purpose.getBytes(StandardCharsets.UTF_8));
			return cipher.doFinal(input);
		} catch (GeneralSecurityException e) {
			throw new IllegalStateException("암호화 처리 실패", e);
		}
	}
}
