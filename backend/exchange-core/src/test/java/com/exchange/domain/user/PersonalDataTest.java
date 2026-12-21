package com.exchange.domain.user;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import com.exchange.IntegrationTest;
import com.exchange.domain.user.service.ProfileService;

/** 개인정보(가상 연락처)를 공격자 입장에서 검증한다: DB 유출, 행 바꿔치기, 응답·로그 노출. */
class PersonalDataTest extends IntegrationTest {

	private static final String PHONE = "010-0000-1234";

	@Autowired
	private ProfileService profileService;

	@Test
	@DisplayName("연락처는 가린 값으로만 응답하고, 형식이 틀리면 저장하지 않는다")
	void masked() throws Exception {
		Trader trader = trader(0);
		MockHttpSession session = login(trader.loginId());
		mockMvc.perform(get("/api/v1/profile").session(session)).andExpect(status().isOk())
			.andExpect(jsonPath("$.data.maskedPhone").doesNotExist());
		change(session, PHONE).andExpect(status().isOk()).andExpect(jsonPath("$.data.maskedPhone").value("010-****-1234"));
		mockMvc.perform(get("/api/v1/profile").session(session))
			.andExpect(jsonPath("$.data.maskedPhone").value("010-****-1234"))
			.andExpect(result -> assertThat(result.getResponse().getContentAsString()).doesNotContain("00001234"));
		for (String invalid : new String[] { "02-123-4567", "010-0000-12345", "01000001234'--", "" }) {
			change(session, invalid).andExpect(status().isBadRequest());
		}
		mockMvc.perform(get("/api/v1/profile").session(session))
			.andExpect(jsonPath("$.data.maskedPhone").value("010-****-1234"));
		// 감사 로그에는 바꿨다는 사실만 남고 번호는 남지 않는다.
		assertThat(jdbc.queryForObject("SELECT target FROM audit_log WHERE action = 'CHANGE_PHONE' AND user_id = ?",
			String.class, trader.userId())).isEqualTo("user=" + trader.userId()).doesNotContain("1234");
	}

	@Test
	@DisplayName("DB에는 암호문만 있고, 다른 사용자의 행으로 옮겨 붙이면 풀리지 않으며, 조회용 역할은 볼 수 없다")
	void encryptedAtRest() {
		Trader victim = trader(0);
		Trader attacker = trader(0);
		profileService.changePhone(victim.userId(), victim.loginId(), PHONE);
		profileService.changePhone(attacker.userId(), attacker.loginId(), "010-0000-9999");
		byte[] stored = jdbc.queryForObject("SELECT phone_enc FROM users WHERE user_id = ?", byte[].class, victim.userId());
		assertThat(new String(stored, StandardCharsets.ISO_8859_1)).doesNotContain("01000001234").doesNotContain("1234");
		// 같은 번호도 저장할 때마다 다른 암호문이 된다(IV가 다르다). 암호문으로 같은 번호인지 알 수 없다.
		profileService.changePhone(victim.userId(), victim.loginId(), PHONE);
		assertThat(jdbc.queryForObject("SELECT phone_enc FROM users WHERE user_id = ?", byte[].class, victim.userId()))
			.isNotEqualTo(stored);

		// DB를 고칠 수 있는 공격자가 피해자의 암호문을 자기 행에 붙여도 읽을 수 없다.
		jdbc.update("UPDATE users SET phone_enc = ? WHERE user_id = ?", stored, attacker.userId());
		assertThatThrownBy(() -> profileService.profile(attacker.userId(), attacker.loginId()))
			.isInstanceOf(IllegalStateException.class);
		assertThat(jdbc.queryForList("""
			SELECT column_name FROM information_schema.column_privileges
			 WHERE grantee = 'exchange_readonly' AND table_name = 'users'
			""", String.class)).doesNotContain("phone_enc", "phone_key_version");
	}

	@Test
	@DisplayName("내 정보는 API 키로 읽거나 바꿀 수 없다")
	void notWithApiKey() throws Exception {
		// 경로부터 막으므로 키가 맞는지 확인하기 전에 거부한다.
		for (var request : new MockHttpServletRequestBuilder[] {
				get("/api/v1/profile"), put("/api/v1/profile/phone") }) {
			mockMvc.perform(request.header("X-Api-Key", "ak_any").header("X-Timestamp", "0").header("X-Nonce", "n")
				.header("X-Signature", "s")).andExpect(status().isForbidden())
				.andExpect(jsonPath("$.error.code").value("API_KEY_NOT_ALLOWED"));
		}
	}

	// 연락처를 바꾼다.
	private ResultActions change(MockHttpSession session, String phone) throws Exception {
		return mockMvc.perform(put("/api/v1/profile/phone").session(session).with(csrf())
			.contentType(MediaType.APPLICATION_JSON).content("{\"phone\":\"" + phone + "\"}"));
	}

	// 로그인한 세션.
	private MockHttpSession login(String loginId) throws Exception {
		MockHttpSession session = new MockHttpSession();
		mockMvc.perform(post("/api/v1/auth/login").session(session).with(csrf()).param("loginId", loginId)
			.param("password", PASSWORD)).andExpect(status().isOk());
		return session;
	}
}
