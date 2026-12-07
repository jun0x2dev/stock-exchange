package com.exchange.domain.totp.repository;

import java.util.Optional;

import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;

import com.exchange.domain.user.entity.User;

/** 2단계 인증 정보 저장소. 시각은 모두 DB 시계로 판단한다. */
public interface TotpRepository extends Repository<User, Long> {

	/** 암호화한 비밀값과 등록 상태. */
	interface Credential {

		/** 암호화한 비밀값. */
		byte[] getSecretEnc();

		/** 암호화한 키의 버전. */
		int getKeyVersion();

		/** 등록을 마쳤는지. */
		boolean getConfirmed();

		/** 실패가 쌓여 잠겼는지. */
		boolean getLocked();
	}

	/** 사용자의 인증 정보. 등록한 적이 없으면 비어 있다. */
	@Query(nativeQuery = true, value = """
		SELECT secret_enc AS secretEnc, key_version AS keyVersion, confirmed_at IS NOT NULL AS confirmed,
		       COALESCE(locked_until > clock_timestamp(), false) AS locked
		  FROM totp_credential WHERE user_id = :userId
		""")
	Optional<Credential> find(long userId);

	/** 등록을 시작하거나, 아직 마치지 않은 등록의 비밀값을 바꾼다. 등록을 마쳤으면 바꾸지 않고 비어 있다. */
	@Query(nativeQuery = true, value = """
		INSERT INTO totp_credential (user_id, secret_enc, key_version) VALUES (:userId, :secret, :keyVersion)
		ON CONFLICT (user_id) DO UPDATE
		   SET secret_enc = EXCLUDED.secret_enc, key_version = EXCLUDED.key_version, last_step = NULL,
		       failed_count = 0, locked_until = NULL, created_at = clock_timestamp()
		 WHERE totp_credential.confirmed_at IS NULL
		RETURNING user_id
		""")
	Optional<Long> startEnrollment(long userId, byte[] secret, int keyVersion);

	/** DB 시계의 지금(초). */
	@Query(nativeQuery = true, value = "SELECT CAST(EXTRACT(EPOCH FROM clock_timestamp()) AS bigint)")
	long now();

	/**
	 * 맞힌 시간 구간을 기록한다. 그보다 앞서 받은 구간이 같거나 늦으면 바꾸지 않아, 같은 코드를 두 번 쓸 수 없다.
	 * {@code confirming}이면 등록을 마친다. 아니면 등록을 마친 정보만 받는다.
	 */
	@Modifying
	@Query(nativeQuery = true, value = """
		UPDATE totp_credential
		   SET last_step = :step, failed_count = 0, locked_until = NULL,
		       confirmed_at = COALESCE(confirmed_at, CASE WHEN :confirming THEN clock_timestamp() END)
		 WHERE user_id = :userId AND (last_step IS NULL OR last_step < :step)
		   AND (:confirming OR confirmed_at IS NOT NULL)
		""")
	int accept(long userId, long step, boolean confirming);

	/** 틀린 횟수를 올리고 한도에 닿으면 잠근다. 동시에 틀려도 누락되지 않도록 한 번의 UPDATE로 한다. */
	@Modifying
	@Query(nativeQuery = true, value = """
		UPDATE totp_credential
		   SET locked_until = CASE WHEN failed_count + 1 >= :maxFailures
		                           THEN clock_timestamp() + make_interval(mins => :lockMinutes) ELSE locked_until END,
		       failed_count = CASE WHEN failed_count + 1 >= :maxFailures THEN 0 ELSE failed_count + 1 END
		 WHERE user_id = :userId
		""")
	int recordFailure(long userId, int maxFailures, int lockMinutes);
}
