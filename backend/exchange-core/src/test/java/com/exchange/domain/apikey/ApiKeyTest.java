package com.exchange.domain.apikey;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

import com.exchange.IntegrationTest;
import com.exchange.domain.user.dto.LoginUser;
import com.exchange.domain.user.entity.Role;

import tools.jackson.databind.json.JsonMapper;

/**
 * API 키 서명 인증을 공격자 입장에서 검증한다. 서명은 서버 코드를 쓰지 않고 명세대로 따로 계산한다:
 * HMAC-SHA256(비밀키, 메서드\n경로?쿼리\n시각\nnonce\nSHA-256(본문)).
 */
class ApiKeyTest extends IntegrationTest {

	private final JsonMapper json = JsonMapper.builder().build();
	private final Map<Long, String> secrets = new HashMap<>();

	/** 발급한 키. */
	private record Key(String keyId, String secret) {
	}

	/** 서명할 요청. */
	private record Signed(String method, String pathAndQuery, String body, long timestamp, String nonce) {
	}

	@Test
	@DisplayName("서명한 요청으로 세션과 CSRF 토큰 없이 조회하고 주문하며, 세션을 만들지 않는다")
	void signedRequestsWork() throws Exception {
		Trader trader = trader(1_000_000);
		Key key = issue(trader);
		MvcResult read = perform(key, signed("GET", "/api/v1/accounts", "")).andExpect(status().isOk())
			.andExpect(jsonPath("$.data[0].accountId").value(trader.accountId())).andReturn();
		// 인증 정보를 세션에 저장하지 않는다. MockMvc의 csrf() 도우미가 CSRF 토큰 저장소를 세션으로 바꿔 두므로
		// 세션 객체 자체는 생길 수 있다. 실제 서버에서 세션 쿠키가 없는 것은 E2E에서 확인한다.
		var session = read.getRequest().getSession(false);
		assertThat(session == null ? null : session.getAttribute("SPRING_SECURITY_CONTEXT")).isNull();
		assertThat(read.getResponse().getCookie("JSESSIONID")).isNull();

		String order = order(trader, stock());
		perform(key, signed("POST", "/api/v1/orders", order)).andExpect(status().isCreated())
			.andExpect(jsonPath("$.data.status").value("ACCEPTED"));
		perform(key, signed("GET", "/api/v1/orders?accountId=" + trader.accountId() + "&active=true", ""))
			.andExpect(status().isOk()).andExpect(jsonPath("$.data.items.length()").value(1));
	}

	@Test
	@DisplayName("본문, 경로, 쿼리, 메서드를 바꾸거나 다른 비밀키로 서명하면 거부한다")
	void rejectsTampering() throws Exception {
		Trader trader = trader(1_000_000);
		Key key = issue(trader);
		String symbol = stock();
		String order = order(trader, symbol);
		Signed original = signed("POST", "/api/v1/orders", order);
		// 서명은 그대로 두고 수량을 바꿔 보낸다.
		perform(key, original, original.body().replace("\"quantity\":1", "\"quantity\":100"), original.pathAndQuery(),
			"POST").andExpect(status().isUnauthorized()).andExpect(jsonPath("$.error.code").value("API_SIGNATURE_INVALID"));
		Signed read = signed("GET", "/api/v1/orders?accountId=" + trader.accountId(), "");
		perform(key, read, "", "/api/v1/orders?accountId=" + (trader.accountId() + 1), "GET")
			.andExpect(status().isUnauthorized());
		perform(key, read, "", read.pathAndQuery(), "DELETE").andExpect(status().isUnauthorized());
		perform(new Key(key.keyId(), "wrong-secret-wrong-secret-wrong-secret"), signed("GET", "/api/v1/accounts", ""))
			.andExpect(status().isUnauthorized()).andExpect(jsonPath("$.error.code").value("API_SIGNATURE_INVALID"));
		perform(new Key("ak_" + "0".repeat(30), key.secret()), signed("GET", "/api/v1/accounts", ""))
			.andExpect(status().isUnauthorized()).andExpect(jsonPath("$.error.code").value("API_SIGNATURE_INVALID"));
		assertThat(jdbc.queryForObject("SELECT count(*) FROM orders WHERE symbol = ?", Integer.class, symbol)).isZero();
		assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_log WHERE user_id = ? AND action = 'API_KEY_AUTH'",
			Integer.class, trader.userId())).isEqualTo(4);
	}

	@Test
	@DisplayName("같은 요청을 다시 보내거나 허용 시간 밖의 시각으로 서명하면 거부한다")
	void rejectsReplayAndStaleRequests() throws Exception {
		Trader trader = trader(1_000_000);
		Key key = issue(trader);
		Signed request = signed("POST", "/api/v1/orders", order(trader, stock()));
		perform(key, request).andExpect(status().isCreated());
		perform(key, request).andExpect(status().isUnauthorized())
			.andExpect(jsonPath("$.error.code").value("API_REQUEST_REPLAYED"));
		long now = now();
		for (long timestamp : new long[] { now - 60, now + 60 }) {
			perform(key, new Signed("GET", "/api/v1/accounts", "", timestamp, nonce())).andExpect(status().isUnauthorized())
				.andExpect(jsonPath("$.error.code").value("API_REQUEST_EXPIRED"));
		}
		assertThat(jdbc.queryForObject("SELECT count(*) FROM orders WHERE account_id = ?", Integer.class,
			trader.accountId())).isOne();
	}

	@Test
	@DisplayName("같은 서명 요청을 동시에 여러 번 보내도 한 번만 처리된다")
	void concurrentReplay() throws Exception {
		Trader trader = trader(1_000_000);
		Key key = issue(trader);
		Signed request = signed("POST", "/api/v1/orders", order(trader, stock()));
		AtomicInteger created = new AtomicInteger();
		List<Runnable> tasks = new ArrayList<>();
		for (int i = 0; i < 10; i++) {
			tasks.add(() -> {
				try {
					if (perform(key, request).andReturn().getResponse().getStatus() == 201) {
						created.incrementAndGet();
					}
				} catch (Exception e) {
					throw new IllegalStateException(e);
				}
			});
		}
		runConcurrently(tasks);
		assertThat(created).hasValue(1);
	}

	@Test
	@DisplayName("서명이 틀리면 세션이 있어도 거부하고, 관리 기능·키 관리·남의 계좌는 쓸 수 없다")
	void boundaries() throws Exception {
		Trader trader = trader(1_000_000);
		Key key = issue(trader);
		MockHttpSession session = login(trader.loginId());
		mockMvc.perform(signedRequest(new Key(key.keyId(), "wrong-secret-wrong-secret-wrong-secret"),
			signed("GET", "/api/v1/accounts", "")).session(session)).andExpect(status().isUnauthorized());
		for (String path : List.of("/api/v1/api-keys", "/api/v1/admin/fds-alerts", "/api/v1/auth/me")) {
			perform(key, signed("GET", path, "")).andExpect(status().isForbidden())
				.andExpect(jsonPath("$.error.code").value("API_KEY_NOT_ALLOWED"));
		}
		Trader victim = trader(1_000_000);
		perform(key, signed("GET", "/api/v1/accounts/" + victim.accountId(), "")).andExpect(status().isNotFound());
	}

	@Test
	@DisplayName("비밀키는 발급할 때만 보이고, 폐기한 키는 거부하며, 키는 고객만 5개까지 만든다")
	void lifecycle() throws Exception {
		Trader trader = trader(0);
		MockHttpSession session = login(trader.loginId());
		Key key = issue(session);
		mockMvc.perform(get("/api/v1/api-keys").session(session)).andExpect(status().isOk())
			.andExpect(jsonPath("$.data[0].keyId").value(key.keyId())).andExpect(jsonPath("$.data[0].secret").doesNotExist());
		mockMvc.perform(delete("/api/v1/api-keys/" + key.keyId()).session(session).with(csrf())).andExpect(status().isOk());
		perform(key, signed("GET", "/api/v1/accounts", "")).andExpect(status().isUnauthorized());
		mockMvc.perform(delete("/api/v1/api-keys/" + key.keyId()).session(session).with(csrf()))
			.andExpect(status().isNotFound());

		for (int i = 0; i < 5; i++) {
			issue(session);
		}
		mockMvc.perform(post("/api/v1/api-keys").session(session).with(csrf()).header("X-Totp-Code", code(session)))
			.andExpect(status().isConflict())
			.andExpect(jsonPath("$.error.code").value("API_KEY_LIMIT"));
		mockMvc.perform(post("/api/v1/api-keys").session(login(user(Role.OPERATOR).getLoginId())).with(csrf()))
			.andExpect(status().isForbidden());
		// 다른 사람의 키는 폐기할 수 없다.
		mockMvc.perform(delete("/api/v1/api-keys/" + issue(trader(0)).keyId()).session(session).with(csrf()))
			.andExpect(status().isNotFound());
	}

	@Test
	@DisplayName("허용 시간이 지난 nonce는 지워도 다시 쓸 수 없다")
	void expiredNoncesAreCleaned() throws Exception {
		Trader trader = trader(0);
		Key key = issue(trader);
		Signed request = signed("GET", "/api/v1/accounts", "");
		perform(key, request).andExpect(status().isOk());
		jdbc.update("UPDATE api_nonce SET signed_at = signed_at - interval '2 minutes' WHERE key_id = ?", key.keyId());
		jdbc.update("DELETE FROM api_nonce WHERE signed_at < clock_timestamp() - interval '60 seconds'");
		assertThat(jdbc.queryForObject("SELECT count(*) FROM api_nonce WHERE key_id = ?", Integer.class, key.keyId()))
			.isZero();
		// 지워진 nonce라도 그 서명 시각은 이미 허용 시간 밖이다.
		perform(key, new Signed(request.method(), request.pathAndQuery(), "", request.timestamp() - 120, request.nonce()))
			.andExpect(status().isUnauthorized()).andExpect(jsonPath("$.error.code").value("API_REQUEST_EXPIRED"));
	}

	// 키를 발급한다.
	private Key issue(Trader trader) throws Exception {
		return issue(login(trader.loginId()));
	}

	// 세션으로 키를 발급한다.
	private Key issue(MockHttpSession session) throws Exception {
		String body = mockMvc.perform(post("/api/v1/api-keys").session(session).with(csrf()).header("X-Totp-Code", code(session)))
			.andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
		var data = json.readTree(body).get("data");
		return new Key(data.get("keyId").asString(), data.get("secret").asString());
	}

	// 세션 사용자의 지금 인증 코드. 처음이면 2단계 인증을 등록한다.
	private String code(MockHttpSession session) {
		long userId = ((LoginUser) ((SecurityContext)
			session.getAttribute("SPRING_SECURITY_CONTEXT")).getAuthentication().getPrincipal()).userId();
		String secret = secrets.computeIfAbsent(userId, this::enrollTotp);
		return totpCode(userId, secret);
	}

	// 로그인한 세션.
	private MockHttpSession login(String loginId) throws Exception {
		MockHttpSession session = new MockHttpSession();
		mockMvc.perform(post("/api/v1/auth/login").session(session).with(csrf()).param("loginId", loginId)
			.param("password", PASSWORD)).andExpect(status().isOk());
		return session;
	}

	// 지금(DB 시계) 서명한 요청.
	private Signed signed(String method, String pathAndQuery, String body) {
		return new Signed(method, pathAndQuery, body, now(), nonce());
	}

	// 서명한 대로 보낸다.
	private ResultActions perform(Key key, Signed signed) throws Exception {
		return perform(key, signed, signed.body(), signed.pathAndQuery(), signed.method());
	}

	// 서명과 다른 내용으로 보낼 수 있다.
	private ResultActions perform(Key key, Signed signed, String body, String pathAndQuery, String method)
			throws Exception {
		return mockMvc.perform(signedRequest(key, signed, body, pathAndQuery, method));
	}

	// 서명 헤더를 붙인 요청.
	private MockHttpServletRequestBuilder signedRequest(Key key, Signed signed) {
		return signedRequest(key, signed, signed.body(), signed.pathAndQuery(), signed.method());
	}

	// 서명 헤더와 본문을 붙인 요청. 서명 대상과 실제로 보내는 내용을 다르게 할 수 있다.
	private MockHttpServletRequestBuilder signedRequest(Key key, Signed signed, String body, String pathAndQuery,
			String method) {
		MockHttpServletRequestBuilder builder = MockMvcRequestBuilders.request(method, URI.create(pathAndQuery))
			.header("X-Api-Key", key.keyId()).header("X-Timestamp", String.valueOf(signed.timestamp()))
			.header("X-Nonce", signed.nonce()).header("X-Signature", signature(key, signed));
		// 멱등키는 서명 대상이 아니다. 같은 nonce로 다시 보낼 수 없으므로 바꿔 보내도 재전송이 되지 않는다.
		return body.isEmpty() ? builder
			: builder.header("Idempotency-Key", "k-" + signed.nonce()).contentType(MediaType.APPLICATION_JSON).content(body);
	}

	// 명세대로 서명을 계산한다.
	private static String signature(Key key, Signed signed) {
		try {
			String bodyHash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
				.digest(signed.body().getBytes(StandardCharsets.UTF_8)));
			String canonical = String.join("\n", signed.method(), signed.pathAndQuery(),
				String.valueOf(signed.timestamp()), signed.nonce(), bodyHash);
			Mac mac = Mac.getInstance("HmacSHA256");
			mac.init(new SecretKeySpec(key.secret().getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
			return HexFormat.of().formatHex(mac.doFinal(canonical.getBytes(StandardCharsets.UTF_8)));
		} catch (Exception e) {
			throw new IllegalStateException(e);
		}
	}

	// 주문 본문.
	private static String order(Trader trader, String symbol) {
		return "{\"accountId\":%d,\"symbol\":\"%s\",\"side\":\"BUY\",\"orderType\":\"LIMIT\",\"price\":70000,\"quantity\":1}"
			.formatted(trader.accountId(), symbol);
	}

	// 새 nonce.
	private static String nonce() {
		return UUID.randomUUID().toString().replace("-", "");
	}

	// DB 시계의 지금(초).
	private long now() {
		return jdbc.queryForObject("SELECT CAST(EXTRACT(EPOCH FROM clock_timestamp()) AS bigint)", Long.class);
	}
}
