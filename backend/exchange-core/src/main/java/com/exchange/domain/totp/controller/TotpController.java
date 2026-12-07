package com.exchange.domain.totp.controller;

import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.exchange.domain.totp.dto.TotpCodeRequest;
import com.exchange.domain.totp.dto.TotpEnrollment;
import com.exchange.domain.totp.dto.TotpStatus;
import com.exchange.domain.totp.service.TotpService;
import com.exchange.domain.user.dto.LoginUser;
import com.exchange.global.response.ApiResponse;

import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;

/** 2단계 인증 등록. 로그인 세션으로만 쓸 수 있다. */
@RestController
@RequestMapping("/api/v1/totp")
@RequiredArgsConstructor
public class TotpController {

	private final TotpService totpService;

	/** 등록 상태. */
	@GetMapping
	ApiResponse<TotpStatus> status(@AuthenticationPrincipal LoginUser user) {
		return ApiResponse.ok(totpService.status(user.userId()));
	}

	/** 등록을 시작한다. 비밀값은 이 응답에서만 볼 수 있다. */
	@PostMapping
	@ResponseStatus(HttpStatus.CREATED)
	ApiResponse<TotpEnrollment> enroll(@AuthenticationPrincipal LoginUser user) {
		return ApiResponse.ok(totpService.enroll(user.userId(), user.getUsername()));
	}

	/** 인증 앱의 코드로 등록을 마친다. */
	@PostMapping("/confirmation")
	ApiResponse<TotpStatus> confirm(@AuthenticationPrincipal LoginUser user, @Valid @RequestBody TotpCodeRequest request) {
		totpService.confirm(user.userId(), request.code());
		return ApiResponse.ok(new TotpStatus(true));
	}
}
