package com.exchange.domain.order.entity;

import java.time.Instant;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

/** 주문 정정 요청. 저장과 상태 변경은 저장소의 INSERT와 조건부 UPDATE로만 한다. */
@Entity
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class OrderAmend {

	@Id
	private Long amendId;

	private long orderId;

	private long price;

	private long remaining;

	private long reservedExtra;

	@Enumerated(EnumType.STRING)
	private AmendStatus status;

	private Long eventSeq;

	private String requestHash;

	@Column(insertable = false, updatable = false)
	private Instant createdAt;
}
