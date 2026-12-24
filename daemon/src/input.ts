import { spawn, type ChildProcess } from 'node:child_process'
import { fileURLToPath } from 'node:url'
import { desktopEnv, windows } from './desktop.ts'

const HELPER = fileURLToPath(new URL('../../input-helper/input-helper', import.meta.url))
const num = (v: unknown) => (typeof v === 'number' && Number.isFinite(v) ? v : 0)
const KEY_CTRL = 29, KEY_SHIFT = 42, KEY_V = 47
const TERMINALS = /^(kitty|foot|alacritty|org\.wezfurlong\.wezterm|com\.mitchellh\.ghostty)$/i

/** Mouse dan keyboard virtual. Hidup hanya selama Layar atau Remote dibuka dari HP. */
export class Input {
  private child?: ChildProcess
  private chain: Promise<void> = Promise.resolve()

  start() {
    if (this.child) return
    const c = spawn(HELPER, [], { stdio: ['pipe', 'ignore', 'inherit'] })
    c.stdin!.on('error', () => {})
    c.on('error', e => console.error('input-helper:', e.message))
    c.on('exit', () => { if (this.child === c) this.child = undefined })
    this.child = c
  }

  stop() {
    this.child?.stdin?.end() // helper melepas semua tombol sebelum keluar
    this.child = undefined
  }

  private raw(o: object) { this.child?.stdin?.write(JSON.stringify(o) + '\n') }

  private combo(codes: number[]) {
    for (const code of codes) this.raw({ t: 'key', code, down: true })
    for (const code of codes.toReversed()) this.raw({ t: 'key', code, down: false })
  }

  handle(m: Record<string, unknown>) {
    // Lewat antrean supaya teks yang ditempel tidak didahului tombol berikutnya
    this.chain = this.chain.then(() => this.apply(m)).catch(e => console.error('input:', e.message))
  }

  private async apply(m: Record<string, unknown>) {
    switch (m.t) {
      case 'abs': case 'rel': case 'wheel':
        return this.raw({ t: m.t, x: num(m.x), y: num(m.y) })
      case 'btn':
        return this.raw({ t: 'btn', b: String(m.b), down: m.down === true })
      case 'click': {
        if (typeof m.x === 'number') this.raw({ t: 'abs', x: num(m.x), y: num(m.y) })
        for (let i = 0; i < (m.n === 2 ? 2 : 1); i++) {
          this.raw({ t: 'btn', b: String(m.b ?? 'left'), down: true })
          this.raw({ t: 'btn', b: String(m.b ?? 'left'), down: false })
        }
        return
      }
      case 'keys':
        return this.combo((Array.isArray(m.codes) ? m.codes : []).slice(0, 5).map(num).filter(Boolean))
      case 'text': {
        const s = String(m.s ?? '').slice(0, 20_000)
        if (/^[\x20-\x7e\n\t]*$/.test(s)) return this.raw({ t: 'text', s })
        return this.paste(s)
      }
    }
  }

  private async paste(s: string) {
    const env = await desktopEnv()
    await new Promise<void>((ok, fail) => {
      const c = spawn('wl-copy', ['--type', 'text/plain;charset=utf-8'], { env, stdio: ['pipe', 'ignore', 'ignore'] })
      c.on('error', fail)
      c.on('exit', () => ok())
      c.stdin.end(s)
    })
    const cls = (await windows()).find(w => w.focused)?.class ?? ''
    this.combo(TERMINALS.test(cls) ? [KEY_CTRL, KEY_SHIFT, KEY_V] : [KEY_CTRL, KEY_V])
    await new Promise(r => setTimeout(r, 80))
  }
}
