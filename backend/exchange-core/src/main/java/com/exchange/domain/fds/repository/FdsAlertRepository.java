package com.exchange.domain.fds.repository;

import java.util.List;

import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;

import com.exchange.domain.fds.entity.FdsAlert;

/** 이상거래 경보 저장소. 수정·삭제 메서드를 두지 않는다. */
public interface FdsAlertRepository extends Repository<FdsAlert, Long> {

	/** 경보, 계좌 주인과 상대 계좌 주인의 아이디. 없으면 null이다. */
	record Row(FdsAlert alert, String owner, String counterparty) {
	}

	/**
	 * 허수성 호가를 찾아 경보로 남기고, 새로 남긴 수를 반환한다. 이미 경보한 주문은 건너뛴다.
	 *
	 * <p>최근 취소된 주문 중 다음을 모두 만족하는 것. 같은 계좌가 같은 쪽에 비슷한 때 낸 주문은 묶어서 하나의 가짜 주문으로 본다.
	 * 체결 비율 이하, 짧은 시간 안에 취소, 살아 있는 동안 같은 계좌가 반대편에서 체결했고 묶은 수량이 그 배수 이상,
	 * 들어온 순간 같은 쪽 호가 잔량에서 차지한 비율 이상, 반대편에는 그만한 자기 호가가 없음(한쪽에만 쌓음).
	 * 기준값은 프로젝트 정책이다.
	 */
	@Modifying
	@Query(nativeQuery = true, value = """
		WITH candidate AS (
		    SELECT o.order_id, o.account_id, o.symbol, o.side, o.quantity, o.filled_quantity, o.created_at,
		           o.cancel_requested_at
		      FROM orders o
		     WHERE o.status = 'CANCELED'
		       AND o.updated_at > clock_timestamp() - make_interval(mins => :lookbackMinutes)
		       AND o.cancel_requested_at IS NOT NULL
		       AND o.cancel_requested_at - o.created_at <= make_interval(secs => :maxLifetimeSeconds)
		       AND o.filled_quantity * 100 <= o.quantity * :maxFillPercent
		), layered AS (
		    -- 가짜 주문을 여러 호가에 쪼개 내도 한 번의 행위로 본다.
		    SELECT c.order_id, SUM(g.quantity) AS quantity, COUNT(*) AS orders
		      FROM candidate c
		      JOIN candidate g ON g.account_id = c.account_id AND g.symbol = c.symbol AND g.side = c.side
		       AND g.created_at BETWEEN c.created_at - make_interval(secs => :maxLifetimeSeconds)
		                            AND c.created_at + make_interval(secs => :maxLifetimeSeconds)
		     GROUP BY c.order_id
		), opposite AS (
		    -- 주문이 살아 있는 동안 같은 계좌가 반대편에서 체결한 수량. 체결은 매수·매도 주문 번호로 각각 찾는다.
		    SELECT c.order_id, SUM(e.quantity) AS quantity
		      FROM candidate c
		      JOIN orders o ON o.account_id = c.account_id AND o.symbol = c.symbol AND o.side <> c.side
		       AND o.created_at <= c.cancel_requested_at
		      JOIN execution e ON e.buy_order_id = o.order_id
		     WHERE c.side = 'SELL' AND e.executed_at BETWEEN c.created_at AND c.cancel_requested_at
		     GROUP BY c.order_id
		    UNION ALL
		    SELECT c.order_id, SUM(e.quantity)
		      FROM candidate c
		      JOIN orders o ON o.account_id = c.account_id AND o.symbol = c.symbol AND o.side <> c.side
		       AND o.created_at <= c.cancel_requested_at
		      JOIN execution e ON e.sell_order_id = o.order_id
		     WHERE c.side = 'BUY' AND e.executed_at BETWEEN c.created_at AND c.cancel_requested_at
		     GROUP BY c.order_id
		), suspect AS (
		    -- 시장 조성자는 거둔 호가보다 반대편에서 더 많이 거래한다. 스푸핑은 보여 준 수량이 실제 거래보다 훨씬 크다.
		    SELECT c.*, l.quantity AS layered_quantity, l.orders AS layered_orders, p.quantity AS opposite_quantity
		      FROM candidate c JOIN layered l ON l.order_id = c.order_id JOIN opposite p ON p.order_id = c.order_id
		     WHERE l.quantity >= p.quantity * :fakeToReal
		)
		INSERT INTO fds_alert (rule, dedupe_key, account_id, symbol, order_id, evidence)
		SELECT 'SPOOFING', 'order:' || s.order_id, s.account_id, s.symbol, s.order_id,
		       format('%s %s주(같은 쪽 주문 %s개 합계 %s주, 그 순간 같은 쪽 잔량의 %s%%), %s초 만에 체결 %s주로 취소, 그사이 반대편 %s주 체결',
		              CASE s.side WHEN 'BUY' THEN '매수' ELSE '매도' END, s.quantity, s.layered_orders, s.layered_quantity,
		              round(100.0 * s.layered_quantity / (s.layered_quantity + d.quantity)),
		              round(EXTRACT(EPOCH FROM s.cancel_requested_at - s.created_at)::numeric, 1),
		              s.filled_quantity, s.opposite_quantity)
		  FROM suspect s
		  -- 들어온 순간 같은 쪽에 살아 있던 다른 계좌의 주문 수량. 그 전에 들어왔고, 아직 남았거나 그 뒤에 끝난 주문이다.
		  -- ponytail: 하루 넘게 걸려 있던 주문은 세지 않는다. 그만큼 잔량을 적게 보아 경보가 늘 수 있다.
		  CROSS JOIN LATERAL (
		      SELECT COALESCE(SUM(o.quantity), 0) AS quantity
		        FROM orders o
		       WHERE o.symbol = s.symbol AND o.side = s.side AND o.account_id <> s.account_id
		         AND o.created_at < s.created_at AND o.created_at > s.created_at - interval '1 day'
		         AND (o.status IN ('ACCEPTED', 'OPEN', 'PARTIALLY_FILLED') OR o.updated_at > s.created_at)
		  ) d
		  -- 같은 순간 같은 계좌가 반대편에 걸어 둔 호가. 시장 조성자는 양쪽에 비슷한 양을 건다.
		  CROSS JOIN LATERAL (
		      SELECT COALESCE(SUM(o.quantity), 0) AS quantity
		        FROM orders o
		       WHERE o.account_id = s.account_id AND o.symbol = s.symbol AND o.side <> s.side
		         AND o.created_at < s.created_at AND o.created_at > s.created_at - interval '1 day'
		         AND (o.status IN ('ACCEPTED', 'OPEN', 'PARTIALLY_FILLED') OR o.updated_at > s.created_at)
		  ) r
		 WHERE s.layered_quantity * 100 >= (s.layered_quantity + d.quantity) * :minDepthSharePercent
		   AND r.quantity * :fakeToReal <= s.layered_quantity
		ON CONFLICT (rule, dedupe_key) DO NOTHING
		""")
	int detectSpoofing(int lookbackMinutes, int maxLifetimeSeconds, int maxFillPercent, int fakeToReal,
		int minDepthSharePercent);

	/**
	 * 통정매매를 찾아 계좌 쌍마다 한 시간에 한 번 경보하고, 새로 남긴 수를 반환한다.
	 *
	 * <p>서로 다른 두 계좌가 같은 수량의 반대 주문을 짧은 시간 안에 내 그 둘끼리 통째로 체결된 일이 최근에 여러 번이면 경보한다.
	 * 기준값은 프로젝트 정책이다.
	 */
	@Modifying
	@Query(nativeQuery = true, value = """
		WITH matched AS (
		    SELECT e.symbol, e.quantity, b.account_id AS buyer, s.account_id AS seller
		      FROM execution e
		      JOIN orders b ON b.order_id = e.buy_order_id
		      JOIN orders s ON s.order_id = e.sell_order_id
		     WHERE e.executed_at > clock_timestamp() - make_interval(mins => :lookbackMinutes)
		       AND b.account_id <> s.account_id
		       AND b.quantity = s.quantity AND e.quantity = b.quantity
		       AND abs(EXTRACT(EPOCH FROM b.created_at - s.created_at)) <= :maxGapSeconds
		), pair AS (
		    SELECT least(buyer, seller) AS one_id, greatest(buyer, seller) AS other_id, COUNT(*) AS matches,
		           SUM(quantity) AS quantity, COUNT(*) FILTER (WHERE buyer < seller) AS forward,
		           CASE WHEN COUNT(DISTINCT symbol) = 1 THEN min(symbol) END AS symbol
		      FROM matched
		     GROUP BY 1, 2
		    HAVING COUNT(*) >= :minMatches
		)
		INSERT INTO fds_alert (rule, dedupe_key, account_id, counterparty_id, symbol, evidence)
		SELECT 'MATCHED_TRADE',
		       'pair:' || one_id || ':' || other_id || ':' || to_char(timezone('Asia/Seoul', clock_timestamp()), 'YYYYMMDDHH24'),
		       one_id, other_id, symbol,
		       format('최근 %s분 동안 같은 수량·%s초 안에 낸 반대 주문끼리 %s번 체결(합계 %s주, 이쪽이 산 것 %s번 / 판 것 %s번)',
		              :lookbackMinutes, :maxGapSeconds, matches, quantity, forward, matches - forward)
		  FROM pair
		ON CONFLICT (rule, dedupe_key) DO NOTHING
		""")
	int detectMatchedTrades(int lookbackMinutes, int maxGapSeconds, int minMatches);

	/**
	 * 비정상 로그인을 찾아 경보로 남기고, 새로 남긴 수를 반환한다.
	 *
	 * <p>한 IP가 최근에 여러 계정으로 실패했거나 실패가 많으면 IP마다 한 시간에 한 번, 연속 실패 직후 성공한 로그인은 그 로그인마다
	 * 경보한다. 기준값은 프로젝트 정책이다.
	 */
	@Modifying
	@Query(nativeQuery = true, value = """
		WITH login AS (
		    SELECT audit_id, user_id, ip, result, created_at
		      FROM audit_log
		     WHERE action = 'LOGIN' AND created_at > clock_timestamp() - make_interval(mins => :lookbackMinutes * 2)
		), spraying AS (
		    SELECT ip, COUNT(*) AS failures, COUNT(DISTINCT user_id) AS accounts
		      FROM login
		     WHERE result = 'LOGIN_FAILED' AND ip IS NOT NULL
		       AND created_at > clock_timestamp() - make_interval(mins => :lookbackMinutes)
		     GROUP BY ip
		    HAVING COUNT(DISTINCT user_id) >= :minAccountsPerIp OR COUNT(*) >= :maxFailuresPerIp
		), takeover AS (
		    SELECT s.audit_id, s.user_id, s.ip, COUNT(f.audit_id) AS failures
		      FROM login s
		      JOIN login f ON f.user_id = s.user_id AND f.result = 'LOGIN_FAILED'
		       AND f.created_at BETWEEN s.created_at - make_interval(mins => :lookbackMinutes) AND s.created_at
		     WHERE s.result = 'SUCCESS' AND s.created_at > clock_timestamp() - make_interval(mins => :lookbackMinutes)
		     GROUP BY s.audit_id, s.user_id, s.ip
		    HAVING COUNT(f.audit_id) >= :failuresBeforeSuccess
		)
		INSERT INTO fds_alert (rule, dedupe_key, account_id, ip, evidence)
		SELECT 'LOGIN_ATTACK', 'ip:' || ip || ':' || to_char(timezone('Asia/Seoul', clock_timestamp()), 'YYYYMMDDHH24'),
		       NULL, ip, format('최근 %s분 동안 이 IP에서 로그인 실패 %s번, 대상 계정 %s개(없는 아이디 제외)',
		                         :lookbackMinutes, failures, accounts)
		  FROM spraying
		UNION ALL
		SELECT 'LOGIN_ATTACK', 'login:' || t.audit_id,
		       (SELECT min(a.account_id) FROM account a WHERE a.user_id = t.user_id), t.ip,
		       format('로그인 실패 %s번 직후 성공', t.failures)
		  FROM takeover t
		 WHERE t.ip IS NOT NULL OR EXISTS (SELECT 1 FROM account a WHERE a.user_id = t.user_id)
		ON CONFLICT (rule, dedupe_key) DO NOTHING
		""")
	int detectLoginAttacks(int lookbackMinutes, int minAccountsPerIp, int maxFailuresPerIp, int failuresBeforeSuccess);

	/** 커서보다 오래된 경보를 최신순으로, 계좌 주인과 상대 계좌 주인의 아이디와 함께 조회한다. */
	@Query("""
		SELECT new com.exchange.domain.fds.repository.FdsAlertRepository$Row(a, u.loginId, cu.loginId)
		  FROM FdsAlert a
		  LEFT JOIN Account ac ON ac.accountId = a.accountId LEFT JOIN User u ON u.userId = ac.userId
		  LEFT JOIN Account ca ON ca.accountId = a.counterpartyId LEFT JOIN User cu ON cu.userId = ca.userId
		 WHERE a.alertId < :cursor ORDER BY a.alertId DESC
		""")
	List<Row> findRows(long cursor, Limit limit);
}
