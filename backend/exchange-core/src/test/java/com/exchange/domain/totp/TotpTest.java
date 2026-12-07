package com.exchange.domain.totp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import javax.crypto.spec.SecretKeySpec;

import org.apache.commons.codec.binary.Base32;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;

import com.eatthepath.otp.TimeBasedOneTimePasswordGenerator;
import com.exchange.IntegrationTest;
import com.exchange.global.error.BusinessException;
import com.exchange.global.error.ErrorCode;

/** 2단계 인증을 공격자 입장에서 검증한다. 코드는 서버 코드를 쓰지 않고 RFC 6238대로 따로 계산한다. */
class TotpTest extends IntegrationTest {

	@Test
	@DisplayName("인증 앱의 코드로 등록을 마치고, 등록을 마친 뒤에는 비밀값을 바꿀 수 없다")
	void enrollment() throws Exception {
		long userId = trader(0).userId();
		String secret = totpService.enroll(userId, "user").secret();
		assertThat(totpService.status(userId).enrolled()).isFalse();
		assertFails(() -> totpService.confirm(userId, "000000".equals(code(secret, 0)) ? "111111" : "000000"),
			ErrorCode.TOTP_INVALID);
		totpService.confirm(userId, code(secret, 0));
		assertThat(totpService.status(userId).enrolled()).isTrue();
		// 세션을 훔친 공격자가 자기 인증 앱으로 바꿔 등록할 수 없다.
		assertFails(() -> totpService.enroll(userId, "user"), ErrorCode.TOTP_ALREADY_ENROLLED);
		assertFails(() -> totpService.confirm(userId, code(secret, 0)), ErrorCode.TOTP_NOT_ENROLLING);
	}

	@Test
	@DisplayName("코드 없이, 등록 전에, 형식이 틀린 코드로는 고위험 작업을 할 수 없다")
	void missingCode() {
		long userId = trader(0).userId();
		assertFails(() -> totpService.verify(userId, null), ErrorCode.TOTP_REQUIRED);
		assertFails(() -> totpService.verify(userId, "123456"), ErrorCode.TOTP_NOT_ENROLLED);
		totpService.enroll(userId, "user");
		// 등록을 마치지 않은 비밀값의 코드도 받지 않는다.
		assertFails(() -> totpService.verify(userId, "123456"), ErrorCode.TOTP_NOT_ENROLLED);
		enrollTotp(userId);
		assertFails(() -> totpService.verify(userId, "12345"), ErrorCode.TOTP_REQUIRED);
		assertFails(() -> totpService.verify(userId, "12345a"), ErrorCode.TOTP_REQUIRED);
	}

	@Test
	@DisplayName("같은 코드는 한 번만 쓸 수 있고, 동시에 보내도 한 번만 통과한다")
	void codeIsSingleUse() throws Exception {
		long userId = trader(0).userId();
		String secret = enrollTotp(userId);
		String code = totpCode(userId, secret);
		totpService.verify(userId, code);
		assertFails(() -> totpService.verify(userId, code), ErrorCode.TOTP_REUSED);
		// 앞 구간의 코드도, 이미 쓴 구간보다 이르므로 받지 않는다.
		assertFails(() -> totpService.verify(userId, code(secret, -1)), ErrorCode.TOTP_REUSED);

		String next = totpCode(userId, secret);
		List<Runnable> tasks = new ArrayList<>();
		for (int i = 0; i < 10; i++) {
			tasks.add(() -> totpService.verify(userId, next));
		}
		assertThat(runConcurrently(tasks)).isEqualTo(1);
	}

	@Test
	@DisplayName("앞뒤 30초까지만 받고, 그보다 먼 시각의 코드는 거부한다")
	void timeWindow() {
		long userId = trader(0).userId();
		String secret = enrollTotp(userId);
		for (int offset : new int[] { -1, 1 }) {
			jdbc.update("UPDATE totp_credential SET last_step = NULL WHERE user_id = ?", userId);
			totpService.verify(userId, code(secret, offset));
		}
		for (int offset : new int[] { -3, 3 }) {
			jdbc.update("UPDATE totp_credential SET last_step = NULL WHERE user_id = ?", userId);
			assertFails(() -> totpService.verify(userId, code(secret, offset)), ErrorCode.TOTP_INVALID);
		}
	}

	@Test
	@DisplayName("5번 틀리면 맞는 코드도 15분 동안 거부하고, 실패는 감사 로그에 남는다")
	void lockout() {
		long userId = trader(0).userId();
		String secret = enrollTotp(userId);
		String wrong = wrongCode(secret);
		for (int i = 0; i < 5; i++) {
			assertFails(() -> totpService.verify(userId, wrong), ErrorCode.TOTP_INVALID);
		}
		assertFails(() -> totpService.verify(userId, totpCode(userId, secret)), ErrorCode.TOTP_LOCKED);
		assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_log WHERE action = 'TOTP' AND result = 'TOTP_INVALID'",
			Integer.class)).isGreaterThanOrEqualTo(5);
		jdbc.update("UPDATE totp_credential SET locked_until = clock_timestamp() - interval '1 second' WHERE user_id = ?",
			userId);
		totpService.verify(userId, totpCode(userId, secret));
	}

	@Test
	@DisplayName("비밀값은 암호화해 저장하고, 다른 사용자의 행으로 옮기면 풀리지 않으며, 조회용 역할은 볼 수 없다")
	void secretIsEncrypted() {
		long victim = trader(0).userId();
		long attacker = trader(0).userId();
		String victimSecret = enrollTotp(victim);
		enrollTotp(attacker);
		byte[] stored = jdbc.queryForObject("SELECT secret_enc FROM totp_credential WHERE user_id = ?", byte[].class, victim);
		assertThat(new String(stored, StandardCharsets.ISO_8859_1))
			.doesNotContain(new String(new Base32().decode(victimSecret), StandardCharsets.ISO_8859_1));
		// DB를 고칠 수 있는 공격자가 피해자의 암호문을 자기 행에 붙여도 쓸 수 없다.
		jdbc.update("UPDATE totp_credential SET secret_enc = ? WHERE user_id = ?", stored, attacker);
		assertThatThrownBy(() -> totpService.verify(attacker, totpCode(attacker, victimSecret)))
			.isInstanceOf(IllegalStateException.class);
		assertThat(jdbc.queryForList("""
			SELECT column_name FROM information_schema.column_privileges
			 WHERE grantee = 'exchange_readonly' AND table_name = 'totp_credential'
			""", String.class)).doesNotContain("secret_enc");
	}

	@Test
	@DisplayName("API 키 발급은 코드가 없거나 틀리면 막히고, 등록 API는 비밀값을 등록할 때만 보여 준다")
	void apiKeyNeedsCode() throws Exception {
		Trader trader = trader(0);
		MockHttpSession session = login(trader.loginId());
		mockMvc.perform(post("/api/v1/api-keys").session(session).with(csrf())).andExpect(status().isForbidden())
			.andExpect(jsonPath("$.error.code").value("TOTP_REQUIRED"));
		mockMvc.perform(get("/api/v1/totp").session(session)).andExpect(jsonPath("$.data.enrolled").value(false));
		String secret = mockMvc.perform(post("/api/v1/totp").session(session).with(csrf()))
			.andExpect(status().isCreated()).andExpect(jsonPath("$.data.otpauthUri").exists())
			.andReturn().getResponse().getContentAsString().replaceAll(".*\"secret\":\"([A-Z2-7]+)\".*", "$1");
		mockMvc.perform(post("/api/v1/totp/confirmation").session(session).with(csrf())
			.contentType(MediaType.APPLICATION_JSON).content("{\"code\":\"" + code(secret, 0) + "\"}"))
			.andExpect(status().isOk());
		mockMvc.perform(get("/api/v1/totp").session(session)).andExpect(jsonPath("$.data.enrolled").value(true))
			.andExpect(jsonPath("$.data.secret").doesNotExist());
		mockMvc.perform(post("/api/v1/api-keys").session(session).with(csrf()).header("X-Totp-Code", wrongCode(secret)))
			.andExpect(status().isForbidden()).andExpect(jsonPath("$.error.code").value("TOTP_INVALID"));
		mockMvc.perform(post("/api/v1/api-keys").session(session).with(csrf())
			.header("X-Totp-Code", totpCode(trader.userId(), secret))).andExpect(status().isCreated());
		assertThat(jdbc.queryForObject("SELECT count(*) FROM api_key WHERE user_id = ?", Integer.class, trader.userId()))
			.isOne();
	}

	// 인증 코드가 맞지 않았을 때 던지는 에러 코드를 확인한다.
	private static void assertFails(ThrowingCallable call, ErrorCode code) {
		assertThatThrownBy(call).isInstanceOfSatisfying(BusinessException.class,
			e -> assertThat(e.getErrorCode()).isEqualTo(code));
	}

	// DB 시계 기준으로 offset 구간만큼 떨어진 코드.
	private String code(String secret, int offset) {
		long now = jdbc.queryForObject("SELECT CAST(EXTRACT(EPOCH FROM clock_timestamp()) AS bigint)", Long.class);
		try {
			return String.format("%06d", new TimeBasedOneTimePasswordGenerator(Duration.ofSeconds(30))
				.generateOneTimePassword(new SecretKeySpec(new Base32().decode(secret), "HmacSHA1"),
					Instant.ofEpochSecond(now + offset * 30L)));
		} catch (Exception e) {
			throw new IllegalStateException(e);
		}
	}

	// 앞뒤 구간 어디에도 맞지 않는 코드.
	private String wrongCode(String secret) {
		List<String> valid = List.of(code(secret, -1), code(secret, 0), code(secret, 1));
		for (int i = 0;; i++) {
			String candidate = String.format("%06d", i);
			if (!valid.contains(candidate)) {
				return candidate;
			}
		}
	}

	// 로그인한 세션.
	private MockHttpSession login(String loginId) throws Exception {
		MockHttpSession session = new MockHttpSession();
		mockMvc.perform(post("/api/v1/auth/login").session(session).with(csrf()).param("loginId", loginId)
			.param("password", PASSWORD)).andExpect(status().isOk());
		return session;
	}
}
