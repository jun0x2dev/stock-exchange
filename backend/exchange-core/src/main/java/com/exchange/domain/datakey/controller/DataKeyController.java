package com.exchange.domain.datakey.controller;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.exchange.domain.datakey.dto.DataKeyStatus;
import com.exchange.domain.datakey.service.DataKeyService;
import com.exchange.global.response.ApiResponse;

import lombok.RequiredArgsConstructor;

/** 데이터 키 사용 현황. 옛 키를 지워도 되는지 운영자와 감사 담당자가 확인한다. */
@RestController
@RequestMapping("/api/v1/admin/data-keys")
@RequiredArgsConstructor
public class DataKeyController {

	private final DataKeyService dataKeyService;

	/** 종류·키 버전별 값의 수와 아직 옮기지 않은 값의 수. */
	@GetMapping
	ApiResponse<DataKeyStatus> status() {
		return ApiResponse.ok(dataKeyService.status());
	}
}
