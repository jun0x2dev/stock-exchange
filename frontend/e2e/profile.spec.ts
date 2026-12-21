import { expect, test } from '@playwright/test'

const PASSWORD = process.env.EXCHANGE_DEMO_PASSWORD ?? ''

test('연락처를 바꾸면 가린 값만 보이고 화면 어디에도 전체 번호가 남지 않는다', async ({ page }) => {
  await page.goto('/login')
  await page.getByLabel('아이디').fill('demo')
  await page.getByLabel('비밀번호').fill(PASSWORD)
  await page.getByRole('button', { name: '로그인' }).click()
  await expect(page).toHaveURL(/\/stocks\//)
  await page.goto('/account')

  // 가상 번호만 쓴다.
  const last4 = String(1000 + Math.floor(Math.random() * 9000))
  await page.getByLabel('새 연락처').fill(`010-0000-${last4}`)
  await page.getByRole('button', { name: '바꾸기' }).click()
  await expect(page.getByLabel('연락처', { exact: true })).toHaveText(`010-****-${last4}`)
  await expect(page.getByLabel('새 연락처')).toHaveValue('')
  await page.reload()
  await expect(page.getByLabel('연락처', { exact: true })).toHaveText(`010-****-${last4}`)
  expect(await page.content()).not.toContain(`0000${last4}`)
  expect(await page.content()).not.toContain(`0000-${last4}`)
})
