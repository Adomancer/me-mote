import { createHash, randomBytes, timingSafeEqual } from 'node:crypto'
import { rmSync } from 'node:fs'
import { join } from 'node:path'
import { configDir, readJson, writeJson } from './config.ts'

const PAIR_TTL = 5 * 60_000

export interface Device { id: string; name: string; hash: string; pairedAt: number }
interface Pairing { hash: string; expires: number }

const sha = (s: string) => createHash('sha256').update(s).digest('hex')
const same = (a: string, b: string) => a.length === b.length && timingSafeEqual(Buffer.from(a), Buffer.from(b))

export const listDevices = () => readJson<Device[]>('devices.json', [])

/** Buat kode pairing sekali pakai. Yang disimpan hanya hash-nya. */
export function createPairing(now = Date.now()): string {
  const code = randomBytes(16).toString('base64url')
  writeJson('pairing.json', { hash: sha(code), expires: now + PAIR_TTL } satisfies Pairing)
  return code
}

/** Tukar kode pairing dengan token permanen; null kalau salah, kedaluwarsa, atau sudah dipakai. */
export function redeemPairing(code: unknown, name: unknown, now = Date.now()): { token: string; device: Device } | null {
  const p = readJson<Pairing | null>('pairing.json', null)
  if (!p || typeof code !== 'string' || now > p.expires || !same(p.hash, sha(code))) return null
  rmSync(join(configDir, 'pairing.json'), { force: true })
  const token = randomBytes(32).toString('base64url')
  const device = {
    id: randomBytes(4).toString('hex'),
    name: String(name || 'HP').slice(0, 60),
    hash: sha(token),
    pairedAt: now,
  }
  writeJson('devices.json', [...listDevices(), device])
  return { token, device }
}

export function verifyToken(token: unknown): Device | null {
  if (typeof token !== 'string') return null
  const h = sha(token)
  return listDevices().find(d => same(d.hash, h)) ?? null
}

export function revoke(id: string): number {
  const all = listDevices()
  const rest = id === 'all' ? [] : all.filter(d => d.id !== id)
  writeJson('devices.json', rest)
  return all.length - rest.length
}
