package com.exchange.domain.apikey.filter;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

import com.exchange.domain.apikey.exception.ApiKeyException;
import com.exchange.domain.apikey.service.ApiKeyService;
import com.exchange.domain.user.dto.LoginUser;
import com.exchange.global.error.ErrorCode;
import com.exchange.global.response.ApiResponse;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@code X-Api-Key} 헤더가 있는 요청을 서명으로 인증한다. 헤더가 없으면 세션 인증에 맡긴다.
 *
 * <p>헤더가 있는데 서명이 맞지 않으면 세션 쿠키가 있어도 거부한다. 세션으로 넘어가면 서명을 우회할 수 있다.
 * 인증 정보는 이 요청에만 두고 세션에 저장하지 않는다. 관리 기능, 키 관리, 2단계 인증, 내 정보, 로그인은 API 키로 쓸 수 없다.
 */
public class ApiKeyAuthenticationFilter extends OncePerRequestFilter {

	/** 키 ID 헤더. */
	public static final String KEY_HEADER = "X-Api-Key";

	private static final int MAX_BODY_BYTES = 64 * 1024;

	private final ApiKeyService apiKeyService;
	private final JsonMapper jsonMapper;

	/** 인증 서비스와 응답 변환기를 받는다. */
	public ApiKeyAuthenticationFilter(ApiKeyService apiKeyService, JsonMapper jsonMapper) {
		this.apiKeyService = apiKeyService;
		this.jsonMapper = jsonMapper;
	}

	@Override
	protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
			throws ServletException, IOException {
		String keyId = request.getHeader(KEY_HEADER);
		if (keyId == null) {
			chain.doFilter(request, response);
			return;
		}
		String path = request.getRequestURI();
		if (!path.startsWith("/api/v1/") || path.startsWith("/api/v1/admin/") || path.startsWith("/api/v1/auth/")
				|| path.startsWith("/api/v1/api-keys") || path.startsWith("/api/v1/totp")
				|| path.startsWith("/api/v1/profile")) {
			fail(response, ErrorCode.API_KEY_NOT_ALLOWED);
			return;
		}
		byte[] body = request.getInputStream().readNBytes(MAX_BODY_BYTES + 1);
		if (body.length > MAX_BODY_BYTES) {
			fail(response, ErrorCode.INVALID_REQUEST);
			return;
		}
		String pathAndQuery = request.getQueryString() == null ? path : path + "?" + request.getQueryString();
		LoginUser user;
		try {
			user = apiKeyService.authenticate(keyId, request.getHeader("X-Timestamp"), request.getHeader("X-Nonce"),
				request.getHeader("X-Signature"), request.getMethod(), pathAndQuery, body);
		} catch (ApiKeyException e) {
			fail(response, e.getErrorCode());
			return;
		}
		SecurityContext context = SecurityContextHolder.createEmptyContext();
		context.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(user, null, user.getAuthorities()));
		SecurityContextHolder.setContext(context);
		try {
			chain.doFilter(new CachedBodyRequest(request, body), response);
		} finally {
			SecurityContextHolder.clearContext();
		}
	}

	// 에러 코드를 공통 응답 형식으로 쓴다.
	private void fail(HttpServletResponse response, ErrorCode code) throws IOException {
		response.setStatus(code.getStatus().value());
		response.setContentType(MediaType.APPLICATION_JSON_VALUE);
		response.setCharacterEncoding("UTF-8");
		jsonMapper.writeValue(response.getWriter(), ApiResponse.fail(code));
	}

	/** 서명을 확인하려고 읽은 본문을 컨트롤러가 다시 읽을 수 있게 한다. */
	private static final class CachedBodyRequest extends HttpServletRequestWrapper {

		private final byte[] body;

		// 읽어 둔 본문으로 요청을 감싼다.
		private CachedBodyRequest(HttpServletRequest request, byte[] body) {
			super(request);
			this.body = body;
		}

		@Override
		public ServletInputStream getInputStream() {
			ByteArrayInputStream in = new ByteArrayInputStream(body);
			return new ServletInputStream() {
				@Override
				public int read() {
					return in.read();
				}

				@Override
				public boolean isFinished() {
					return in.available() == 0;
				}

				@Override
				public boolean isReady() {
					return true;
				}

				@Override
				public void setReadListener(ReadListener listener) {
					throw new UnsupportedOperationException();
				}
			};
		}

		@Override
		public BufferedReader getReader() {
			return new BufferedReader(new InputStreamReader(getInputStream(), StandardCharsets.UTF_8));
		}
	}
}
