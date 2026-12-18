import { expect, type Page } from '@playwright/test'
import { createHmac } from 'node:crypto'
import { readFileSync } from 'node:fs'
import { resolve, dirname } from 'node:path'
import { fileURLToPath } from 'node:url'

const here = dirname(fileURLToPath(import.meta.url))
export const env: Record<string, string> = {}
readFileSync(resolve(here, '../../.env'), 'utf8').split(/\r?\n/).forEach((l) => {
  const m = l.replace(/^\uFEFF/, '').match(/^([A-Z_]+)=(.*)$/)
  if (m) env[m[1]] = m[2]
})
export const API = 'http://localhost:8090'

export function totp(secret: string, offset = 0) {
  const A = 'ABCDEFGHIJKLMNOPQRSTUVWXYZ234567'
  let bits = ''
  for (const c of secret) bits += A.indexOf(c).toString(2).padStart(5, '0')
  const key = Buffer.from(bits.match(/.{8}/g)!.map((b) => parseInt(b, 2)))
  const step = Math.floor(Date.now() / 1000 / 30) + offset
  const msg = Buffer.alloc(8); msg.writeBigUInt64BE(BigInt(step))
  const h = createHmac('sha1', key).update(msg).digest()
  const o = h[h.length - 1] & 0xf
  const bin = ((h[o] & 0x7f) << 24) | (h[o + 1] << 16) | (h[o + 2] << 8) | h[o + 3]
  return String(bin % 1_000_000).padStart(6, '0')
}

export async function otpFromMailpit(to: string, not?: string): Promise<string> {
  for (let i = 0; i < 40; i++) {
    const list = await (await fetch('http://localhost:8025/api/v1/messages?limit=30')).json() as { messages: { ID: string; To: { Address: string }[] }[] }
    const msg = list.messages.find((m) => m.To[0].Address === to)
    if (msg) {
      const full = await (await fetch(`http://localhost:8025/api/v1/message/${msg.ID}`)).json() as { Text: string }
      const code = full.Text.match(/(\d{6})/)
      if (code && code[1] !== not) return code[1]
    }
    await new Promise((r) => setTimeout(r, 500))
  }
  throw new Error('OTP mail not found for ' + to)
}

export async function signIn(page: Page, id: string, pw: string) {
  await page.goto('/login')
  await page.getByLabel('Email or username').fill(id)
  await page.getByLabel('Password').fill(pw)
  await page.getByRole('button', { name: 'Sign in' }).click()
}

/** Password + TOTP. A TOTP step is accepted once, so try this window, then the next, then wait for a fresh one. */
export async function mfaSignIn(page: Page, account: string, heading: string) {
  for (let attempt = 0; attempt < 3; attempt++) {
    await signIn(page, account, env.SEED_PASSWORD)
    await expect(page.getByRole('heading', { name: 'Two-step verification' })).toBeVisible()
    for (const offset of [0, 1]) {
      await page.getByLabel('Authentication code').fill(totp(env.SEED_TOTP_SECRET, offset))
      await page.getByRole('button', { name: 'Verify and sign in' }).click()
      const ok = page.getByRole('heading', { name: heading })
      const bad = page.getByRole('alert')
      await Promise.race([ok.waitFor({ timeout: 8000 }), bad.waitFor({ timeout: 8000 })]).catch(() => {})
      if (await ok.isVisible()) return
    }
    await page.waitForTimeout(31_000) // all usable steps were taken by an earlier login: wait for a new window
  }
  throw new Error(`MFA sign-in failed for ${account}`)
}

/** Registers and verifies a throw-away customer through the API; returns its credentials. */
export async function createCustomer(prefix: string) {
  const n = Date.now().toString().slice(-8)
  const username = `${prefix}${n}`; const email = `${username}@mail.example`; const password = 'Str0ngPass1'
  const r = await fetch(`${API}/api/auth/register`, { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ username, email, password, userType: 'CUSTOMER', fullName: 'Throwaway ' + prefix }) })
  const { challengeId } = await r.json() as { challengeId: string }
  const v = await fetch(`${API}/api/auth/verify-otp`, { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ challengeId, otp: await otpFromMailpit(email) }) })
  if (v.status !== 204) throw new Error('verify failed ' + v.status)
  return { username, email, password }
}