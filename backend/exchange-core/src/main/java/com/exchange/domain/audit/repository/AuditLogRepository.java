package com.exchange.domain.audit.repository;

import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;

import com.exchange.domain.audit.entity.AuditLog;

/** 감사 로그 저장소. 수정·삭제 메서드를 두지 않는다. */
public interface AuditLogRepository extends Repository<AuditLog, Long> {

	/** 감사 로그를 추가한다. */
	AuditLog save(AuditLog log);

	/** 최근 몇 분 동안 한 IP에서 실패한 로그인 수. 시각은 DB 시계로 판단한다. */
	@Query(nativeQuery = true, value = """
		SELECT count(*) FROM audit_log
		 WHERE action = 'LOGIN' AND result = 'LOGIN_FAILED' AND ip = :ip
		   AND created_at > clock_timestamp() - make_interval(mins => :minutes)
		""")
	int countLoginFailures(String ip, int minutes);
}
