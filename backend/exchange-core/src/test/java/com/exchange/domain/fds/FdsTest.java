package com.exchange.domain.fds;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockHttpSession;

import com.exchange.IntegrationTest;
import com.exchange.domain.fds.service.FdsService;
import com.exchange.domain.order.dto.OrderResponse;
import com.exchange.domain.user.entity.Role;
import com.exchange.engine.Side;

/** 허수성 호가 규칙이 스푸핑은 잡고, 비슷해 보이는 정상 거래는 잡지 않는지 검증한다. */
class FdsTest extends IntegrationTest {

	@Autowired
	private FdsService fdsService;

	private String symbol;
	private Trader market;
	private Trader suspect;

	// 다른 사람들의 보통 주문(10주)으로 호가창을 만든다. 매수 70,900원, 매도 71,100원이 최우선이다.
	@BeforeEach
	void market() {
		symbol = stock();
		market = trader(300_000_000);
		giveStock(market, symbol, 1_000);
		for (int i = 0; i < 5; i++) {
			place(market, symbol, Side.BUY, 70_900 - i * 100, 10);
			place(market, symbol, Side.SELL, 71_100 + i * 100, 10);
		}
		suspect = trader(500_000_000);
		giveStock(suspect, symbol, 5_000);
		awaitProcessed(symbol);
	}

	@Test
	@DisplayName("큰 매수 주문으로 호가를 두껍게 보인 뒤 매도로 체결하고 바로 취소하면 경보한다")
	void detectsSpoofing() {
		OrderResponse fake = place(suspect, symbol, Side.BUY, 70_800, 1_000);
		awaitProcessed(symbol);
		place(suspect, symbol, Side.SELL, 70_900, 3);
		cancel(fake);

		assertThat(fdsService.detect()).isPositive();
		assertThat(alerts()).containsExactly("SPOOFING order=" + fake.orderId());
		assertThat(jdbc.queryForObject("SELECT evidence FROM fds_alert WHERE order_id = ?", String.class, fake.orderId()))
			.contains("매수 1000주", "같은 쪽 잔량의 95%", "반대편 3주 체결");
		// 다시 검사해도 같은 주문은 한 번만 경보한다.
		fdsService.detect();
		assertThat(alerts()).hasSize(1);
		assertInvariants();
	}

	@Test
	@DisplayName("매도 쪽으로 해도 잡는다")
	void detectsSellSide() {
		OrderResponse fake = place(suspect, symbol, Side.SELL, 71_200, 1_000);
		awaitProcessed(symbol);
		place(suspect, symbol, Side.BUY, 71_100, 3);
		cancel(fake);
		fdsService.detect();
		assertThat(alerts()).containsExactly("SPOOFING order=" + fake.orderId());
	}

	@Test
	@DisplayName("큰 주문을 냈다가 거래 없이 취소하는 것만으로는 경보하지 않는다")
	void ignoresLargeCancelWithoutTrade() {
		cancel(place(suspect, symbol, Side.BUY, 70_000, 1_000));
		fdsService.detect();
		assertThat(alerts()).isEmpty();
	}

	@Test
	@DisplayName("큰 주문이라도 같은 쪽에 이미 더 큰 잔량이 있었으면 경보하지 않는다")
	void ignoresWhenBookIsAlreadyDeep() {
		place(market, symbol, Side.BUY, 70_700, 2_000);
		awaitProcessed(symbol);
		OrderResponse order = place(suspect, symbol, Side.BUY, 70_800, 1_000);
		awaitProcessed(symbol);
		place(suspect, symbol, Side.SELL, 70_900, 3);
		cancel(order);
		fdsService.detect();
		assertThat(alerts()).isEmpty();
	}

	@Test
	@DisplayName("보통 크기의 주문을 취소하고 반대편에서 거래하는 것은 경보하지 않는다")
	void ignoresNormalSizedCancel() {
		OrderResponse order = place(suspect, symbol, Side.BUY, 70_800, 20);
		awaitProcessed(symbol);
		place(suspect, symbol, Side.SELL, 70_900, 3);
		cancel(order);
		fdsService.detect();
		assertThat(alerts()).isEmpty();
	}

	@Test
	@DisplayName("시장 조성자처럼 거둔 호가보다 반대편에서 더 많이 거래했으면 경보하지 않는다")
	void ignoresMarketMaker() {
		OrderResponse quote = place(suspect, symbol, Side.BUY, 70_800, 60);
		awaitProcessed(symbol);
		// 반대편의 보통 주문 다섯 개(50주)를 모두 받아 거둔 호가(60주)와 비슷한 양을 거래한다.
		place(suspect, symbol, Side.SELL, 70_500, 50);
		cancel(quote);
		fdsService.detect();
		assertThat(alerts()).isEmpty();
	}

	@Test
	@DisplayName("오래 둔 뒤 취소했거나 대부분 체결된 큰 주문은 경보하지 않는다")
	void ignoresLongLivedOrFilled() {
		OrderResponse old = place(suspect, symbol, Side.BUY, 70_800, 1_000);
		awaitProcessed(symbol);
		place(suspect, symbol, Side.SELL, 70_900, 3);
		// 주문이 1분 전에 들어온 것으로 만든다.
		jdbc.update("UPDATE orders SET created_at = created_at - interval '1 minute' WHERE order_id = ?", old.orderId());
		cancel(old);

		OrderResponse filled = place(suspect, symbol, Side.SELL, 71_300, 100);
		place(market, symbol, Side.BUY, 71_300, 95);
		awaitProcessed(symbol);
		place(suspect, symbol, Side.BUY, 70_900, 3);
		cancel(filled);

		fdsService.detect();
		assertThat(alerts()).isEmpty();
	}

	@Test
	@DisplayName("가짜 주문을 여러 호가에 쪼개 내도 묶어서 잡는다")
	void detectsLayering() {
		List<OrderResponse> layers = List.of(place(suspect, symbol, Side.BUY, 70_800, 200),
			place(suspect, symbol, Side.BUY, 70_700, 200), place(suspect, symbol, Side.BUY, 70_600, 200));
		awaitProcessed(symbol);
		place(suspect, symbol, Side.SELL, 70_900, 3);
		layers.forEach(this::cancel);
		fdsService.detect();
		assertThat(alerts()).hasSize(3);
		assertThat(jdbc.queryForObject("SELECT evidence FROM fds_alert WHERE order_id = ?", String.class,
			layers.getFirst().orderId())).contains("같은 쪽 주문 3개 합계 600주");
	}

	@Test
	@DisplayName("양쪽에 비슷한 양을 거는 시장 조성자는 한쪽 호가를 거두고 반대편에서 거래해도 경보하지 않는다")
	void ignoresTwoSidedQuotes() {
		place(suspect, symbol, Side.SELL, 71_600, 600);
		OrderResponse bid = place(suspect, symbol, Side.BUY, 70_800, 600);
		awaitProcessed(symbol);
		place(suspect, symbol, Side.SELL, 70_900, 3);
		cancel(bid);
		fdsService.detect();
		assertThat(alerts()).isEmpty();
	}

	@Test
	@DisplayName("두 계좌가 같은 가격·수량으로 거의 동시에 서로 사고팔기를 반복하면 통정매매로 경보한다")
	void detectsMatchedTrades() {
		Trader partner = trader(500_000_000);
		giveStock(partner, symbol, 5_000);
		for (int i = 0; i < 3; i++) {
			Trader seller = i % 2 == 0 ? suspect : partner;
			Trader buyer = i % 2 == 0 ? partner : suspect;
			place(seller, symbol, Side.SELL, 71_000, 50);
			place(buyer, symbol, Side.BUY, 71_000, 50);
			awaitProcessed(symbol);
		}
		fdsService.detect();
		assertThat(alerts()).containsExactly("MATCHED_TRADE order=-");
		assertThat(jdbc.queryForObject("SELECT evidence FROM fds_alert WHERE symbol = ?", String.class, symbol))
			.contains("3번 체결(합계 150주");
		fdsService.detect();
		assertThat(alerts()).hasSize(1);
	}

	@Test
	@DisplayName("수량이 다르거나 시간 차가 크거나 횟수가 적으면 통정매매로 보지 않는다")
	void ignoresOrdinaryTrades() {
		Trader partner = trader(500_000_000);
		giveStock(partner, symbol, 5_000);
		// 수량이 다르다.
		place(suspect, symbol, Side.SELL, 71_000, 50);
		place(partner, symbol, Side.BUY, 71_000, 40);
		awaitProcessed(symbol);
		// 같은 수량이지만 매도가 1분 전에 나왔다.
		OrderResponse early = place(suspect, symbol, Side.SELL, 71_000, 30);
		jdbc.update("UPDATE orders SET created_at = created_at - interval '1 minute' WHERE order_id = ?", early.orderId());
		place(partner, symbol, Side.BUY, 71_000, 30);
		awaitProcessed(symbol);
		// 조건에 맞는 체결은 두 번뿐이다.
		for (int i = 0; i < 2; i++) {
			place(suspect, symbol, Side.SELL, 71_000, 20);
			place(partner, symbol, Side.BUY, 71_000, 20);
			awaitProcessed(symbol);
		}
		fdsService.detect();
		assertThat(alerts()).isEmpty();
	}

	@Test
	@DisplayName("한 IP에서 여러 계정으로 실패하면 IP를, 연속 실패 직후 성공하면 그 계정을 경보한다")
	void detectsLoginAttacks() throws Exception {
		String attacker = "10.9." + (System.nanoTime() % 200) + "." + (System.nanoTime() % 250 + 1);
		for (int i = 0; i < 3; i++) {
			login(trader(0).loginId(), "wrong", attacker);
		}
		Trader victim = trader(0);
		String other = "10.8." + (System.nanoTime() % 200) + ".1";
		for (int i = 0; i < 3; i++) {
			login(victim.loginId(), "wrong", other);
		}
		login(victim.loginId(), PASSWORD, other);
		fdsService.detect();
		assertThat(jdbc.queryForList("SELECT evidence FROM fds_alert WHERE rule = 'LOGIN_ATTACK' AND ip = ?", String.class,
			attacker)).singleElement().asString().contains("대상 계정 3개");
		assertThat(jdbc.queryForList("SELECT evidence FROM fds_alert WHERE rule = 'LOGIN_ATTACK' AND account_id = ?",
			String.class, victim.accountId())).containsExactly("로그인 실패 3번 직후 성공");
	}

	@Test
	@DisplayName("두 번 틀린 뒤의 성공이나 서로 다른 IP의 실패는 경보하지 않는다")
	void ignoresOrdinaryLoginMistakes() throws Exception {
		Trader user = trader(0);
		String ip = "10.7." + (System.nanoTime() % 200) + ".1";
		login(user.loginId(), "wrong", ip);
		login(user.loginId(), "wrong", ip);
		login(user.loginId(), PASSWORD, ip);
		for (int i = 0; i < 3; i++) {
			login(trader(0).loginId(), "wrong", "10.6." + (System.nanoTime() % 200) + "." + (i + 1));
		}
		fdsService.detect();
		assertThat(jdbc.queryForObject("SELECT count(*) FROM fds_alert WHERE account_id = ? OR ip LIKE '10.7.%' OR ip LIKE '10.6.%'",
			Integer.class, user.accountId())).isZero();
	}

	@Test
	@DisplayName("경보는 고치거나 지울 수 없고, 직원만 볼 수 있다")
	void alertsAreProtected() throws Exception {
		OrderResponse fake = place(suspect, symbol, Side.BUY, 70_800, 1_000);
		awaitProcessed(symbol);
		place(suspect, symbol, Side.SELL, 70_900, 3);
		cancel(fake);
		fdsService.detect();
		for (String sql : List.of("UPDATE fds_alert SET evidence = ''", "DELETE FROM fds_alert")) {
			assertThatThrownBy(() -> jdbc.execute(sql)).hasMessageContaining("append-only");
		}
		mockMvc.perform(get("/api/v1/admin/fds-alerts").session(session(Role.CUSTOMER))).andExpect(status().isForbidden());
		mockMvc.perform(get("/api/v1/admin/fds-alerts?size=100").session(session(Role.AUDITOR)))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.data.items[?(@.orderId == %d)].owner".formatted(fake.orderId()))
				.value(suspect.loginId()));
	}

	// 이 테스트의 종목에서 나온 경보.
	private List<String> alerts() {
		return jdbc.queryForList("SELECT rule || ' order=' || coalesce(order_id::text, '-') FROM fds_alert WHERE symbol = ? ORDER BY alert_id",
			String.class, symbol);
	}

	// 엔진이 앞선 명령을 처리한 뒤 취소하고, 취소까지 처리되길 기다린다.
	private void cancel(OrderResponse order) {
		awaitProcessed(symbol);
		orderService.cancel(suspect.userId(), order.orderId());
		awaitProcessed(symbol);
	}

	// 주어진 IP에서 로그인을 시도한다.
	private void login(String loginId, String password, String ip) throws Exception {
		mockMvc.perform(post("/api/v1/auth/login").with(csrf()).with(request -> {
			request.setRemoteAddr(ip);
			return request;
		}).param("loginId", loginId).param("password", password));
	}

	// 역할을 가진 사용자로 로그인한 세션을 만든다.
	private MockHttpSession session(Role role) throws Exception {
		MockHttpSession session = new MockHttpSession();
		mockMvc.perform(post("/api/v1/auth/login").session(session).with(csrf())
			.param("loginId", user(role).getLoginId()).param("password", PASSWORD)).andExpect(status().isOk());
		return session;
	}
}
