import { createHmac } from 'node:crypto'
import { existsSync, mkdirSync, readFileSync, writeFileSync } from 'node:fs'
import { join } from 'node:path'
import { expect, test, type Page } from '@playwright/test'

// 실행마다 새 DB를 쓰므로 비밀값은 실행 결과 폴더에 둔다. Playwright가 실행을 시작할 때 이 폴더를 비운다.
const store = () => join(test.info().project.outputDir, 'totp.json')

type Store = Record<string, { secret: string; lastStep: number }>

/** 저장해 둔 사용자별 비밀값과 마지막으로 쓴 시간 구간. */
function load(): Store {
  return existsSync(store()) ? JSON.parse(readFileSync(store(), 'utf8')) : {}
}

/** 비밀값과 쓴 구간을 저장한다. */
function save(data: Store) {
  mkdirSync(test.info().project.outputDir, { recursive: true })
  writeFileSync(store(), JSON.stringify(data))
}

/** RFC 6238 코드(HMAC-SHA1, 6자리, 30초). 서버 코드를 쓰지 않고 테스트가 따로 계산한다. */
function codeAt(secret: string, step: number): string {
  let bits = ''
  for (const c of secret) bits += 'ABCDEFGHIJKLMNOPQRSTUVWXYZ234567'.indexOf(c).toString(2).padStart(5, '0')
  const key = Buffer.from(bits.match(/.{8}/g)!.map((b) => parseInt(b, 2)))
  const counter = Buffer.alloc(8)
  counter.writeBigUInt64BE(BigInt(step))
  const mac = createHmac('sha1', key).update(counter).digest()
  const offset = mac[mac.length - 1]! & 0xf
  return String((mac.readUInt32BE(offset) & 0x7fffffff) % 1_000_000).padStart(6, '0')
}

/** 아직 쓰지 않은 구간의 코드. 서버가 받는 다음 구간까지 쓰고, 그래도 없으면 다음 구간을 기다린다. */
async function freshCode(page: Page, loginId: string): Promise<string> {
  const data = load()
  const entry = data[loginId]!
  for (;;) {
    // WSL 시계는 어긋날 수 있어 서버 응답의 Date 헤더로 지금을 정한다.
    const date = (await page.request.get('/api/v1/auth/me')).headers()['date']
    const now = Math.floor((date ? Date.parse(date) : Date.now()) / 30_000)
    const step = [now, now + 1].find((s) => s > entry.lastStep)
    if (step !== undefined) {
      entry.lastStep = step
      save(data)
      return codeAt(entry.secret, step)
    }
    await new Promise((resolve) => setTimeout(resolve, 1_000))
  }
}

/**
 * 사용자의 인증 코드. 처음이면 지금 화면의 "2단계 인증 등록"으로 등록부터 한다.
 * 같은 코드는 한 번만 쓸 수 있으므로 쓴 구간을 기억한다.
 */
export async function totpCode(page: Page, loginId: string): Promise<string> {
  if (!load()[loginId]) {
    await page.getByRole('button', { name: '2단계 인증 등록' }).click()
    const secret = (await page.getByLabel('설정 키').innerText()).replace(/\s/g, '')
    save({ ...load(), [loginId]: { secret, lastStep: 0 } })
    await page.getByLabel('앱에 나온 코드').fill(await freshCode(page, loginId))
    await page.getByRole('button', { name: '등록 마치기' }).click()
    await expect(page.getByText('2단계 인증을 쓰고 있어요')).toBeVisible()
  }
  return freshCode(page, loginId)
}
