package com.exchange.domain.user.dto;

/** 내 정보. 연락처는 가린 값만 내보낸다(예: 010-****-5678). 등록하지 않았으면 null이다. */
public record ProfileResponse(String loginId, String maskedPhone) {
}
