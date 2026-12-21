package com.exchange.domain.datakey.dto;

import java.util.List;

/**
 * 데이터 키 사용 현황. {@code staleRows}가 0이 되면 옛 키를 설정에서 지워도 된다.
 *
 * @param currentVersion 새로 암호화할 때 쓰는 키 버전
 * @param staleRows      아직 옛 키로 암호화된 값의 수
 * @param items          종류·키 버전별 값의 수
 */
public record DataKeyStatus(int currentVersion, long staleRows, List<Item> items) {

	/** 종류·키 버전별 값의 수. */
	public record Item(String kind, int keyVersion, long rows) {
	}
}
