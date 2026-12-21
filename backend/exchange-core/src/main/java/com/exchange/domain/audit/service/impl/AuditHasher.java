package com.exchange.domain.audit.service.impl;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.time.temporal.ChronoUnit;
import java.time.Instant;
import java.util.HexFormat;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import com.exchange.domain.audit.entity.AuditLog;
import com.exchange.global.crypto.KeyRing;

/**
 * 감사 로그 한 건과 앞 칸의 해시로 HMAC-SHA256을 계산한다.
 *
 * <p>키를 DB 밖에 두므로 DB를 마음대로 고칠 수 있는 사람도 체인을 다시 만들 수 없다. 칸마다 키 버전을 남겨,
 * 키를 바꾼 뒤에도 옛 키를 남겨 두면 이전 칸을 검증할 수 있다.
 */
@Component
public class AuditHasher {

	/** 첫 칸이 이어받는 값. */
	static final String GENESIS = "0".repeat(64);

	private static final int MIN_KEY_BYTES = 32;

	private final KeyRing keys;

	/**
	 * 버전이 붙은 키 목록({@code EXCHANGE_AUDIT_KEYS})과 현재 버전을 받는다. 목록이 비어 있으면 키 하나
	 * ({@code EXCHANGE_AUDIT_KEY})를 버전 1로 쓴다. 키는 Base64로 32바이트 이상이다.
	 */
	@Autowired
	public AuditHasher(@Value("${exchange.audit.keys:}") String keys, @Value("${exchange.audit.key:}") String key,
			@Value("${exchange.audit.current-version:1}") int currentVersion) {
		this(StringUtils.hasText(keys)
			? KeyRing.parse("EXCHANGE_AUDIT_KEYS", keys, currentVersion, MIN_KEY_BYTES, false)
			: KeyRing.parse("EXCHANGE_AUDIT_KEY", StringUtils.hasText(key) ? "1:" + key : "", 1, MIN_KEY_BYTES, false));
	}

	/** 이미 읽은 키 목록으로 만든다. 키 교체를 시험할 때 다른 현재 버전으로 만들 수 있다. */
	public AuditHasher(KeyRing keys) {
		this.keys = keys;
	}

	/** 새로 잇는 칸에 쓰는 키 버전. */
	public int currentVersion() {
		return keys.currentVersion();
	}

	/** 이 버전의 키를 갖고 있는지. 없으면 그 칸은 검증할 수 없다. */
	public boolean hasKey(int version) {
		return keys.key(version) != null;
	}

	/** 앞 칸의 해시와 로그 내용으로, 정한 버전의 키를 써서 해시를 만든다. */
	public String hash(int version, String prevHash, AuditLog log) {
		try {
			Mac mac = Mac.getInstance("HmacSHA256");
			mac.init(new SecretKeySpec(keys.key(version), "HmacSHA256"));
			return HexFormat.of().formatHex(mac.doFinal(encode(prevHash, log.getAuditId(), log.getUserId(), log.getIp(),
				log.getAction(), log.getTarget(), log.getResult(),
				ChronoUnit.MICROS.between(Instant.EPOCH, log.getCreatedAt()))));
		} catch (GeneralSecurityException e) {
			throw new IllegalStateException(e);
		}
	}

	// 값마다 길이를 앞에 붙여, 이어 붙인 결과가 같은 서로 다른 로그가 생기지 않게 한다. null은 길이 -1이다.
	private static byte[] encode(Object... values) {
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		for (Object value : values) {
			byte[] bytes = value == null ? new byte[0] : value.toString().getBytes(StandardCharsets.UTF_8);
			out.writeBytes(ByteBuffer.allocate(Integer.BYTES).putInt(value == null ? -1 : bytes.length).array());
			out.writeBytes(bytes);
		}
		return out.toByteArray();
	}
}
