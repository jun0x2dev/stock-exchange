package com.exchange.domain.apikey.controller;

import java.util.List;

import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.exchange.domain.apikey.dto.ApiKeyResponse;
import com.exchange.domain.apikey.dto.IssuedApiKey;
import com.exchange.domain.apikey.service.ApiKeyService;
import com.exchange.domain.user.dto.LoginUser;
import com.exchange.global.response.ApiResponse;

import lombok.RequiredArgsConstructor;

/** API 키 관리. 로그인 세션으로만 쓸 수 있고, API 키로는 키를 만들거나 지울 수 없다. */
@RestController
@RequestMapping("/api/v1/api-keys")
@RequiredArgsConstructor
public class ApiKeyController {

	private final ApiKeyService apiKeyService;

	/** 2단계 인증 코드를 받아 키를 발급한다. 비밀키는 이 응답에서만 볼 수 있다. */
	@PostMapping
	@ResponseStatus(HttpStatus.CREATED)
	ApiResponse<IssuedApiKey> issue(@AuthenticationPrincipal LoginUser user,
			@RequestHeader(name = "X-Totp-Code", required = false) String totpCode) {
		return ApiResponse.ok(apiKeyService.issue(user.userId(), totpCode));
	}

	/** 내 키 목록. */
	@GetMapping
	ApiResponse<List<ApiKeyResponse>> mine(@AuthenticationPrincipal LoginUser user) {
		return ApiResponse.ok(apiKeyService.findMine(user.userId()));
	}

	/** 키를 폐기한다. */
	@DeleteMapping("/{keyId}")
	ApiResponse<Void> revoke(@AuthenticationPrincipal LoginUser user, @PathVariable String keyId) {
		apiKeyService.revoke(user.userId(), keyId);
		return ApiResponse.ok(null);
	}
}
