import { useQueryClient } from '@tanstack/react-query'
import { useId, useRef, useState, type FormEvent } from 'react'
import { Link } from 'react-router'
import { api, ApiError, type Order, type Stock } from '../lib/api'
import { useAttempt } from '../lib/attempt'
import { clock, digits, moment, num, percent, SIDE_LABEL, signed, STATUS_LABEL, trend } from '../lib/format'
import { stepPrice, tickSize } from '../lib/price'
import { useExecutions, useOrders, usePositions, useTrades } from '../lib/queries'
import styles from './Activity.module.css'
import { useToast } from './Toast'

const TABS = { open: '대기 주문', orders: '주문 내역', executions: '체결 내역', positions: '보유 종목', trades: '시세' } as const
type Tab = keyof typeof TABS

/** 내 주문·체결·보유 종목과 종목 시세를 탭으로 보여 준다. */
export function Activity({ accountId, stock, stocks }: { accountId: number | undefined; stock: Stock; stocks: Stock[] }) {
  const [tab, setTab] = useState<Tab>('open')
  const names = new Map(stocks.map((s) => [s.symbol, s.name]))
  return (
    <section className={`panel ${styles.panel}`} aria-label="내 거래">
      <div className={styles.tabs} role="tablist">
        {(Object.keys(TABS) as Tab[]).map((key) => (
          <button key={key} type="button" role="tab" id={`tab-${key}`} aria-controls="activity" aria-selected={tab === key} onClick={() => setTab(key)}>{TABS[key]}</button>
        ))}
      </div>
      <div id="activity" role="tabpanel" aria-labelledby={`tab-${tab}`} className={styles.body}>
        {tab === 'open' && <Orders accountId={accountId} names={names} active />}
        {tab === 'orders' && <Orders accountId={accountId} names={names} active={false} />}
        {tab === 'executions' && <Executions accountId={accountId} names={names} />}
        {tab === 'positions' && <Positions accountId={accountId} />}
        {tab === 'trades' && <Trades stock={stock} />}
      </div>
    </section>
  )
}

/** 주문 목록. 대기 주문은 정정하거나 취소할 수 있다. */
function Orders({ accountId, names, active }: { accountId: number | undefined; names: Map<string, string>; active: boolean }) {
  const orders = useOrders(accountId, active)
  const client = useQueryClient()
  const toast = useToast()
  const [canceling, setCanceling] = useState<number | null>(null)
  const [amending, setAmending] = useState<Order | null>(null)

  /** 취소를 요청한다. 그 사이 체결됐을 수 있어 결과는 목록에서 확인한다. */
  async function cancel(order: Order) {
    setCanceling(order.orderId)
    try {
      await api.cancelOrder(order.orderId)
      toast('취소를 요청했어요')
    } catch (e) {
      toast(e instanceof Error ? e.message : '취소하지 못했어요')
    } finally {
      setCanceling(null)
      for (const key of ['orders', 'accounts', 'positions', 'book']) client.invalidateQueries({ queryKey: [key] })
    }
  }

  if (!orders.data?.items.length) {
    return <p className="empty">{orders.isError ? '주문을 불러오지 못했어요.' : active ? '대기 중인 주문이 없어요.' : '아직 주문한 적이 없어요.'}</p>
  }
  return (
    <>
    <table className={styles.table}>
      <thead><tr><th>종목</th><th>구분</th><th>가격</th><th>체결/주문</th><th>상태</th><th>{active ? <span className="visually-hidden">취소</span> : '시각'}</th></tr></thead>
      <tbody>
        {orders.data.items.map((order) => (
          <tr key={order.orderId}>
            <td>{names.get(order.symbol)}</td>
            <td className={order.side === 'BUY' ? 'up' : 'down'}>{SIDE_LABEL[order.side]}</td>
            <td>{order.orderType === 'MARKET' ? '시장가' : `${num(order.price)}원`}</td>
            <td>{num(order.filledQuantity)}/{num(order.quantity)}주</td>
            <td>{active && order.cancelRequested ? '취소 요청' : STATUS_LABEL[order.status]}</td>
            <td>{active ? (
              <span className={styles.actions}>
                {order.orderType === 'LIMIT' && (
                  <button type="button" className="soft-button" disabled={order.cancelRequested} onClick={() => setAmending(order)}>정정</button>
                )}
                <button type="button" className="soft-button" disabled={order.cancelRequested || canceling === order.orderId} onClick={() => cancel(order)}>취소</button>
              </span>
            ) : moment(order.createdAt)}</td>
          </tr>
        ))}
      </tbody>
    </table>
    {amending && <AmendDialog order={amending} name={names.get(amending.symbol) ?? amending.symbol} onClose={() => setAmending(null)} />}
    </>
  )
}

/**
 * 대기 주문의 정정 창. 가격을 바꾸거나 남은 수량을 줄인다. 결과를 모르면 같은 멱등키로 다시 보낸다.
 * 가격을 바꾸면 같은 가격의 주문 중 맨 뒤로 간다(프로젝트 정책).
 */
function AmendDialog({ order, name, onClose }: { order: Order; name: string; onClose: () => void }) {
  const remainingNow = order.quantity - order.filledQuantity
  const [price, setPrice] = useState(order.price)
  const [remaining, setRemaining] = useState(remainingNow)
  const [error, setError] = useState('')
  const [sending, setSending] = useState(false)
  const dialog = useRef<HTMLDialogElement>(null)
  const id = useId()
  const attempt = useAttempt()
  const client = useQueryClient()
  const toast = useToast()
  const problem = price % tickSize(price) !== 0 ? `${num(tickSize(price))}원 단위로 입력하세요.`
    : remaining < 1 || remaining > remainingNow ? `남은 수량은 1주부터 ${num(remainingNow)}주까지 정할 수 있어요.`
    : price === order.price && remaining === remainingNow ? '가격이나 수량을 바꿔 주세요.' : null

  /** 정정을 요청한다. 엔진이 처리하면 주문 목록에 새 가격이 나온다. */
  async function submit(event: FormEvent) {
    event.preventDefault()
    if (problem || sending) return
    setSending(true)
    setError('')
    try {
      await attempt({ orderId: order.orderId, price, remaining }, (key) => api.amendOrder(key, order.orderId, price, remaining))
      toast('정정을 요청했어요')
      dialog.current?.close()
      for (const key of ['orders', 'accounts', 'positions', 'book']) client.invalidateQueries({ queryKey: [key] })
    } catch (e) {
      setError(e instanceof ApiError ? e.message : '정정됐는지 확인하지 못했어요. 다시 시도해도 한 번만 처리돼요.')
    } finally {
      setSending(false)
    }
  }

  return (
    <dialog ref={(node) => { dialog.current = node; if (node && !node.open) node.showModal() }} className={styles.dialog}
      aria-labelledby={`${id}-title`} onClose={onClose} onCancel={(e) => sending && e.preventDefault()}>
      <form onSubmit={submit}>
        <h3 id={`${id}-title`}>{name} {SIDE_LABEL[order.side]} 주문 정정</h3>
        <label htmlFor={`${id}-price`}>가격</label>
        <div className={styles.stepper}>
          <button type="button" aria-label="한 호가 내리기" onClick={() => setPrice(stepPrice(price, -1))}>−</button>
          <input id={`${id}-price`} inputMode="numeric" autoComplete="off" value={num(price)} onChange={(e) => setPrice(digits(e.target.value))} />
          <span>원</span>
          <button type="button" aria-label="한 호가 올리기" onClick={() => setPrice(stepPrice(price, 1))}>+</button>
        </div>
        <label htmlFor={`${id}-remaining`}>남은 수량</label>
        <div className={styles.stepper}>
          <button type="button" aria-label="한 주 줄이기" onClick={() => setRemaining(Math.max(remaining - 1, 1))}>−</button>
          <input id={`${id}-remaining`} inputMode="numeric" autoComplete="off" value={num(remaining)} onChange={(e) => setRemaining(digits(e.target.value))} />
          <span>주</span>
          <button type="button" aria-label="한 주 늘리기" onClick={() => setRemaining(Math.min(remaining + 1, remainingNow))}>+</button>
        </div>
        <p className={styles.note}>가격을 바꾸면 같은 가격의 주문 중 맨 뒤로 가요. 수량은 줄이기만 할 수 있어요.</p>
        <p className={styles.error} role="alert">{error || problem}</p>
        <div className={styles.dialogActions}>
          <button type="button" className="soft-button" disabled={sending} onClick={() => dialog.current?.close()}>닫기</button>
          <button type="submit" className="solid-button" disabled={sending || problem !== null}>{sending ? '보내는 중' : '정정하기'}</button>
        </div>
      </form>
    </dialog>
  )
}

/** 내 체결 목록. */
function Executions({ accountId, names }: { accountId: number | undefined; names: Map<string, string> }) {
  const executions = useExecutions(accountId)
  if (!executions.data?.items.length) return <p className="empty">아직 체결된 주문이 없어요.</p>
  return (
    <table className={styles.table}>
      <thead><tr><th>종목</th><th>구분</th><th>체결가</th><th>수량</th><th>금액</th><th>수수료·세금</th><th>시각</th></tr></thead>
      <tbody>
        {executions.data.items.map((e) => (
          <tr key={e.executionId}>
            <td>{names.get(e.symbol)}</td>
            <td className={e.side === 'BUY' ? 'up' : 'down'}>{SIDE_LABEL[e.side]}</td>
            <td>{num(e.price)}원</td>
            <td>{num(e.quantity)}주</td>
            <td>{num(e.price * e.quantity)}원</td>
            <td>{num(e.fee + e.tax)}원</td>
            <td>{moment(e.executedAt)}</td>
          </tr>
        ))}
      </tbody>
    </table>
  )
}

/** 보유 종목과 평가손익. */
export function Positions({ accountId }: { accountId: number | undefined }) {
  const positions = usePositions(accountId)
  const held = positions.data?.filter((p) => p.quantity > 0) ?? []
  if (held.length === 0) return <p className="empty">{positions.isError ? '보유 종목을 불러오지 못했어요.' : '보유한 종목이 없어요.'}</p>
  return (
    <table className={styles.table}>
      <thead><tr><th>종목</th><th>수량</th><th>평균단가</th><th>현재가</th><th>평가금액</th><th>평가손익</th></tr></thead>
      <tbody>
        {held.map((p) => (
          <tr key={p.symbol}>
            <td><Link to={`/stocks/${p.symbol}`}>{p.name}</Link></td>
            <td>{num(p.quantity)}주</td>
            <td>{num(p.averagePrice)}원</td>
            <td>{num(p.lastPrice)}원</td>
            <td>{num(p.evaluation)}원</td>
            <td className={trend(p.unrealizedPnl)}>{signed(p.unrealizedPnl)}원 ({percent(p.unrealizedPnl, p.totalCost)})</td>
          </tr>
        ))}
      </tbody>
    </table>
  )
}

/** 종목의 최근 체결. 직전 체결보다 오르고 내린 것을 색으로 나타낸다. */
function Trades({ stock }: { stock: Stock }) {
  const trades = useTrades(stock.symbol).data ?? []
  if (trades.length === 0) return <p className="empty">아직 체결이 없어요.</p>
  return (
    <table className={styles.table}>
      <thead><tr><th>체결가</th><th>직전 대비</th><th>수량</th><th>시각</th></tr></thead>
      <tbody>
        {trades.map((trade, i) => {
          const change = trade.price - (trades[i + 1]?.price ?? trade.price)
          return (
            <tr key={trade.seq}>
              <td>{num(trade.price)}원</td>
              <td className={trend(change)}>{change === 0 ? '0' : signed(change)}</td>
              <td>{num(trade.quantity)}주</td>
              <td>{clock(trade.executedAt)}</td>
            </tr>
          )
        })}
      </tbody>
    </table>
  )
}
