package com.exchange.domain.fds.dto;

import java.time.Instant;

import com.exchange.domain.fds.entity.FdsAlert;
import com.exchange.domain.fds.entity.FdsRule;

/** 이상거래 경보 한 건. 계좌 주인과 상대 계좌 주인은 아이디로, 로그인 공격은 IP로 보인다. */
public record FdsAlertResponse(long alertId, FdsRule rule, Long accountId, String owner, Long counterpartyId,
		String counterparty, String ip, String symbol, Long orderId, String evidence, Instant detectedAt) {

	/** 엔티티에서 만든다. */
	public static FdsAlertResponse of(FdsAlert alert, String owner, String counterparty) {
		return new FdsAlertResponse(alert.getAlertId(), alert.getRule(), alert.getAccountId(), owner,
			alert.getCounterpartyId(), counterparty, alert.getIp(), alert.getSymbol(), alert.getOrderId(), alert.getEvidence(),
			alert.getDetectedAt());
	}
}
