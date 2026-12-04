package com.exchange.domain.apikey.repository;

import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;

import com.exchange.domain.apikey.entity.ApiKey;

/** API 키와 한 번 쓴 nonce의 저장소. */
public interface ApiKeyRepository extends Repository<ApiKey, String> {

	/** 키 주인의 사용자 정보. 폐기된 키는 찾지 않는다. */
	interface Owner {

		/** 사용자 ID. */
		long getUserId();

		/** 로그인 아이디. */
		String getLoginId();

		/** 역할. */
		String getRole();
	}

	/** 사용자의 살아 있는 키가 한도보다 적을 때만 저장한다. 같은 사용자의 동시 발급은 사용자 행을 잠가 줄 세운다. */
	@Query(nativeQuery = true, value = """
		WITH owner AS (SELECT user_id FROM users WHERE user_id = :userId FOR UPDATE)
		INSERT INTO api_key (key_id, user_id)
		SELECT :keyId, user_id FROM owner
		 WHERE (SELECT COUNT(*) FROM api_key WHERE user_id = :userId AND revoked_at IS NULL) < :limit
		RETURNING key_id
		""")
	Optional<String> insertIfUnderLimit(String keyId, long userId, int limit);

	/** 살아 있는 키의 주인. */
	@Query(nativeQuery = true, value = """
		SELECT u.user_id AS userId, u.login_id AS loginId, u.role AS role
		  FROM api_key k JOIN users u USING (user_id)
		 WHERE k.key_id = :keyId AND k.revoked_at IS NULL
		""")
	Optional<Owner> findOwner(String keyId);

	/** 키의 주인 ID. 폐기된 키도 찾는다. 실패를 누구의 감사 로그에 남길지 정할 때 쓴다. */
	@Query("SELECT k.userId FROM ApiKey k WHERE k.keyId = :keyId")
	Optional<Long> findUserId(String keyId);

	/** 사용자의 키를 최신순으로. 한도가 있어 몇 개 되지 않지만 폐기한 것까지 보이므로 개수를 제한한다. */
	@Query(nativeQuery = true, value = """
		SELECT * FROM api_key WHERE user_id = :userId ORDER BY created_at DESC LIMIT 20
		""")
	List<ApiKey> findRecent(long userId);

	/** 사용자의 살아 있는 키를 폐기한다. */
	@Modifying
	@Query(nativeQuery = true, value = """
		UPDATE api_key SET revoked_at = clock_timestamp()
		 WHERE key_id = :keyId AND user_id = :userId AND revoked_at IS NULL
		""")
	int revoke(String keyId, long userId);

	/**
	 * 서명 시각이 DB 시계 기준 허용 시간 안이고 처음 쓰는 nonce일 때만 기록한다.
	 * 기록하지 못했으면 비어 있다(시간이 지났거나 이미 쓴 nonce).
	 */
	@Query(nativeQuery = true, value = """
		INSERT INTO api_nonce (key_id, nonce, signed_at)
		SELECT :keyId, :nonce, to_timestamp(:signedAt)
		 WHERE abs(EXTRACT(EPOCH FROM clock_timestamp()) - :signedAt) <= :windowSeconds
		ON CONFLICT DO NOTHING
		RETURNING nonce
		""")
	Optional<String> useNonce(String keyId, String nonce, long signedAt, int windowSeconds);

	/** 서명 시각이 DB 시계 기준 허용 시간 안인지. */
	@Query(nativeQuery = true, value = "SELECT abs(EXTRACT(EPOCH FROM clock_timestamp()) - :signedAt) <= :windowSeconds")
	boolean isFresh(long signedAt, int windowSeconds);

	/** 허용 시간의 두 배가 지난 nonce를 지운다. 그 시각으로 서명한 요청은 이미 시각 검사에서 거부된다. */
	@Modifying
	@Query(nativeQuery = true, value = """
		DELETE FROM api_nonce WHERE signed_at < clock_timestamp() - make_interval(secs => :windowSeconds * 2)
		""")
	int deleteExpiredNonces(int windowSeconds);
}
