// Prints the current 6-digit two-step code for the seeded admin accounts (development only).
// It reads SEED_TOTP_SECRET from your local .env and never prints the secret itself.   Usage:  node scripts/tools/totp.mjs
import { createHmac } from 'node:crypto'
import { readFileSync } from 'node:fs'
import { resolve, dirname } from 'node:path'
import { fileURLToPath } from 'node:url'

const env = {}
readFileSync(resolve(dirname(fileURLToPath(import.meta.url)), '../../.env'), 'utf8').split(/\r?\n/).forEach((l) => { const m = l.replace(/^﻿/, '').match(/^([A-Z_]+)=(.*)$/); if (m) env[m[1]] = m[2].trim().replace(/^"|"$/g, '') })
const secret = env.SEED_TOTP_SECRET
if (!secret) { console.error('SEED_TOTP_SECRET is not set in .env'); process.exit(1) }

const A = 'ABCDEFGHIJKLMNOPQRSTUVWXYZ234567'
let bits = ''; for (const c of secret.replace(/=+$/, '').toUpperCase()) bits += A.indexOf(c).toString(2).padStart(5, '0')
const key = Buffer.from(bits.match(/.{8}/g).map((b) => parseInt(b, 2)))
const now = Math.floor(Date.now() / 1000), step = Math.floor(now / 30)
const msg = Buffer.alloc(8); msg.writeBigUInt64BE(BigInt(step))
const h = createHmac('sha1', key).update(msg).digest(), o = h[h.length - 1] & 0xf
const code = String((((h[o] & 0x7f) << 24) | (h[o + 1] << 16) | (h[o + 2] << 8) | h[o + 3]) % 1_000_000).padStart(6, '0')
console.log(`${code}   (valid for another ${30 - (now % 30)} seconds)`)
