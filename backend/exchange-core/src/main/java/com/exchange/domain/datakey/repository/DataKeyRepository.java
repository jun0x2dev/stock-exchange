package com.exchange.domain.datakey.repository;

import java.util.List;

import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;

import com.exchange.domain.user.entity.User;

/** 데이터 키로 암호화한 값들(TOTP 비밀값, 연락처)을 키 버전 기준으로 다룬다. */
public interface DataKeyRepository extends Repository<User, Long> {

	/** 암호화한 값 하나. */
	interface Stored {

		/** 값의 주인. */
		long getUserId();

		/** 암호문. */
		byte[] getData();

		/** 암호화한 키의 버전. */
		int getKeyVersion();
	}

	/** 종류·키 버전별 값의 수. */
	interface VersionCount {

		/** TOTP 또는 PHONE. */
		String getKind();

		/** 키 버전. */
		int getKeyVersion();

		/** 값의 수. */
		long getRows();
	}

	/** 종류·키 버전별 값의 수. */
	@Query(nativeQuery = true, value = """
		SELECT 'TOTP' AS kind, key_version AS keyVersion, count(*) AS rows FROM totp_credential GROUP BY key_version
		UNION ALL
		SELECT 'PHONE', phone_key_version, count(*) FROM users WHERE phone_enc IS NOT NULL GROUP BY phone_key_version
		ORDER BY 1, 2
		""")
	List<VersionCount> countByVersion();

	/** 현재 버전이 아닌 키로 암호화한 TOTP 비밀값. */
	@Query(nativeQuery = true, value = """
		SELECT user_id AS userId, secret_enc AS data, key_version AS keyVersion FROM totp_credential
		 WHERE key_version <> :currentVersion ORDER BY user_id LIMIT :limit
		""")
	List<Stored> findStaleTotp(int currentVersion, int limit);

	/** 현재 버전이 아닌 키로 암호화한 연락처. */
	@Query(nativeQuery = true, value = """
		SELECT user_id AS userId, phone_enc AS data, phone_key_version AS keyVersion FROM users
		 WHERE phone_enc IS NOT NULL AND phone_key_version <> :currentVersion ORDER BY user_id LIMIT :limit
		""")
	List<Stored> findStalePhones(int currentVersion, int limit);

	/**
	 * 다시 암호화한 TOTP 비밀값으로 바꾼다. 읽은 뒤 사용자가 다시 등록했으면 바꾸지 않는다(0을 반환).
	 */
	@Modifying
	@Query(nativeQuery = true, value = """
		UPDATE totp_credential SET secret_enc = :newData, key_version = :newVersion
		 WHERE user_id = :userId AND key_version = :oldVersion AND secret_enc = :oldData
		""")
	int replaceTotp(long userId, int oldVersion, byte[] oldData, byte[] newData, int newVersion);

	/** 다시 암호화한 연락처로 바꾼다. 읽은 뒤 사용자가 연락처를 바꿨으면 바꾸지 않는다(0을 반환). */
	@Modifying
	@Query(nativeQuery = true, value = """
		UPDATE users SET phone_enc = :newData, phone_key_version = :newVersion
		 WHERE user_id = :userId AND phone_key_version = :oldVersion AND phone_enc = :oldData
		""")
	int replacePhone(long userId, int oldVersion, byte[] oldData, byte[] newData, int newVersion);
}
