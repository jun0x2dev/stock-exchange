package com.exchange.domain.order.repository;

import java.util.Optional;

import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;

import com.exchange.domain.order.entity.AmendStatus;
import com.exchange.domain.order.entity.OrderAmend;

/** 정정 요청 저장소. */
public interface OrderAmendRepository extends Repository<OrderAmend, Long> {

	/** 같은 멱등키도, 진행 중인 다른 정정도 없을 때만 저장하고 ID를 반환한다. 있으면 비어 있다. */
	@Query(nativeQuery = true, value = """
		INSERT INTO order_amend (order_id, price, remaining, reserved_extra, idempotency_key, request_hash)
		VALUES (:orderId, :price, :remaining, :reservedExtra, :key, :hash)
		ON CONFLICT DO NOTHING
		RETURNING amend_id
		""")
	Optional<Long> insertIfAbsent(long orderId, long price, long remaining, long reservedExtra, String key, String hash);

	/** 멱등키로 찾는다. */
	@Query(nativeQuery = true, value = "SELECT * FROM order_amend WHERE order_id = :orderId AND idempotency_key = :key")
	Optional<OrderAmend> findByKey(long orderId, String key);

	/** 주문의 진행 중인 정정. */
	Optional<OrderAmend> findByOrderIdAndStatus(long orderId, AmendStatus status);

	/** 정정 요청 한 건. */
	Optional<OrderAmend> findByAmendId(long amendId);

	/** 엔진의 결과로 정정을 끝낸다. 진행 중일 때만 바꾸며 시각은 DB 시계로 남긴다. */
	@Modifying(flushAutomatically = true, clearAutomatically = false)
	@Query(nativeQuery = true, value = """
		UPDATE order_amend SET status = :status, event_seq = :seq, decided_at = clock_timestamp()
		 WHERE amend_id = :amendId AND status = 'REQUESTED'
		""")
	int decide(long amendId, String status, long seq);

	/** 이 순번으로 끝낸 정정이 있는지. 엔진 결과가 중복으로 왔는지 확인할 때 쓴다. */
	boolean existsByOrderIdAndEventSeq(long orderId, Long eventSeq);
}
