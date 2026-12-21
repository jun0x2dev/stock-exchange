package com.exchange.domain.user.controller;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.exchange.domain.user.dto.ChangePhoneRequest;
import com.exchange.domain.user.dto.LoginUser;
import com.exchange.domain.user.dto.ProfileResponse;
import com.exchange.domain.user.service.ProfileService;
import com.exchange.global.response.ApiResponse;

import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;

/** 내 정보. 로그인 세션으로만 쓸 수 있다. */
@RestController
@RequestMapping("/api/v1/profile")
@RequiredArgsConstructor
public class ProfileController {

	private final ProfileService profileService;

	/** 내 정보를 가린 값으로 반환한다. */
	@GetMapping
	ApiResponse<ProfileResponse> profile(@AuthenticationPrincipal LoginUser user) {
		return ApiResponse.ok(profileService.profile(user.userId(), user.getUsername()));
	}

	/** 연락처를 바꾼다. */
	@PutMapping("/phone")
	ApiResponse<ProfileResponse> changePhone(@AuthenticationPrincipal LoginUser user,
			@Valid @RequestBody ChangePhoneRequest request) {
		return ApiResponse.ok(profileService.changePhone(user.userId(), user.getUsername(), request.phone()));
	}
}
