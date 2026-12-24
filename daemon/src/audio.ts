import { spawn, type ChildProcess } from 'node:child_process'
import { desktopEnv } from './desktop.ts'

const RETRY = 5
const FRAME = 4 // stereo 16 bit

/**
 * Suara yang keluar di laptop, sebagai PCM 48 kHz stereo 16 bit tiap 5 ms. Tidak dikompres: AAC menambah puluhan ms
 * di dua ujung. Diambil dari monitor sink, jadi tetap berisi walau speaker dibisukan dan tidak terpengaruh volume laptop.
 */
export class Audio {
  private proc?: ChildProcess
  private stopped = false
  private fails = 0
  private timer?: NodeJS.Timeout
  private onData: (pcm: Buffer) => void
  private onEnd: (message: string) => void

  constructor(onData: (pcm: Buffer) => void, onEnd: (message: string) => void) {
    this.onData = onData
    this.onEnd = onEnd
    void this.launch()
  }

  private async launch() {
    const env = await desktopEnv().catch(() => process.env)
    if (this.stopped) return
    const p = spawn('parec', [
      '-n', 'me-mote', '-d', '@DEFAULT_MONITOR@', '--raw', '--format=s16le', '--rate=48000', '--channels=2', '--latency-msec=5',
    ], { env, stdio: ['ignore', 'pipe', 'pipe'] })
    this.proc = p
    let log = ''
    p.stderr!.on('data', d => { log = (log + d).slice(-2000) })
    let rest: Buffer = Buffer.alloc(0)
    p.stdout!.on('data', (d: Buffer) => {
      if (this.stopped) return
      this.fails = 0
      const all = rest.length ? Buffer.concat([rest, d]) : d
      const whole = all.length - (all.length % FRAME)
      rest = all.subarray(whole)
      if (whole) this.onData(all.subarray(0, whole))
    })
    let ended = false
    const end = () => {
      if (ended) return
      ended = true
      if (this.stopped) return
      console.error('audio:', log)
      if (++this.fails > RETRY) return this.onEnd('Suara laptop tidak bisa diambil')
      this.timer = setTimeout(() => void this.launch(), 1000)
    }
    p.on('exit', end)
    p.on('error', e => { log += e.message; end() })
  }

  stop() {
    this.stopped = true
    clearTimeout(this.timer)
    this.proc?.kill('SIGTERM')
  }
}
