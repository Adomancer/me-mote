import { spawn, type ChildProcess } from 'node:child_process'
import { createSocket, type Socket } from 'node:dgram'
import { once } from 'node:events'
import { desktopEnv, run, screenOn } from './desktop.ts'
import { CaptureClock, RtpH264 } from './rtp.ts'

const QUALITY = {
  hd: { height: 1080, fps: 30, rate: 5000 },
  hemat: { height: 720, fps: 20, rate: 1200 }, // height hanya dipakai encoder software
  film: { height: 1080, fps: 60, rate: 8000 },
  'film-hemat': { height: 720, fps: 60, rate: 2000 },
}
export type Quality = keyof typeof QUALITY
interface Monitor { name: string; width: number; height: number; focused: boolean }

interface Encoder { args: string[]; params: string[] }
// bgr0 dari awal sampai NVENC: konversi warna di CPU memakan lebih dari satu core
const NVENC: Encoder = { args: ['-c', 'h264_nvenc', '-x', 'bgr0'], params: ['preset=p1', 'tune=ull', 'zerolatency=1', 'delay=0', 'rc=vbr'] }
const SOFTWARE: Encoder = { args: ['-c', 'libopenh264', '-x', 'yuv420p'], params: ['allow_skip_frames=1'] }
let encoder = NVENC

type OnFrame = (key: boolean, au: Buffer, at: number) => void

/** Waktu daemon dalam mikrodetik; dipakai HP untuk menyamakan gambar dengan suara. */
export const now = () => Number(process.hrtime.bigint() / 1000n)

/** wf-recorder menangkap layar dan langsung meng-encode; tiap frame keluar lewat RTP lokal. */
export class Screen {
  private proc?: ChildProcess
  private socket?: Socket
  private stopped = false
  private gotFrame = false
  private onFrame: OnFrame
  private onEnd: (message?: string) => void

  /** `at` = waktu frame ditangkap menurut jam daemon. */
  constructor(onFrame: OnFrame, onEnd: (message?: string) => void) {
    this.onFrame = onFrame
    this.onEnd = onEnd
  }

  async start(quality: Quality): Promise<{ width: number; height: number }> {
    await screenOn().catch(() => {})
    const monitors = JSON.parse(await run('hyprctl', ['monitors', '-j'])) as Monitor[]
    const mon = monitors.find(m => m.focused) ?? monitors[0]
    if (!mon) throw new Error('Tidak ada monitor aktif')
    const q = QUALITY[quality] ?? QUALITY.hemat
    const height = Math.min(q.height, mon.height) & ~1
    const width = Math.round((mon.width * height) / mon.height / 2) * 2
    const env = await desktopEnv()
    if (!this.stopped) await this.launch(mon, width, height, q, env)
    return { width, height }
  }

  private async launch(mon: Monitor, width: number, height: number, q: { fps: number; rate: number }, env: NodeJS.ProcessEnv) {
    const clock = new CaptureClock()
    const rtp = new RtpH264((key, au, ts) => {
      this.gotFrame = true
      if (!this.stopped) this.onFrame(key, au, clock.at(ts, now()))
    })
    const socket = createSocket({ type: 'udp4', recvBufferSize: 4 << 20 })
    socket.on('message', m => rtp.push(m))
    socket.bind(0, '127.0.0.1')
    await once(socket, 'listening')
    if (this.stopped) return void socket.close()
    this.socket = socket

    // bufsize kecil: frame besar menahan suara yang lewat di koneksi yang sama
    const params = [...encoder.params, `b=${q.rate}k`, `maxrate=${q.rate * 1.5}k`, `bufsize=${Math.round(q.rate / 12)}k`, `g=${q.fps * 2}`, 'bf=0']
    const p = spawn('wf-recorder', [
      '-y', '-D', '-o', mon.name, '-r', String(q.fps), ...encoder.args, ...params.flatMap(x => ['-p', x]),
      ...(encoder === NVENC || height === mon.height ? [] : ['-F', `scale=${width}:${height}:flags=fast_bilinear`]),
      '-m', 'rtp', '-f', `rtp://127.0.0.1:${socket.address().port}?pkt_size=60000`,
    ], { env, stdio: ['ignore', 'ignore', 'pipe'] })
    this.proc = p
    let log = ''
    p.stderr!.on('data', d => { log = (log + d).slice(-2000) })

    let ended = false
    const end = () => {
      if (ended) return
      ended = true
      this.kill()
      if (this.stopped) return
      if (!this.gotFrame && encoder === NVENC) {
        console.error('NVENC gagal, pindah ke encoder software:', log)
        encoder = SOFTWARE
        return void this.launch(mon, width, height, q, env)
      }
      console.error('screen:', log)
      this.onEnd('Tangkapan layar berhenti')
    }
    p.on('exit', end)
    p.on('error', e => { log += e.message; end() })
  }

  private kill() {
    this.proc?.kill('SIGTERM')
    this.socket?.close()
    this.proc = this.socket = undefined
  }

  stop() {
    this.stopped = true
    this.kill()
  }
}
