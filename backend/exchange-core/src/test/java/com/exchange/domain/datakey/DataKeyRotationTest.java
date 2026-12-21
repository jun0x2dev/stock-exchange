package com.exchange.domain.datakey;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.function.IntSupplier;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.exchange.IntegrationTest;
import com.exchange.domain.datakey.repository.DataKeyRepository;
import com.exchange.domain.datakey.service.DataKeyService;
import com.exchange.domain.datakey.service.impl.DataKeyServiceImpl;
import com.exchange.domain.user.entity.Role;
import com.exchange.domain.user.service.ProfileService;
import com.exchange.global.crypto.DataCipher;
import com.exchange.global.crypto.KeyRing;

/**
 * 데이터 키 교체를 검증한다. 테스트 설정은 키 두 개(현재 버전 1)를 갖고, 여기서 현재 버전을 2로 올린 작업자를 따로
 * 만들어 옮긴다. 원래 빈은 두 키를 모두 알므로 옮긴 뒤에도 값을 읽을 수 있어야 한다.
 */
class DataKeyRotationTest extends IntegrationTest {

	@Autowired
	private DataKeyRepository repository;

	@Autowired
	private ProfileService profileService;

	@Autowired
	private PlatformTransactionManager transactionManager;

	@Value("${exchange.data-key.keys}")
	private String keys;

	@Test
	@DisplayName("옛 키로 암호화한 연락처와 TOTP 비밀값을 새 키로 옮기고, 옮긴 뒤에도 그대로 쓸 수 있다")
	void rotate() {
		Trader trader = trader(0);
		String secret = enrollTotp(trader.userId());
		profileService.changePhone(trader.userId(), trader.loginId(), "010-0000-1234");
		assertThat(versions(trader.userId())).containsExactly(1, 1);

		DataKeyService rotator = rotator(keys, 2);
		rotateAll(rotator);
		assertThat(versions(trader.userId())).containsExactly(2, 2);
		assertThat(rotator.status().staleRows()).isZero();
		assertThat(inTransaction(() -> rotator.rotate(100))).isZero();

		// 새 키로 옮긴 뒤에도 같은 연락처와 같은 인증 코드가 나온다.
		assertThat(profileService.profile(trader.userId(), trader.loginId()).maskedPhone()).isEqualTo("010-****-1234");
		totpService.verify(trader.userId(), totpCode(trader.userId(), secret));
	}

	@Test
	@DisplayName("옮기는 사이 사용자가 연락처를 바꾸면 옛 값으로 덮지 않는다")
	void concurrentChange() {
		Trader trader = trader(0);
		profileService.changePhone(trader.userId(), trader.loginId(), "010-0000-1111");
		DataKeyRepository.Stored read = repository.findStalePhones(2, 10_000).stream()
			.filter(stored -> stored.getUserId() == trader.userId()).findFirst().orElseThrow();
		// 작업자가 읽은 뒤 사용자가 새 번호로 바꾼다.
		profileService.changePhone(trader.userId(), trader.loginId(), "010-0000-2222");
		assertThat(inTransaction(() -> repository.replacePhone(trader.userId(), read.getKeyVersion(), read.getData(),
			new byte[] { 1, 2, 3 }, 2))).isZero();
		assertThat(profileService.profile(trader.userId(), trader.loginId()).maskedPhone()).isEqualTo("010-****-2222");
	}

	@Test
	@DisplayName("풀리지 않는 값은 건너뛰고 나머지는 옮기며, 그 값은 옮기지 않은 것으로 남는다")
	void tamperedValue() {
		Trader tampered = trader(0);
		Trader normal = trader(0);
		profileService.changePhone(tampered.userId(), tampered.loginId(), "010-0000-3333");
		profileService.changePhone(normal.userId(), normal.loginId(), "010-0000-4444");
		jdbc.update("UPDATE users SET phone_enc = ? WHERE user_id = ?", new byte[40], tampered.userId());

		DataKeyService rotator = rotator(keys, 2);
		rotateAll(rotator);
		assertThat(versions(normal.userId()).getLast()).isEqualTo(2);
		assertThat(versions(tampered.userId()).getLast()).isEqualTo(1);
		assertThat(rotator.status().staleRows()).isPositive();
		jdbc.update("UPDATE users SET phone_enc = NULL, phone_key_version = NULL WHERE user_id = ?", tampered.userId());
	}

	@Test
	@DisplayName("옛 키로 된 값이 남았는데 옛 키를 설정에서 지우면 기동을 거부한다")
	void missingKeyStopsStartup() {
		Trader trader = trader(0);
		profileService.changePhone(trader.userId(), trader.loginId(), "010-0000-5555");
		String onlyNew = keys.substring(keys.indexOf(',') + 1);
		assertThatThrownBy(() -> rotator(onlyNew, 2).checkKeysPresent()).isInstanceOf(IllegalStateException.class)
			.hasMessageContaining("PHONE 버전 1").hasMessageNotContaining("CCCC").hasMessageNotContaining("EEEE");
		rotator(keys, 2).checkKeysPresent();
	}

	@Test
	@DisplayName("키 현황은 운영자와 감사 담당자만 보고, 응답에 키 값은 없다")
	void statusIsRestricted() throws Exception {
		for (Role role : List.of(Role.CUSTOMER, Role.APPROVER)) {
			mockMvc.perform(get("/api/v1/admin/data-keys").session(login(role))).andExpect(status().isForbidden());
		}
		for (Role role : List.of(Role.OPERATOR, Role.AUDITOR)) {
			mockMvc.perform(get("/api/v1/admin/data-keys").session(login(role))).andExpect(status().isOk())
				.andExpect(jsonPath("$.data.currentVersion").value(1))
				.andExpect(result -> assertThat(result.getResponse().getContentAsString()).doesNotContain("CCCC", "EEEE"));
		}
	}

	// 현재 버전을 정한 교체 작업자.
	private DataKeyService rotator(String keyList, int currentVersion) {
		return new DataKeyServiceImpl(repository, new DataCipher(KeyRing.parse("EXCHANGE_DATA_KEYS", keyList, currentVersion,
			32, true)));
	}

	// 남은 값이 없을 때까지 옮긴다.
	private void rotateAll(DataKeyService rotator) {
		int rotated;
		do {
			rotated = inTransaction(() -> rotator.rotate(500));
		} while (rotated > 0);
	}

	// TOTP 비밀값과 연락처의 키 버전.
	private List<Integer> versions(long userId) {
		return jdbc.queryForList("""
			SELECT version FROM (
			    SELECT 1 AS kind, key_version AS version FROM totp_credential WHERE user_id = ?
			    UNION ALL SELECT 2, phone_key_version FROM users WHERE user_id = ? AND phone_enc IS NOT NULL
			) v ORDER BY kind
			""", Integer.class, userId, userId);
	}

	// 역할을 가진 새 사용자로 로그인한 세션.
	private MockHttpSession login(Role role) throws Exception {
		MockHttpSession session = new MockHttpSession();
		mockMvc.perform(post("/api/v1/auth/login").session(session).with(csrf()).param("loginId", user(role).getLoginId())
			.param("password", PASSWORD)).andExpect(status().isOk());
		return session;
	}

	// 트랜잭션 안에서 실행한다.
	private int inTransaction(IntSupplier work) {
		return new TransactionTemplate(transactionManager).execute(status -> work.getAsInt());
	}
}
