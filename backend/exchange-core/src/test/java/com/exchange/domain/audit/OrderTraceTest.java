package com.exchange.domain.audit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import com.exchange.IntegrationTest;
import com.exchange.engine.Side;

/** 위협 모델의 부인: "내가 낸 주문이 아니다"에 답할 수 있도록 주문 1건의 이력을 끝까지 따라간다. */
class OrderTraceTest extends IntegrationTest {

	@Test
	@DisplayName("주문 1건을 누가 어느 IP에서 냈는지, 무엇이 체결되고 돈이 어떻게 움직였는지 끝까지 추적하고, 남의 시도도 남는다")
	void traceOneOrder() throws Exception {
		String symbol = stock();
		Trader seller = trader(0);
		giveStock(seller, symbol, 1);
		place(seller, symbol, Side.SELL, 71_000, 1);
		Trader buyer = trader(1_000_000);
		RequestPostProcessor buyerIp = from("10.10.0.7");
		MockHttpSession session = login(buyer.loginId(), buyerIp);

		mockMvc.perform(post("/api/v1/orders").session(session).with(csrf()).with(buyerIp)
			.header("Idempotency-Key", key()).contentType(MediaType.APPLICATION_JSON)
			.content("{\"accountId\":%d,\"symbol\":\"%s\",\"side\":\"BUY\",\"orderType\":\"LIMIT\",\"price\":71000,\"quantity\":1}"
				.formatted(buyer.accountId(), symbol)))
			.andExpect(status().isCreated());
		awaitProcessed(symbol);
		long orderId = jdbc.queryForObject("SELECT order_id FROM orders WHERE account_id = ?", Long.class, buyer.accountId());

		// 누가, 어디서: 감사 로그의 행위자와 IP는 서버가 세션과 접속 정보에서 채운다.
		assertThat(jdbc.queryForObject("SELECT user_id || ' ' || ip FROM audit_log WHERE action = 'PLACE_ORDER' AND target = ?",
			String.class, "order=" + orderId)).isEqualTo(buyer.userId() + " 10.10.0.7");
		// 무엇이 체결됐고 돈이 어떻게 움직였는지: 주문 → 체결 → 원장이 이어진다.
		long executionId = jdbc.queryForObject("SELECT execution_id FROM execution WHERE buy_order_id = ?", Long.class, orderId);
		assertThat(jdbc.queryForList("""
			SELECT type || ' ' || ref_type FROM cash_ledger WHERE account_id = ?
			   AND ((ref_type = 'ORDER' AND ref_id = ?) OR (ref_type = 'EXECUTION' AND ref_id = ?)) ORDER BY ledger_id
			""", String.class, buyer.accountId(), orderId, executionId)).containsExactly("RESERVE ORDER", "BUY EXECUTION",
			"FEE EXECUTION");

		// 다른 사람이 이 주문을 취소하려 한 시도도 그 사람과 IP로 남는다.
		Trader intruder = trader(0);
		RequestPostProcessor intruderIp = from("10.10.0.99");
		mockMvc.perform(delete("/api/v1/orders/" + orderId).session(login(intruder.loginId(), intruderIp)).with(csrf())
			.with(intruderIp)).andExpect(status().isNotFound());
		assertThat(jdbc.queryForObject("SELECT ip FROM audit_log WHERE user_id = ? AND action LIKE 'DELETE /api/v1/orders/%'",
			String.class, intruder.userId())).isEqualTo("10.10.0.99");

		// 남긴 기록은 해시 체인에 들어가 나중에 고치면 검증에서 드러난다.
		await(() -> jdbc.queryForObject("""
			SELECT count(*) = 0 FROM audit_log a WHERE a.user_id IN (?, ?)
			   AND NOT EXISTS (SELECT 1 FROM audit_chain c WHERE c.audit_id = a.audit_id)
			""", Boolean.class, buyer.userId(), intruder.userId()));
		assertInvariants();
	}

	// 요청의 접속 IP를 정한다.
	private static RequestPostProcessor from(String ip) {
		return request -> {
			request.setRemoteAddr(ip);
			return request;
		};
	}

	// 정해진 IP에서 로그인한 세션.
	private MockHttpSession login(String loginId, RequestPostProcessor ip) throws Exception {
		MockHttpSession session = new MockHttpSession();
		mockMvc.perform(post("/api/v1/auth/login").session(session).with(csrf()).with(ip).param("loginId", loginId)
			.param("password", PASSWORD)).andExpect(status().isOk());
		return session;
	}
}
