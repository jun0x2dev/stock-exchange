import { useQueryClient } from '@tanstack/react-query'
import { useState, type FormEvent } from 'react'
import { api, ApiError, type TotpEnrollment } from '../lib/api'
import { useTotp } from '../lib/queries'
import styles from './TotpSetup.module.css'

/**
 * 2단계 인증 등록. 서버가 만든 비밀값을 인증 앱에 넣고, 앱이 보여 주는 코드를 한 번 맞히면 등록이 끝난다.
 * 비밀값은 등록할 때만 보이며, 등록을 마친 뒤에는 바꿀 수 없다.
 */
export function TotpSetup() {
  const totp = useTotp()
  const client = useQueryClient()
  const [enrollment, setEnrollment] = useState<TotpEnrollment | null>(null)
  const [code, setCode] = useState('')
  const [error, setError] = useState('')
  const [busy, setBusy] = useState(false)

  /** 새 비밀값을 받는다. */
  async function start() {
    setBusy(true)
    setError('')
    try {
      setEnrollment(await api.enrollTotp())
      setCode('')
    } catch (e) {
      setError(e instanceof ApiError ? e.message : '등록을 시작하지 못했어요.')
    } finally {
      setBusy(false)
    }
  }

  /** 인증 앱의 코드로 등록을 마친다. */
  async function confirm(event: FormEvent) {
    event.preventDefault()
    setBusy(true)
    setError('')
    try {
      await api.confirmTotp(code)
      setEnrollment(null)
      client.invalidateQueries({ queryKey: ['totp'] })
    } catch (e) {
      setError(e instanceof ApiError ? e.message : '등록됐는지 확인하지 못했어요. 다시 시도하세요.')
    } finally {
      setBusy(false)
    }
  }

  if (totp.data?.enrolled) return <p className={styles.done}>2단계 인증을 쓰고 있어요</p>
  return (
    <div className={styles.setup}>
      <p className={styles.note}>API 키 발급과 정정 승인 같은 중요한 작업에는 인증 앱의 6자리 코드가 필요해요.</p>
      {enrollment ? (
        <form onSubmit={confirm} className={styles.form}>
          <span>인증 앱(Google Authenticator 등)에 아래 키를 직접 입력하세요. 이 키는 지금만 보여요.</span>
          <code aria-label="설정 키">{enrollment.secret.match(/.{1,4}/g)?.join(' ')}</code>
          <label>
            앱에 나온 코드
            <input value={code} onChange={(e) => setCode(e.target.value.replace(/\D/g, '').slice(0, 6))}
              className="field" inputMode="numeric" autoComplete="one-time-code" placeholder="000000" />
          </label>
          <button type="submit" className="solid-button" disabled={busy || code.length !== 6}>등록 마치기</button>
        </form>
      ) : (
        <button type="button" className="soft-button" disabled={busy || totp.isLoading} onClick={start}>2단계 인증 등록</button>
      )}
      {error && <p className={styles.error} role="alert">{error}</p>}
    </div>
  )
}

/** 인증 앱의 6자리 코드 입력칸. */
export function TotpCodeInput({ value, onChange, label = '인증 코드' }: { value: string; onChange: (code: string) => void; label?: string }) {
  return (
    <label className={styles.code}>
      {label}
      <input value={value} onChange={(e) => onChange(e.target.value.replace(/\D/g, '').slice(0, 6))}
        className="field" inputMode="numeric" autoComplete="one-time-code" placeholder="000000" />
    </label>
  )
}
