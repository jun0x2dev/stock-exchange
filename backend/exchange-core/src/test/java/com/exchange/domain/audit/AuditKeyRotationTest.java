package com.exchange.domain.audit;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.exchange.IntegrationTest;
import com.exchange.domain.audit.repository.AuditChainRepository;
import com.exchange.domain.audit.service.AuditChainService;
import com.exchange.domain.audit.service.AuditService;
import com.exchange.domain.audit.service.impl.AuditChainServiceImpl;
import com.exchange.domain.audit.service.impl.AuditHasher;
import com.exchange.global.crypto.KeyRing;

import jakarta.persistence.EntityManager;

/**
 * 감사 로그 키를 바꿔도 이전 기록을 검증할 수 있는지 확인한다. 테스트 설정은 키 두 개(현재 버전 1)를 갖고, 여기서
 * 현재 버전을 2로 올린 작업자를 따로 만들어 체인을 잇는다.
 */
class AuditKeyRotationTest extends IntegrationTest {

	@Autowired
	private AuditChainService chainService;

	@Autowired
	private AuditChainRepository chainRepository;

	@Autowired
	private AuditService auditService;

	@Autowired
	private EntityManager entityManager;

	@Autowired
	private PlatformTransactionManager transactionManager;

	@Value("${exchange.audit.keys}")
	private String keys;

	@Test
	@DisplayName("새 키로 이은 칸과 옛 키로 이은 칸이 섞여도 검증하고, 새 키로 만든 칸의 변조와 버전 바꿔치기도 찾는다")
	void rotateAuditKey() {
		AuditChainService rotated = service(KeyRing.parse("EXCHANGE_AUDIT_KEYS", keys, 2, 32, false));
		long auditId = chainWithVersion2(rotated);
		await(() -> jdbc.queryForObject("SELECT count(*) FROM audit_pending", Integer.class) == 0);
		assertThat(jdbc.queryForList("SELECT DISTINCT key_version FROM audit_chain ORDER BY 1", Integer.class))
			.containsExactly(1, 2);
		assertThat(chainService.verify().problems()).isEmpty();

		tamper("UPDATE audit_log SET result = 'FORGED' WHERE audit_id = " + auditId);
		assertThat(chainService.verify().problems()).containsExactly("감사 로그 " + auditId + "의 내용이 기록 당시와 다름");
		tamper("UPDATE audit_log SET result = 'SUCCESS' WHERE audit_id = " + auditId);

		// 새 키가 새면 옛 키로 만든 것처럼 버전을 바꿔도, 옛 키로는 같은 해시가 나오지 않는다.
		tamper("UPDATE audit_chain SET key_version = 1 WHERE audit_id = " + auditId);
		assertThat(chainService.verify().problems()).containsExactly("감사 로그 " + auditId + "의 내용이 기록 당시와 다름");
		tamper("UPDATE audit_chain SET key_version = 2 WHERE audit_id = " + auditId);
		assertThat(chainService.verify().problems()).isEmpty();
	}

	@Test
	@DisplayName("옛 키를 설정에서 지우면 그 키로 만든 칸을 검증할 수 없다고 알린다")
	void missingOldKey() {
		String onlyNew = keys.substring(keys.indexOf(',') + 1);
		AuditChainService withoutOldKey = service(KeyRing.parse("EXCHANGE_AUDIT_KEYS", onlyNew, 2, 32, false));
		auditService.recordSuccess("KEY_ROTATION_TEST", "target=old");
		await(() -> jdbc.queryForObject("SELECT count(*) FROM audit_pending", Integer.class) == 0);
		assertThat(withoutOldKey.verify().problems()).isNotEmpty()
			.allMatch(problem -> problem.contains("키 버전 1이 없어 검증할 수 없음"));
	}

	// 현재 버전이 2인 작업자가 체인을 이을 때까지 로그를 남긴다. 1초마다 도는 원래 작업자(버전 1)와 경쟁하므로 되풀이한다.
	private long chainWithVersion2(AuditChainService rotated) {
		TransactionTemplate transaction = new TransactionTemplate(transactionManager);
		for (int i = 0; i < 50; i++) {
			auditService.recordSuccess("KEY_ROTATION_TEST", "target=" + i);
			transaction.execute(status -> rotated.extend());
			Long auditId = jdbc.queryForObject("SELECT max(audit_id) FROM audit_chain WHERE key_version = 2", Long.class);
			if (auditId != null) {
				return auditId;
			}
		}
		throw new AssertionError("버전 2로 이은 칸이 없음");
	}

	// 정해진 키 목록으로 체인을 잇고 검증하는 작업자. DB 밖에는 남기지 않는다.
	private AuditChainService service(KeyRing keyRing) {
		return new AuditChainServiceImpl(chainRepository, new AuditHasher(keyRing), entityManager, "");
	}

	// 트리거를 끄고 고칠 수 있는 DB 관리자의 공격을 흉내 낸다.
	private void tamper(String sql) {
		jdbc.execute((ConnectionCallback<Void>) connection -> {
			try (var statement = connection.createStatement()) {
				statement.execute("SET session_replication_role = replica");
				statement.execute(sql);
				statement.execute("SET session_replication_role = origin");
			}
			return null;
		});
	}
}
