import { spawn, type ChildProcess } from 'node:child_process'
import { desktopEnv, run, screenOn } from './desktop.ts'
import { FlvParser } from './flv.ts'

const QUALITY = {
  hd: { height: 1080, fps: 30, rate: 5000 },
  hemat: { height: 720, fps: 20, rate: 1200 }, // height hanya dipakai encoder software
}
export type Quality = keyof typeof QUALITY
interface Monitor { name: string; width: number; height: number; focused: boolean }

const NVENC = ['-c:v', 'h264_nvenc', '-preset', 'p1', '-tune', 'ull', '-zerolatency', '1', '-delay', '0', '-rc', 'vbr']
const SOFTWARE = ['-c:v', 'libopenh264', '-allow_skip_frames', '1']
let encoder = NVENC

/** wf-recorder menangkap layar mentah, ffmpeg yang meng-encode supaya tiap frame langsung keluar. */
export class Screen {
  private procs: ChildProcess[] = []
  private stopped = false
  private gotFrame = false
  private onFrame: (key: boolean, au: Buffer) => void
  private onEnd: (message?: string) => void

  constructor(onFrame: (key: boolean, au: Buffer) => void, onEnd: (message?: string) => void) {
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
    if (!this.stopped) this.launch(mon, width, height, q, env)
    return { width, height }
  }

  // bgr0 dari awal sampai NVENC: konversi warna dan skala di CPU memakan lebih dari satu core.
  private launch(mon: Monitor, width: number, height: number, q: { fps: number; rate: number }, env: NodeJS.ProcessEnv) {
    const enc = spawn('ffmpeg', [
      '-hide_banner', '-loglevel', 'error', '-probesize', '32', '-analyzeduration', '0',
      '-f', 'rawvideo', '-pix_fmt', 'bgr0', '-s', `${mon.width}x${mon.height}`, '-r', String(q.fps), '-i', 'pipe:0',
      ...(encoder === NVENC || height === mon.height ? [] : ['-vf', `scale=${width}:${height}:flags=fast_bilinear`]),
      ...encoder, '-b:v', `${q.rate}k`, '-maxrate', `${q.rate * 1.5}k`, '-bufsize', `${q.rate / 4}k`,
      '-g', String(q.fps * 2), '-bf', '0', '-flush_packets', '1', '-flvflags', 'no_duration_filesize', '-f', 'flv', 'pipe:1',
    ], { stdio: ['pipe', 'pipe', 'pipe'] })
    enc.stdin!.on('error', () => {})
    const rec = spawn('wf-recorder', ['-y', '-D', '-o', mon.name, '-r', String(q.fps), '-c', 'rawvideo', '-m', 'rawvideo', '-x', 'bgr0', '-f', 'pipe:3'],
      { env, stdio: ['ignore', 'ignore', 'pipe', enc.stdin!] })
    enc.stdin!.destroy() // pegangan daemon ditutup, supaya ffmpeg selesai saat wf-recorder berhenti
    this.procs = [rec, enc]

    let log = ''
    const note = (d: Buffer) => { log = (log + d).slice(-2000) }
    rec.stderr!.on('data', note)
    enc.stderr!.on('data', note)
    const flv = new FlvParser((key, au) => {
      this.gotFrame = true
      if (!this.stopped) this.onFrame(key, au)
    })
    enc.stdout!.on('data', d => flv.push(d))

    let ended = false
    const end = () => {
      if (ended) return
      ended = true
      this.kill()
      if (this.stopped) return
      if (!this.gotFrame && encoder === NVENC) {
        console.error('NVENC gagal, pindah ke encoder software:', log)
        encoder = SOFTWARE
        return this.launch(mon, width, height, q, env)
      }
      console.error('screen:', log)
      this.onEnd('Tangkapan layar berhenti')
    }
    for (const p of this.procs) {
      p.on('exit', end)
      p.on('error', e => { note(Buffer.from(e.message)); end() })
    }
  }

  private kill() {
    for (const p of this.procs) p.kill('SIGTERM')
  }

  stop() {
    this.stopped = true
    this.kill()
  }
}
