import { isAwake, setAwake } from './actions.ts'
import { readJson, writeJson } from './config.ts'
import { run } from './desktop.ts'
import { media, mediaDo } from './media.ts'

const FILE = 'nonton.json'

/** hp = laptop bisu, dua = bunyi di dua-duanya, laptop = suara tidak dikirim. */
export type Out = 'hp' | 'dua' | 'laptop'
export interface Want { out: Out; dim: boolean }

export const parseWant = (m: Record<string, unknown>): Want => ({
  out: m.out === 'dua' || m.out === 'laptop' ? m.out : 'hp',
  dim: m.dim === true,
})

/** Keadaan laptop sebelum diubah. Hanya berisi yang memang disentuh. */
interface Before { mute?: Record<string, boolean>; light?: number; awake?: boolean }

export interface Laptop {
  sink(): Promise<{ name: string; muted: boolean }>
  mute(name: string, on: boolean): Promise<unknown>
  light(): Promise<number>
  setLight(v: number): Promise<unknown>
  awake(): Promise<boolean>
  setAwake(on: boolean): Promise<unknown>
  pause(): Promise<unknown>
}

const real: Laptop = {
  async sink() {
    const name = await run('pactl', ['get-default-sink'])
    return { name, muted: (await run('wpctl', ['get-volume', '@DEFAULT_AUDIO_SINK@'])).includes('MUTED') }
  },
  mute: (name, on) => run('pactl', ['set-sink-mute', name, on ? '1' : '0']),
  async light() {
    const v = Number(await run('brightnessctl', ['-c', 'backlight', 'get']))
    if (!Number.isFinite(v)) throw new Error('kecerahan tidak terbaca')
    return v
  },
  setLight: v => run('brightnessctl', ['-q', '-c', 'backlight', 'set', String(v)]),
  awake: isAwake,
  setAwake,
  pause: async () => { if ((await media())?.playing) await mediaDo('pause', 0) },
}

/**
 * Speaker, kecerahan, dan penahan layar selama mode Nonton. Keadaan awal ditulis ke file sebelum diubah,
 * supaya tetap bisa dikembalikan kalau daemon mati di tengah jalan.
 */
export class Nonton {
  private chain: Promise<unknown> = Promise.resolve()
  private laptop: Laptop
  private used = false

  constructor(laptop: Laptop = real) { this.laptop = laptop }

  private queue<T>(f: () => Promise<T>): Promise<T> {
    const p = this.chain.then(f)
    this.chain = p.catch(() => {})
    return p
  }

  private read() { return readJson<Before>(FILE, {}) }

  apply(want: Want) {
    this.used = true
    return this.queue(async () => {
      const l = this.laptop
      const b = this.read()
      const step = async (name: string, f: () => Promise<unknown>) => {
        try { await f() } catch (e) { console.error(`nonton ${name}:`, (e as Error).message) }
      }
      await step('suara', async () => {
        const { name, muted } = await l.sink()
        const on = want.out === 'hp'
        if (muted === on) return
        b.mute = { [name]: muted, ...b.mute }
        writeJson(FILE, b)
        await l.mute(name, on)
      })
      await step('layar', async () => {
        if (want.dim && b.light === undefined) {
          b.light = await l.light()
          writeJson(FILE, b)
          await l.setLight(0)
        } else if (!want.dim && b.light !== undefined) {
          await l.setLight(b.light)
          delete b.light
          writeJson(FILE, b)
        }
      })
      await step('tetap nyala', async () => {
        if (b.awake !== undefined || await l.awake()) return
        b.awake = false
        writeJson(FILE, b)
        await l.setAwake(true)
      })
    })
  }

  /** Kembalikan laptop. Bagian yang gagal tetap tercatat untuk dicoba lagi; true kalau semuanya sudah kembali. */
  restore(pause = false): Promise<boolean> {
    return this.queue(async () => {
      const l = this.laptop
      const b = this.read()
      const before = JSON.stringify(b)
      if (before === '{}') return true
      const step = async (f: () => Promise<unknown>) => {
        try { await f() } catch (e) { console.error('nonton, mengembalikan:', (e as Error).message) }
      }
      // Dijeda sebelum speaker hidup lagi, supaya laptop tidak tiba-tiba berbunyi
      if (pause) await step(() => l.pause())
      for (const [name, on] of Object.entries(b.mute ?? {})) await step(async () => {
        await l.mute(name, on)
        delete b.mute![name]
      })
      if (b.mute && !Object.keys(b.mute).length) delete b.mute
      if (b.light !== undefined) await step(async () => { await l.setLight(b.light!); delete b.light })
      if (b.awake !== undefined) await step(async () => { await l.setAwake(b.awake!); delete b.awake })
      if (JSON.stringify(b) !== before) writeJson(FILE, b)
      return JSON.stringify(b) === '{}'
    })
  }

  /** Sisa dari daemon yang mati mendadak. Desktop mungkin belum siap saat login, jadi dicoba beberapa kali. */
  async recover(tries = 12, wait = 5000) {
    while (!this.used && !(await this.restore(true)) && --tries > 0) await new Promise(r => setTimeout(r, wait))
  }
}
