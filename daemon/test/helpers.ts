import { mkdtempSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { WebSocket } from 'ws'

process.env.CONTROL_CONFIG_DIR = mkdtempSync(join(tmpdir(), 'control-test-'))
writeFileSync(join(process.env.CONTROL_CONFIG_DIR, 'state.json'), '{"claude":true}')

export type Json = Record<string, any>

export class Phone {
  events: Json[] = []
  binary: Buffer[] = []
  closed?: number
  ws: WebSocket
  private n = 0
  private waits = new Map<number, (m: Json) => void>()

  constructor(port: number, headers: Record<string, string> = {}) {
    this.ws = new WebSocket(`ws://127.0.0.1:${port}/ws`, { headers })
    this.ws.on('message', (d, bin) => {
      if (bin) return void this.binary.push(d as Buffer)
      const m = JSON.parse(d.toString())
      if (m.t === 'res') this.waits.get(m.id)?.(m)
      else this.events.push(m)
    })
    this.ws.on('close', code => { this.closed = code })
    this.ws.on('error', () => { this.closed ??= -1 })
  }
  open() { return new Promise<void>((ok, no) => { this.ws.once('open', ok); this.ws.once('error', no) }) }
  call(op: string, args: Json = {}): Promise<Json> {
    const id = ++this.n
    return new Promise(r => { this.waits.set(id, r); this.ws.send(JSON.stringify({ ...args, id, op })) })
  }
  async until(f: (m: Json) => boolean, ms = 5000): Promise<Json> { return until(() => this.events.find(f), ms) }
}

export async function until<T>(f: () => T | undefined | false, ms = 5000): Promise<T> {
  const end = Date.now() + ms
  for (;;) {
    const v = f()
    if (v) return v
    if (Date.now() > end) throw new Error('timeout')
    await new Promise(r => setTimeout(r, 10))
  }
}
