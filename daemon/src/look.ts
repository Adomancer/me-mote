import { execFile } from 'node:child_process'
import { createHash } from 'node:crypto'
import { existsSync, readFileSync, statSync, watch } from 'node:fs'
import { homedir } from 'node:os'
import { join } from 'node:path'
import { desktopEnv } from './desktop.ts'

const DIR = join(homedir(), '.local/state/me-shell')

const read = (f: string): Record<string, unknown> | null => {
  try { return JSON.parse(readFileSync(join(DIR, f), 'utf8')) } catch { return null }
}

async function image(cmd: string, args: string[], timeout: number): Promise<string> {
  const env = await desktopEnv()
  return new Promise((ok, fail) => {
    execFile(cmd, args, { env, timeout, maxBuffer: 16 << 20, encoding: 'buffer' }, (e, out) => (e ? fail(e) : ok(out.toString('base64'))))
  })
}

function wallpaperPath(): string | null {
  const p = read('wallpaper.json')?.path
  return typeof p === 'string' && existsSync(p) ? p : null
}

/** Palet dan penanda wallpaper me-shell; app menyimpannya dan hanya meminta gambar kalau penandanya berubah. */
export function look() {
  const p = wallpaperPath()
  return {
    colors: read('colors.json'),
    wallpaper: p ? createHash('sha1').update(`${p}:${statSync(p).mtimeMs}`).digest('hex').slice(0, 12) : null,
  }
}

/** Wallpaper laptop dipotong tegak untuk layar HP. */
export async function wallpaper(): Promise<string | null> {
  const p = wallpaperPath()
  return p ? image('magick', [`${p}[0]`, '-resize', '1200x1500^', '-gravity', 'center', '-extent', '1200x1500', '-strip', '-quality', '82', 'jpg:-'], 15_000) : null
}

/** Cuplikan kecil layar untuk beranda; null kalau layar mati atau tidak bisa ditangkap. */
export const shot = () => image('grim', ['-t', 'jpeg', '-q', '70', '-s', '0.45', '-'], 3000).catch(() => null)

export function watchLook(changed: () => void): () => void {
  if (!existsSync(DIR)) return () => {}
  let timer: NodeJS.Timeout | undefined
  const w = watch(DIR, (_, f) => {
    if (f !== 'colors.json' && f !== 'wallpaper.json') return
    clearTimeout(timer)
    timer = setTimeout(changed, 400) // matugen menulis beberapa file berurutan
  })
  return () => { clearTimeout(timer); w.close() }
}
