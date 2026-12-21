package com.exchange.domain.audit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import com.exchange.domain.audit.entity.AuditLog;

import com.exchange.domain.audit.service.impl.AuditHasher;

/** 감사 로그 키 검사. */
class AuditHasherTest {

	@Test
	@DisplayName("키가 없거나 짧으면 기동하지 않는다")
	void rejectsWeakKey() {
		assertThatThrownBy(() -> new AuditHasher("", "", 1)).isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> new AuditHasher("", key(31), 1)).isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> new AuditHasher("1:" + key(32) + ",2:" + key(31), "", 1))
			.isInstanceOf(IllegalArgumentException.class);
	}

	@Test
	@DisplayName("현재 버전의 키가 없거나 같은 버전이 두 번 있으면 기동하지 않는다")
	void rejectsBadKeyRing() {
		assertThatThrownBy(() -> new AuditHasher("1:" + key(32), "", 2)).isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> new AuditHasher("1:" + key(32) + ",1:" + key(33), "", 1))
			.isInstanceOf(IllegalArgumentException.class);
	}

	@Test
	@DisplayName("키 목록이 없으면 하나뿐인 키를 버전 1로 쓰고, 버전마다 다른 해시를 만든다")
	void versions() {
		String genesis = "0".repeat(64);
		AuditLog log = AuditLog.of(1L, "127.0.0.1", "TEST", null, "SUCCESS");
		// 저장하면 DB가 채우는 값이다.
		ReflectionTestUtils.setField(log, "auditId", 1L);
		ReflectionTestUtils.setField(log, "createdAt", Instant.EPOCH);
		AuditHasher single = new AuditHasher("", key(32), 1);
		assertThat(single.currentVersion()).isOne();
		assertThat(single.hasKey(2)).isFalse();
		AuditHasher rotated = new AuditHasher("1:" + key(32) + ",2:" + Base64.getEncoder().encodeToString(new byte[40]), "", 2);
		assertThat(rotated.currentVersion()).isEqualTo(2);
		// 옛 키로 만든 칸은 교체 뒤에도 같은 해시로 검증된다.
		assertThat(rotated.hash(1, genesis, log)).isEqualTo(single.hash(1, genesis, log));
		assertThat(rotated.hash(2, genesis, log)).isNotEqualTo(rotated.hash(1, genesis, log));
	}

	// 길이가 정해진 키(Base64). 값이 모두 1이다.
	private static String key(int bytes) {
		byte[] key = new byte[bytes];
		Arrays.fill(key, (byte) 1);
		return Base64.getEncoder().encodeToString(key);
	}
}
