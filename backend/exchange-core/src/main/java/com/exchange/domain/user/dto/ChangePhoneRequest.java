package com.exchange.domain.user.dto;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;

/** 새 연락처. 휴대전화 번호 형식만 받는다(가상 데이터만 쓴다). */
public record ChangePhoneRequest(@NotNull @Pattern(regexp = "01[016789]-?\\d{3,4}-?\\d{4}") String phone) {
}
