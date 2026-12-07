package com.exchange.domain.totp.dto;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;

/** 인증 앱이 보여 주는 6자리 코드. */
public record TotpCodeRequest(@NotNull @Pattern(regexp = "\\d{6}") String code) {
}
