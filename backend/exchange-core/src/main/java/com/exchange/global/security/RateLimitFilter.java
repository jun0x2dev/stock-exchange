package com.exchange.global.security;

import java.io.IOException;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.http.MediaType;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

import com.exchange.domain.audit.service.AuditService;
import com.exchange.domain.user.dto.LoginUser;
import com.exchange.domain.user.service.LoginService;
import com.exchange.global.error.ErrorCode;
import com.exchange.global.response.ApiResponse;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import tools.jackson.databind.json.JsonMapper;

/**
 * 요청 폭주를 막는다. 로그인은 IP별 최근 실패 수로, 주문·정정·취소는 사용자별 토큰 버킷으로 제한한다.
 *
 * <p>세션과 API 키 인증이 끝난 뒤, 로그인 처리보다 앞에서 실행된다. 봇은 HTTP를 거치지 않으므로 제한받지 않는다.
 */
public class RateLimitFilter extends OncePerRequestFilter {

	/** 사용자마다 순간 20건까지, 이후 초당 10건까지 주문 요청을 받는다(프로젝트 정책). */
	static final int ORDER_BURST = 20;
	static final double ORDERS_PER_SECOND = 10;
	private static final Set<String> ORDER_METHODS = Set.of("POST", "PATCH", "DELETE");
	private static final int MAX_TRACKED_USERS = 10_000;

	private final LoginService loginService;
	private final AuditService auditService;
	private final JsonMapper jsonMapper;
	// ponytail: 메모리에 두므로 core가 하나일 때만 정확하다. core를 늘리면 Redis 같은 공유 저장소로 옮긴다.
	private final ConcurrentHashMap<Long, Bucket> buckets = new ConcurrentHashMap<>();

	/** 남은 요청 수, 마지막으로 계산한 시각(나노초), 직전 요청이 막혔는지. */
	private record Bucket(double tokens, long at, boolean limited) {
	}

	/** 로그인 실패 확인, 감사 로그, 응답 작성에 쓸 의존성을 받는다. */
	public RateLimitFilter(LoginService loginService, AuditService auditService, JsonMapper jsonMapper) {
		this.loginService = loginService;
		this.auditService = auditService;
		this.jsonMapper = jsonMapper;
	}

	@Override
	protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
			throws ServletException, IOException {
		String path = request.getRequestURI();
		if ("POST".equals(request.getMethod()) && "/api/v1/auth/login".equals(path)
				&& loginService.blockIfTooManyFailures(request.getRemoteAddr())) {
			fail(response, ErrorCode.LOGIN_RATE_LIMITED);
			return;
		}
		if (ORDER_METHODS.contains(request.getMethod()) && (path.equals("/api/v1/orders") || path.startsWith("/api/v1/orders/"))
				&& SecurityContextHolder.getContext().getAuthentication() instanceof Authentication authentication
				&& authentication.getPrincipal() instanceof LoginUser user && !take(user.userId(), System.nanoTime())) {
			response.setHeader("Retry-After", "1");
			fail(response, ErrorCode.ORDER_RATE_LIMITED);
			return;
		}
		chain.doFilter(request, response);
	}

	// 버킷에서 하나를 꺼낸다. 비었으면 false다. 연속으로 막힐 때는 첫 번째만 감사 로그에 남겨 폭주가 로그 폭주로 번지지 않게 한다.
	private boolean take(long userId, long now) {
		if (buckets.size() > MAX_TRACKED_USERS) {
			// 꽉 찰 만큼 쉬었던 버킷은 지워도 새로 만든 것과 같다.
			buckets.values().removeIf(bucket -> now - bucket.at() > (long) (ORDER_BURST / ORDERS_PER_SECOND * 1e9));
		}
		boolean[] firstDenial = { false };
		Bucket bucket = buckets.compute(userId, (id, old) -> {
			double tokens = old == null ? ORDER_BURST
				: Math.min(ORDER_BURST, old.tokens() + (now - old.at()) / 1e9 * ORDERS_PER_SECOND);
			if (tokens >= 1) {
				return new Bucket(tokens - 1, now, false);
			}
			firstDenial[0] = old == null || !old.limited();
			return new Bucket(tokens, now, true);
		});
		if (firstDenial[0]) {
			auditService.recordFailure("ORDER_REQUEST", ErrorCode.ORDER_RATE_LIMITED.name());
		}
		return !bucket.limited();
	}

	// 에러 코드를 공통 응답 형식으로 쓴다.
	private void fail(HttpServletResponse response, ErrorCode code) throws IOException {
		response.setStatus(code.getStatus().value());
		response.setContentType(MediaType.APPLICATION_JSON_VALUE);
		response.setCharacterEncoding("UTF-8");
		jsonMapper.writeValue(response.getWriter(), ApiResponse.fail(code));
	}
}
