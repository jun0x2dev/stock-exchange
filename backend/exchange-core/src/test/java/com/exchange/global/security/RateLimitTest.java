package com.exchange.global.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.concurrent.ThreadLocalRandom;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;

import com.exchange.IntegrationTest;

/** 요청 폭주(위협 모델의 위장·서비스 거부)를 공격자 입장에서 재현한다. */
class RateLimitTest extends IntegrationTest {

	@Test
	@DisplayName("한 IP에서 여러 계정에 20번 실패하면 맞는 비밀번호도 막고, 다른 IP는 영향받지 않는다")
	void loginFailuresPerIp() throws Exception {
		String attacker = randomIp();
		Trader victim = trader(0);
		// 계정마다 5번 미만으로 틀려 계정 잠금을 피하는 공격이다.
		for (int i = 0; i < 20; i++) {
			login(i % 5 == 0 ? victim.loginId() : trader(0).loginId(), "wrong", attacker).andExpect(status().isUnauthorized());
		}
		login(victim.loginId(), PASSWORD, attacker).andExpect(status().isTooManyRequests())
			.andExpect(jsonPath("$.error.code").value("LOGIN_RATE_LIMITED"));
		login(victim.loginId(), PASSWORD, randomIp()).andExpect(status().isOk());
		assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_log WHERE ip = ? AND result = 'LOGIN_RATE_LIMITED'",
			Integer.class, attacker)).isOne();
	}

	@Test
	@DisplayName("성공한 로그인은 세지 않는다")
	void successesAreNotCounted() throws Exception {
		String ip = randomIp();
		Trader trader = trader(0);
		for (int i = 0; i < 25; i++) {
			login(trader.loginId(), PASSWORD, ip).andExpect(status().isOk());
		}
	}

	@Test
	@DisplayName("한 사용자가 주문 요청을 쏟아내면 순간 20건 뒤로는 초당 10건만 받고, 다른 사용자는 영향받지 않는다")
	void ordersPerUser() throws Exception {
		MockHttpSession flooder = session(trader(0).loginId());
		MockHttpSession other = session(trader(0).loginId());
		long start = System.nanoTime();
		int allowed = 0;
		int limited = 0;
		// 허용 다음에 처음 막힌 횟수. 요청 사이에 토큰이 다시 차면 막힘이 끊겼다 이어지므로 실행 속도에 따라 1보다 클 수 있다.
		int denialRuns = 0;
		boolean previousAllowed = true;
		MvcResult denied = null;
		for (int i = 0; i < 60; i++) {
			MvcResult result = cancel(flooder).andReturn();
			int status = result.getResponse().getStatus();
			if (status == 429) {
				if (previousAllowed) {
					denialRuns++;
				}
				denied = result;
				limited++;
				previousAllowed = false;
			} else {
				assertThat(status).isEqualTo(404);
				allowed++;
				previousAllowed = true;
			}
		}
		double seconds = (System.nanoTime() - start) / 1e9;
		assertThat(limited).isPositive();
		// 처음 20건과, 보내는 동안 다시 찬 만큼만 받는다.
		assertThat(allowed).isBetween(RateLimitFilter.ORDER_BURST,
			RateLimitFilter.ORDER_BURST + (int) Math.ceil(seconds * RateLimitFilter.ORDERS_PER_SECOND) + 1);
		assertThat(denied.getResponse().getHeader("Retry-After")).isEqualTo("1");
		assertThat(denied.getResponse().getContentAsString()).contains("ORDER_RATE_LIMITED");
		cancel(other).andExpect(status().isNotFound());
		// 연속으로 막힌 요청은 첫 번째만 감사 로그에 남긴다.
		assertThat(jdbc.queryForObject("""
			SELECT count(*) FROM audit_log a JOIN users u ON u.user_id = a.user_id
			 WHERE a.result = 'ORDER_RATE_LIMITED' AND u.login_id = ?
			""", Integer.class, flooder.getAttribute("loginId"))).isEqualTo(denialRuns);

		Thread.sleep(300);
		cancel(flooder).andExpect(status().isNotFound());
	}

	// 다른 테스트와 겹치지 않는 IP. 다른 테스트는 10.x 대역을 쓴다.
	private static String randomIp() {
		ThreadLocalRandom random = ThreadLocalRandom.current();
		return "172.20." + random.nextInt(256) + "." + random.nextInt(1, 255);
	}

	// 정해진 IP에서 로그인한다.
	private ResultActions login(String loginId, String password, String ip) throws Exception {
		return mockMvc.perform(post("/api/v1/auth/login").with(csrf()).with(request -> {
			request.setRemoteAddr(ip);
			return request;
		}).param("loginId", loginId).param("password", password));
	}

	// 로그인한 세션. 감사 로그를 찾으려고 아이디를 함께 둔다.
	private MockHttpSession session(String loginId) throws Exception {
		MockHttpSession session = new MockHttpSession();
		mockMvc.perform(post("/api/v1/auth/login").session(session).with(csrf()).param("loginId", loginId)
			.param("password", PASSWORD)).andExpect(status().isOk());
		session.setAttribute("loginId", loginId);
		return session;
	}

	// 없는 주문의 취소를 요청한다. 제한을 통과하면 404다.
	private ResultActions cancel(MockHttpSession session) throws Exception {
		return mockMvc.perform(delete("/api/v1/orders/999999999").session(session).with(csrf()));
	}
}
