package com.exchange.domain.user.service;

import com.exchange.domain.user.dto.ProfileResponse;

/** 내 정보. 개인정보는 암호화해 저장하고, 밖으로는 가린 값만 내보낸다. */
public interface ProfileService {

	/** 내 정보를 가린 값으로 반환한다. */
	ProfileResponse profile(long userId, String loginId);

	/** 연락처를 현재 데이터 키로 암호화해 저장하고, 가린 값을 반환한다. */
	ProfileResponse changePhone(long userId, String loginId, String phone);
}
