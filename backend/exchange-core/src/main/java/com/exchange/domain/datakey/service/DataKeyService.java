package com.exchange.domain.datakey.service;

import com.exchange.domain.datakey.dto.DataKeyStatus;

/** 데이터 키 교체. 옛 키로 암호화한 값을 현재 키로 다시 암호화한다. */
public interface DataKeyService {

	/** 종류·키 버전별 값의 수. */
	DataKeyStatus status();

	/** 옛 키로 암호화한 값을 종류마다 최대 {@code limit}개씩 현재 키로 다시 암호화하고, 바꾼 수를 반환한다. */
	int rotate(int limit);

	/** DB에 남은 값의 키 버전이 모두 설정에 있는지 확인한다. 없으면 그 값을 읽을 수 없으므로 예외를 던진다. */
	void checkKeysPresent();
}
