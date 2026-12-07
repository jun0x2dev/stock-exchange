import { expect, test } from '@playwright/test'
import { createHash, createHmac, randomUUID } from 'node:crypto'
import { totpCode } from './totp'

const PASSWORD = process.env.EXCHANGE_DEMO_PASSWORD ?? ''

/** README의 서명 방법대로 헤더를 만든다: HMAC-SHA256(비밀키, 메서드\n경로?쿼리\n시각\nnonce\nSHA-256(본문)). */
function signedHeaders(keyId: string, secret: string, method: string, pathAndQuery: string, body = '') {
  const timestamp = String(Math.floor(Date.now() / 1000))
  const nonce = randomUUID().replaceAll('-', '')
  const bodyHash = createHash('sha256').update(body).digest('hex')
  const signature = createHmac('sha256', secret)
    .update([method, pathAndQuery, timestamp, nonce, bodyHash].join('\n')).digest('hex')
  return { 'X-Api-Key': keyId, 'X-Timestamp': timestamp, 'X-Nonce': nonce, 'X-Signature': signature }
}

test('API 키로 서명한 요청은 세션 없이 처리되고, 다시 보내거나 폐기한 키는 거부된다', async ({ page, playwright, baseURL }) => {
  await page.goto('/login')
  await page.getByLabel('아이디').fill('demo')
  await page.getByLabel('비밀번호').fill(PASSWORD)
  await page.getByRole('button', { name: '로그인' }).click()
  await expect(page).toHaveURL(/\/stocks\//)
  await page.goto('/account')
  // 인증 앱의 코드 없이는 발급 버튼이 눌리지 않는다.
  await expect(page.getByRole('button', { name: '새 키 발급' })).toBeDisabled()
  const code = await totpCode(page, 'demo')
  await page.getByLabel('인증 코드').fill(code)
  await page.getByRole('button', { name: '새 키 발급' }).click()
  const issued = page.getByRole('alert').filter({ hasText: '지금만 볼 수 있어요' })
  const keyId = (await issued.locator('dd code').first().innerText()).trim()
  const secret = (await issued.getByLabel('비밀키').innerText()).trim()

  // 쿠키가 없는 새 클라이언트로 보낸다.
  const client = await playwright.request.newContext({ baseURL })
  const headers = signedHeaders(keyId, secret, 'GET', '/api/v1/accounts')
  const ok = await client.get('/api/v1/accounts', { headers })
  expect(ok.status()).toBe(200)
  expect(ok.headers()['set-cookie'] ?? '').not.toContain('JSESSIONID')
  const replayed = await client.get('/api/v1/accounts', { headers })
  expect(replayed.status()).toBe(401)
  expect((await replayed.json()).error.code).toBe('API_REQUEST_REPLAYED')

  await issued.getByRole('button', { name: '옮겨 두었어요' }).click()
  await expect(page.getByRole('alert').filter({ hasText: '지금만 볼 수 있어요' })).toHaveCount(0)
  await page.getByRole('button', { name: `${keyId} 폐기` }).click()
  await expect(page.getByText('키를 폐기했어요')).toBeVisible()
  const revoked = await client.get('/api/v1/accounts', { headers: signedHeaders(keyId, secret, 'GET', '/api/v1/accounts') })
  expect(revoked.status()).toBe(401)
  await client.dispose()
})
