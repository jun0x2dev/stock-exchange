import { useQueryClient } from '@tanstack/react-query'
import { useId, useRef, useState, type FormEvent } from 'react'
import { api, ApiError, type Account, type OrderType, type PlaceOrder, type Position, type Side, type Stock } from '../lib/api'
import { useAttempt } from '../lib/attempt'
import { digits, num, SIDE_LABEL } from '../lib/format'
import { stepPrice, tickSize } from '../lib/price'
import styles from './OrderForm.module.css'
import { useToast } from './Toast'

interface Props {
  stock: Stock
  account: Account | undefined
  position: Position | undefined
  side: Side
  price: number
  onSide: (side: Side) => void
  onPrice: (price: number) => void
  onDone?: () => void
}

/** 주문서(지정가·시장가). 금액 계산은 안내용이고 서버가 다시 검증한다. */
export function OrderForm({ stock, account, position, side, price, onSide, onPrice, onDone }: Props) {
  const [quantity, setQuantity] = useState(0)
  const [orderType, setOrderType] = useState<OrderType>('LIMIT')
  const [pending, setPending] = useState<PlaceOrder | null>(null)
  const [sending, setSending] = useState(false)
  const [error, setError] = useState<{ message: string; uncertain: boolean } | null>(null)
  // 넓은 화면과 좁은 화면의 주문서가 함께 있으므로 ID가 겹치지 않게 한다.
  const id = useId()
  const dialog = useRef<HTMLDialogElement>(null)
  const attempt = useAttempt()
  const client = useQueryClient()
  const toast = useToast()

  const cash = account?.availableCash ?? 0
  const sellable = position?.sellableQuantity ?? 0
  const market = orderType === 'MARKET'
  // 시장가 매수는 상한가로 예약한다. 시장가 매도의 예상 금액은 현재가로 셈한다(안내용).
  const basis = market ? (side === 'BUY' ? stock.upperLimit : stock.lastPrice) : price
  const max = side === 'BUY' ? maxBuyable(cash, basis, stock.feeRate) : sellable
  const total = basis * quantity
  const costs = estimateCosts(stock, side, total)
  const problem = findProblem()
  const pendingMarket = pending?.orderType === 'MARKET'
  const pendingBasis = !pending ? 0 : pendingMarket ? (pending.side === 'BUY' ? stock.upperLimit : stock.lastPrice) : pending.price!
  const pendingTotal = pending ? pendingBasis * pending.quantity : 0
  const pendingCosts = pending ? estimateCosts(stock, pending.side, pendingTotal) : 0

  /** 보내기 전에 알 수 있는 문제를 찾는다. */
  function findProblem(): string | null {
    if (stock.status === 'HALTED') return '거래가 정지된 종목이에요.'
    if (market) return quantity > max ? (side === 'BUY' ? '상한가로 예약할 돈이 모자라요.' : '팔 수 있는 수량을 넘었어요.') : null
    if (price < stock.lowerLimit || price > stock.upperLimit) {
      return `${num(stock.lowerLimit)}원부터 ${num(stock.upperLimit)}원까지 주문할 수 있어요.`
    }
    if (price % tickSize(price) !== 0) return `${num(tickSize(price))}원 단위로 입력하세요.`
    if (quantity > max) return side === 'BUY' ? '주문 가능 금액을 넘었어요.' : '팔 수 있는 수량을 넘었어요.'
    return null
  }

  /** 주문 내용을 고정해 확인 창을 연다. */
  function review(event: FormEvent) {
    event.preventDefault()
    if (!account || problem || quantity === 0) return
    setPending({ accountId: account.accountId, symbol: stock.symbol, side, orderType, price: market ? undefined : price, quantity })
    setError(null)
    dialog.current?.showModal()
  }

  /** 확인한 내용을 그대로 보낸다. 결과를 모르면 같은 멱등키로 다시 보낼 수 있다. */
  async function send() {
    if (!pending || sending) return
    setSending(true)
    setError(null)
    try {
      await attempt(pending, (key) => api.placeOrder(key, pending))
      toast(`${SIDE_LABEL[pending.side]} 주문을 접수했어요`)
      setQuantity(0)
      dialog.current?.close()
      onDone?.()
      for (const key of ['accounts', 'positions', 'orders', 'book']) client.invalidateQueries({ queryKey: [key] })
    } catch (e) {
      setError({
        message: e instanceof ApiError ? e.message : '주문이 접수됐는지 확인하지 못했어요. 다시 시도해도 한 번만 접수돼요.',
        uncertain: !(e instanceof ApiError),
      })
    } finally {
      setSending(false)
    }
  }

  return (
    <form className={`panel ${styles.panel} ${side === 'BUY' ? styles.buy : styles.sell}`} onSubmit={review}>
      <h2 className="visually-hidden">주문하기</h2>
      <div className={styles.sides} role="group" aria-label="주문 종류">
        {(['BUY', 'SELL'] as const).map((value) => (
          <button key={value} type="button" aria-pressed={side === value} onClick={() => onSide(value)}>{SIDE_LABEL[value]}</button>
        ))}
      </div>

      <div className={styles.kinds} role="group" aria-label="가격 유형">
        {(['LIMIT', 'MARKET'] as const).map((value) => (
          <button key={value} type="button" aria-pressed={orderType === value} onClick={() => setOrderType(value)}>{value === 'LIMIT' ? '지정가' : '시장가'}</button>
        ))}
      </div>

      {market ? (
        <p className={styles.marketNote}>
          상대 호가를 싼 것부터 차례로 받고, 남은 수량은 취소해요.
          {side === 'BUY' ? ` 상한가 ${num(stock.upperLimit)}원으로 예약하고 쓰지 않은 돈은 돌려받아요.` : ` 하한가 ${num(stock.lowerLimit)}원까지 팔아요.`}
        </p>
      ) : (
        <div className={styles.field}>
          <label htmlFor={`${id}-price`}>가격</label>
          <div className={styles.stepper}>
            <button type="button" aria-label="한 호가 내리기" onClick={() => onPrice(stepPrice(price, -1))}>−</button>
            <input id={`${id}-price`} inputMode="numeric" autoComplete="off" value={price === 0 ? '' : num(price)} onChange={(e) => onPrice(digits(e.target.value))} />
            <span>원</span>
            <button type="button" aria-label="한 호가 올리기" onClick={() => onPrice(stepPrice(price, 1))}>+</button>
          </div>
          <button type="button" className={styles.current} onClick={() => onPrice(stock.lastPrice)}>현재가 {num(stock.lastPrice)}원 입력</button>
        </div>
      )}

      <div className={styles.field}>
        <label htmlFor={`${id}-quantity`}>수량</label>
        <div className={styles.stepper}>
          <button type="button" aria-label="한 주 줄이기" onClick={() => setQuantity(Math.max(quantity - 1, 0))}>−</button>
          <input id={`${id}-quantity`} inputMode="numeric" autoComplete="off" placeholder={`최대 ${num(max)}`} value={quantity === 0 ? '' : num(quantity)}
            onChange={(e) => setQuantity(Math.min(digits(e.target.value), 1_000_000))} />
          <span>주</span>
          <button type="button" aria-label="한 주 늘리기" onClick={() => setQuantity(quantity + 1)}>+</button>
        </div>
        <div className={styles.ratios}>
          {[10, 25, 50, 100].map((ratio) => (
            <button key={ratio} type="button" className="soft-button" disabled={max === 0}
              onClick={() => setQuantity(Math.min(Math.floor((max * ratio) / 100), 1_000_000))}>{ratio === 100 ? '최대' : `${ratio}%`}</button>
          ))}
        </div>
      </div>

      <dl className={styles.summary}>
        <div><dt>{side === 'BUY' ? '주문 가능 금액' : '팔 수 있는 수량'}</dt><dd>{side === 'BUY' ? `${num(cash)}원` : `${num(sellable)}주`}</dd></div>
        <div><dt>{side === 'BUY' ? '예상 수수료' : '예상 수수료·세금'}</dt><dd>{num(costs)}원</dd></div>
        <div className={styles.total}><dt>{side === 'SELL' ? '예상 받을 금액' : market ? '최대 예약 금액' : '총 주문 금액'}</dt><dd>{num(side === 'BUY' ? total + costs : total - costs)}원</dd></div>
      </dl>
      <p className={styles.problem} role="status">{problem}</p>
      <button type="submit" className={styles.submit} disabled={!account || problem !== null || quantity === 0}>{SIDE_LABEL[side]}하기</button>

      <dialog ref={dialog} className={styles.dialog} aria-labelledby={`${id}-title`} onCancel={(e) => sending && e.preventDefault()}>
        {pending && (
          <div className={pending.side === 'BUY' ? styles.buy : styles.sell}>
            <h3 id={`${id}-title`}>
              {stock.name} <em>{num(pending.quantity)}주</em>를<br />
              <em>{pendingMarket ? '시장가' : `${num(pending.price!)}원`}</em>{pendingMarket ? '로' : '에'} {SIDE_LABEL[pending.side]}할까요?
            </h3>
            <dl className={styles.summary}>
              <div><dt>주문 유형</dt><dd>{pendingMarket ? '시장가' : '지정가'}</dd></div>
              <div><dt>{pending.side === 'BUY' ? '예상 수수료' : '예상 수수료·세금'}</dt><dd>{num(pendingCosts)}원</dd></div>
              <div className={styles.total}><dt>{pending.side === 'SELL' ? '예상 받을 금액' : pendingMarket ? '최대 예약 금액' : '총 주문 금액'}</dt>
                <dd>{num(pending.side === 'BUY' ? pendingTotal + pendingCosts : pendingTotal - pendingCosts)}원</dd></div>
            </dl>
            {error && <p className={styles.error} role="alert">{error.message}</p>}
            <div className={styles.actions}>
              <button type="button" className="soft-button" disabled={sending} onClick={() => dialog.current?.close()}>닫기</button>
              {(!error || error.uncertain) && (
                <button type="button" className={styles.submit} disabled={sending} onClick={send}>
                  {sending ? '보내는 중' : error ? '다시 시도' : `${SIDE_LABEL[pending.side]}하기`}
                </button>
              )}
            </div>
          </div>
        )}
      </dialog>
    </form>
  )
}

/** 수수료(매수·매도)와 세금(매도)의 안내값. 서버는 세금을 종류별로 원 미만을 버려 계산하므로 1원쯤 다를 수 있다. */
function estimateCosts(stock: Stock, side: Side, total: number): number {
  const fee = Math.floor(total * stock.feeRate)
  return side === 'BUY' ? fee : fee + Math.floor(total * (stock.sellTaxRate ?? 0))
}

/** 수수료까지 예약해도 주문 가능 금액을 넘지 않는 최대 수량. */
function maxBuyable(cash: number, price: number, feeRate: number): number {
  if (price <= 0) return 0
  const reserve = (quantity: number) => price * quantity + Math.floor(price * quantity * feeRate)
  let quantity = Math.floor(cash / (price * (1 + feeRate)))
  while (quantity > 0 && reserve(quantity) > cash) quantity--
  while (reserve(quantity + 1) <= cash) quantity++
  return quantity
}
