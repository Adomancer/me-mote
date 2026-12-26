import { createHash } from 'node:crypto'
import { createServer, type IncomingMessage, type Server } from 'node:http'
import { existsSync, mkdirSync, renameSync, rmSync, watch, writeFileSync } from 'node:fs'
import type { AddressInfo } from 'node:net'
import { networkInterfaces } from 'node:os'
import { WebSocketServer, type WebSocket } from 'ws'
import { Audio } from './audio.ts'
import { makeActions, Standby, status } from './actions.ts'
import { listDevices, redeemPairing, verifyToken, type Device } from './auth.ts'
import { Claude, type QueryFn, type Session } from './claude.ts'
import { config, configDir, readState } from './config.ts'
import { focusWindow, windows } from './desktop.ts'
import { Input } from './input.ts'
import { CH_AUDIO, CH_TERM, CH_VIDEO, OpError, type Answer } from './protocol.ts'
import { look, shot, wallpaper, watchLook } from './look.ts'
import { media, mediaDo } from './media.ts'
import { Nonton, parseWant, type Want } from './nonton.ts'
import { now, Screen, type Quality } from './screen.ts'
import { ensureTmux, Terminal } from './terminal.ts'

const AUTH_TIMEOUT = 10_000
const PING_EVERY = 20_000
const QUIET_LIMIT = 15 * 60_000 // HP di latar belakang memeriksa koneksi tiap 4 menit
const VIDEO_BACKLOG = 400_000
const TERM_BACKLOG = 1_000_000
const AUDIO_BACKLOG = 600_000 // di atas VIDEO_BACKLOG: gambar dikorbankan lebih dulu
const NONTON_GRACE = 30_000 // HP pindah jaringan: tunggu sebelum speaker dan layar laptop dikembalikan

function stamp(at = now()): Buffer {
  const b = Buffer.alloc(8)
  b.writeBigUInt64BE(BigInt(Math.round(at)))
  return b
}

type Msg = Record<string, unknown>

const CLAUDE_OPS = new Set(['sessions', 'new', 'fork', 'open', 'send', 'answer', 'stop', 'mode', 'model', 'commands', 'close'])

class Client {
  device?: Device
  alive = true
  /** App di latar belakang: jangan di-ping supaya radio HP bisa tidur. */
  quiet = false
  heard = Date.now()
  watching = new Set<string>()
  term?: Terminal
  screen?: Screen
  audio?: Audio
  /** Mode Nonton: frame video diberi waktu. */
  stamped = false
  private needKey = true
  ws: WebSocket

  constructor(ws: WebSocket) { this.ws = ws }

  json(o: object) { if (this.ws.readyState === this.ws.OPEN) this.ws.send(JSON.stringify(o)) }

  video(key: boolean, au: Buffer, at: number) {
    // Jaringan tertinggal: buang sampai keyframe berikutnya supaya delay tidak menumpuk
    if (this.ws.bufferedAmount > VIDEO_BACKLOG) this.needKey = true
    if (this.needKey && (!key || this.ws.bufferedAmount > VIDEO_BACKLOG)) return
    this.needKey = false
    const flag = (key ? 1 : 0) | (this.stamped ? 2 : 0)
    this.ws.send(Buffer.concat([Buffer.from([CH_VIDEO, flag]), ...(this.stamped ? [stamp(at)] : []), au]))
  }

  sound(pcm: Buffer) {
    if (this.ws.readyState !== this.ws.OPEN || this.ws.bufferedAmount > AUDIO_BACKLOG) return
    this.ws.send(Buffer.concat([Buffer.from([CH_AUDIO]), stamp(), pcm]))
  }

  stopAudio() {
    this.audio?.stop()
    this.audio = undefined
  }

  termData(d: Buffer) {
    if (this.ws.readyState !== this.ws.OPEN) return
    this.ws.send(Buffer.concat([Buffer.from([CH_TERM]), d]), () => {
      if (this.ws.bufferedAmount < TERM_BACKLOG / 4) this.term?.pace(false)
    })
    if (this.ws.bufferedAmount > TERM_BACKLOG) this.term?.pace(true)
  }

  resetVideo() { this.needKey = true }
}

export class Daemon {
  readonly claude: Claude
  readonly standby = new Standby(() => this.publish())
  readonly nonton: Nonton
  /** Boleh disambungi HP. Diatur dari laptop: `control on|off`. */
  private remote = true
  /** Halaman Claude di HP, opsional: `control claude on|off`. */
  private claudeOn = readState().claude
  private statusFile?: string
  private unfollow = () => {}
  private clients = new Set<Client>()
  private actions = makeActions(this.standby)
  private input = new Input()
  private viewer?: Client
  /** HP yang sedang di mode Nonton. Bertahan sebentar setelah koneksinya putus. */
  private watcher?: { c: Client; timer?: NodeJS.Timeout }
  private wss = new WebSocketServer({ noServer: true, maxPayload: 2 << 20 })
  private servers = new Map<string, Server>()
  private timers: NodeJS.Timeout[] = []
  private unwatchLook = watchLook(() => this.broadcast({ t: 'look', look: look() }))

  constructor(queryFn?: QueryFn, external?: () => Map<string, string>, nonton = new Nonton()) {
    this.nonton = nonton
    this.claude = new Claude({
      event: (s, ev) => {
        for (const c of this.clients) if (c.watching.has(s.id)) c.json({ t: 'ev', s: s.id, epoch: s.epoch, ...ev })
      },
      notify: n => this.broadcast({ t: 'notify', ...n }),
      live: () => this.broadcast({ t: 'live', sessions: this.claude.live() }),
      open: () => [...this.clients].some(c => c.device && !c.quiet),
    }, queryFn, external)
    this.timers.push(setInterval(() => this.ping(), PING_EVERY))
  }

  /** Terapkan state.json sekarang dan setiap kali berubah, dan tulis keadaan untuk me-shell ke `statusFile`. */
  followState(statusFile?: string) {
    this.statusFile = statusFile
    mkdirSync(configDir, { recursive: true, mode: 0o700 })
    const w = watch(configDir, (_, f) => { if (f === 'state.json') this.applyState() })
    this.unfollow = () => w.close()
    this.applyState()
    this.publish()
  }

  private applyState() {
    try {
      const { remote, claude } = readState()
      if (claude !== this.claudeOn) {
        this.claudeOn = claude
        if (!claude) this.claude.closeAll()
        for (const c of this.clients) c.ws.terminate() // HP menyambung lagi sendiri dan menerima daftar fitur baru
      }
      if (remote !== this.remote) {
        this.remote = remote
        console.log(remote ? 'Sambungan HP dinyalakan' : 'Sambungan HP dimatikan dari laptop')
        if (!remote) {
          if (this.watcher) void this.endNonton(true)
          for (const c of this.clients) c.ws.terminate()
        }
      }
      this.standby.restore()
      this.publish()
    } catch (e) { console.error('state.json:', (e as Error).message) }
  }

  private publish() {
    if (!this.statusFile) return
    const phones = new Map([...this.clients].flatMap(c => (c.device ? [[c.device.id, c.device.name] as const] : [])))
    try {
      writeFileSync(this.statusFile + '.tmp', JSON.stringify({ ...readState(), remote: this.remote, holding: this.standby.on, phones: [...phones.values()] }), { mode: 0o600 })
      renameSync(this.statusFile + '.tmp', this.statusFile)
    } catch (e) { console.error('status:', (e as Error).message) }
  }

  private broadcast(o: object) { for (const c of this.clients) if (c.device) c.json(o) }

  private ping() {
    for (const c of this.clients) {
      if (!c.alive) { c.ws.terminate(); continue }
      // Perangkat yang dicabut langsung kehilangan akses
      if (c.device && !stillPaired(c.device)) { c.ws.close(4001, 'revoked'); continue }
      if (c.quiet) { if (Date.now() - c.heard > QUIET_LIMIT) c.ws.terminate(); continue }
      c.alive = false
      c.ws.ping()
    }
  }

  async listen(host: string, port = config.port): Promise<number> {
    const http = createServer((_, res) => { res.writeHead(404).end() })
    http.on('upgrade', (req: IncomingMessage, socket, head) => {
      // Browser selalu mengirim Origin; app tidak. Ini menutup akses dari halaman web di laptop.
      if (!this.remote || req.headers.origin || req.url !== '/ws') return socket.destroy()
      this.wss.handleUpgrade(req, socket, head, ws => this.accept(ws))
    })
    await new Promise<void>((ok, fail) => { http.once('error', fail); http.listen(port, host, ok) })
    this.servers.set(host, http)
    return (http.address() as AddressInfo).port
  }

  /** Ikuti IP Tailscale: daemon bisa hidup lebih dulu daripada Tailscale. */
  async followTailscale() {
    const tick = async () => {
      const ip = tailscaleIp()
      for (const [host, srv] of this.servers)
        if (host !== '127.0.0.1' && host !== ip) { srv.close(); this.servers.delete(host) }
      if (ip && !this.servers.has(ip)) {
        await this.listen(ip).then(() => console.log(`Listen di ${ip}:${config.port}`), e => console.error(`listen ${ip}:`, e.message))
      }
    }
    await tick()
    this.timers.push(setInterval(tick, 10_000))
  }

  close() {
    this.timers.forEach(clearInterval)
    clearTimeout(this.watcher?.timer)
    this.watcher = undefined
    this.unwatchLook()
    this.unfollow()
    for (const c of this.clients) { c.stopAudio(); c.ws.terminate() }
    for (const s of this.servers.values()) s.close()
    this.claude.closeAll()
    this.input.stop()
    this.standby.release()
    if (this.statusFile) rmSync(this.statusFile, { force: true })
    this.statusFile = undefined
  }

  private accept(ws: WebSocket) {
    const c = new Client(ws)
    this.clients.add(c)
    const timer = setTimeout(() => { if (!c.device) ws.close(4001, 'auth timeout') }, AUTH_TIMEOUT)
    ws.on('pong', () => { c.alive = true })
    ws.on('error', () => {})
    ws.on('close', () => {
      clearTimeout(timer)
      this.clients.delete(c)
      this.publish()
      c.term?.close()
      this.stopScreen(c)
      c.stopAudio()
      const w = this.watcher
      if (w?.c === c) w.timer = setTimeout(() => { if (this.watcher === w) void this.endNonton(true) }, NONTON_GRACE)
    })
    ws.on('message', (data, binary) => {
      c.alive = true
      c.heard = Date.now()
      const buf = data as Buffer
      if (binary) {
        if (c.device && buf[0] === CH_TERM) c.term?.write(buf.subarray(1))
        return
      }
      let m: Msg
      try { m = JSON.parse(buf.toString()) } catch { return ws.close(4000, 'bad json') }
      if (!m || typeof m !== 'object') return ws.close(4000, 'bad message')
      if (!c.device) return this.authenticate(c, m)
      if (m.op === 'input') { if (this.viewer === c) this.input.handle(m); return }
      void this.reply(c, m)
    })
  }

  private hello(c: Client) {
    return { name: config.name, device: c.device!.id, sessions: this.claude.live(), look: look(), features: this.features() }
  }

  /** Bagian app yang hanya tampil kalau laptop ini memakainya. */
  private features() {
    return [...(this.claudeOn ? ['claude'] : []), ...(existsSync(config.antigravityPath) ? ['antigravity'] : [])]
  }

  private authenticate(c: Client, m: Msg) {
    let token: string | undefined
    if (m.op === 'pair') {
      const r = redeemPairing(m.code, m.name)
      if (r) { c.device = r.device; token = r.token }
    } else if (m.op === 'auth') c.device = verifyToken(m.token) ?? undefined
    if (!c.device) {
      c.json({ t: 'res', id: m.id, ok: false, code: 'auth', error: 'Akses ditolak' })
      return c.ws.close(4001, 'unauthorized')
    }
    c.json({ t: 'res', id: m.id, ok: true, data: { ...this.hello(c), token } })
    this.publish()
  }

  private async reply(c: Client, m: Msg) {
    try {
      c.json({ t: 'res', id: m.id, ok: true, data: (await this.op(c, m)) ?? null })
    } catch (e) {
      const err = e as Error
      if (!(e instanceof OpError)) console.error(`op ${String(m.op)}:`, err)
      c.json({ t: 'res', id: m.id, ok: false, code: e instanceof OpError ? e.code : 'error', error: err.message })
    }
  }

  private watch(c: Client, s: Session) {
    c.watching.clear()
    c.watching.add(s.id)
    return { snapshot: s.snapshot() }
  }

  private async op(c: Client, m: Msg): Promise<unknown> {
    const { claude } = this
    if (!this.claudeOn && CLAUDE_OPS.has(String(m.op))) throw new OpError('off', 'Claude tidak diaktifkan di laptop. Jalankan: control claude on')
    switch (m.op) {
      case 'projects': return claude.projects()
      case 'sessions': return claude.list(m.dir)
      case 'new': return this.watch(c, claude.create(m.cwd, m.mode as string, m.model as string))
      case 'fork': return this.watch(c, await claude.fork(m.s))
      case 'open': {
        const s = await claude.open(m.s, m.cwd)
        const events = s.replay(m.epoch, m.after)
        const full = this.watch(c, s)
        return events ? { events } : full
      }
      case 'unwatch': c.watching.clear(); return
      case 'send': return claude.send(m.s, m.text, m.force)
      case 'answer': return claude.get(m.s).answer(m.perm, m as unknown as Answer)
      case 'stop': return claude.get(m.s).stop()
      case 'mode': return claude.get(m.s).setMode(m.mode)
      case 'model': return claude.get(m.s).setModel(m.model)
      case 'commands': return claude.commands(m.s)
      case 'close': return claude.get(m.s).close()

      case 'term.open': {
        await ensureTmux()
        c.term?.close()
        const t: Terminal = new Terminal(m.cols, m.rows, d => { if (c.term === t) c.termData(d) }, () => {
          if (c.term !== t) return
          c.term = undefined
          c.json({ t: 'term', state: 'closed' })
        })
        c.term = t
        return
      }
      case 'term.resize': return c.term?.resize(m.cols, m.rows)
      case 'term.close': { const t = c.term; c.term = undefined; return t?.close() }

      case 'screen.start': return this.startScreen(c, m.quality as Quality)
      case 'screen.stop': return this.stopScreen(c)
      case 'remote.start': { // mouse dan keyboard tanpa video; berhenti lewat screen.stop
        this.takeNonton(c)
        if (this.viewer && this.viewer !== c) this.viewer.json({ t: 'screen', state: 'taken' })
        if (this.viewer) this.stopScreen(this.viewer)
        this.viewer = c
        return this.input.start()
      }
      case 'nonton.start': return this.startNonton(c, m)
      case 'nonton.set': {
        if (this.watcher?.c !== c) throw new OpError('gone', 'Mode Nonton sudah berhenti')
        const want = parseWant(m)
        this.sound(c, want)
        return this.nonton.apply(want)
      }
      case 'nonton.stat': if (this.watcher?.c === c) console.log('nonton:', String(m.text).slice(0, 300)); return
      case 'nonton.stop': if (this.watcher?.c === c) await this.endNonton(false); return
      case 'sites': return config.sites
      case 'media': return m.do === undefined ? media() : mediaDo(m.do, m.value)
      case 'windows': return windows()
      case 'focus': return focusWindow(m.address)

      case 'wallpaper': return wallpaper()
      case 'shot': {
        const image = await shot()
        const id = image ? createHash('sha1').update(image).digest('hex') : ''
        return { id, image: id === m.have ? null : image }
      }
      case 'ping': c.quiet = m.quiet === true; return
      case 'status': return status(this.standby)
      case 'action': {
        const name = String(m.name)
        if (!Object.hasOwn(this.actions, name)) throw new OpError('bad', 'Aksi tidak dikenal')
        await this.actions[name](m.arg)
        return
      }
      default: throw new OpError('bad', 'Operasi tidak dikenal')
    }
  }

  /** Dipanggil lagi setelah tersambung ulang atau kembali dari latar belakang. Tanpa video: hanya suara. */
  private async startNonton(c: Client, m: Msg) {
    this.takeNonton(c)
    const old = this.watcher
    clearTimeout(old?.timer)
    if (old && old.c !== c) old.c.stopAudio()
    this.watcher = { c }
    const want = parseWant(m)
    this.sound(c, want)
    await this.nonton.apply(want)
    if (this.watcher?.c !== c || c.ws.readyState !== c.ws.OPEN) throw new OpError('gone', 'Mode Nonton sudah berhenti')
    return m.video === true ? this.startScreen(c, m.quality as Quality, true) : undefined
  }

  private sound(c: Client, want: Want) {
    if (want.out === 'laptop') return c.stopAudio()
    c.audio ??= new Audio(pcm => c.sound(pcm), message => {
      c.stopAudio()
      c.json({ t: 'nonton', state: 'error', message })
    })
  }

  /** Perangkat lain mengambil laptop: mode Nonton perangkat sebelumnya berakhir. */
  private takeNonton(c: Client) {
    const w = this.watcher
    if (!w || w.c.device?.id === c.device?.id) return
    w.c.json({ t: 'nonton', state: 'taken' })
    void this.endNonton(false)
  }

  private endNonton(pause: boolean) {
    const w = this.watcher
    this.watcher = undefined
    clearTimeout(w?.timer)
    w?.c.stopAudio()
    if (w?.c.stamped) this.stopScreen(w.c)
    return this.nonton.restore(pause)
  }

  private async startScreen(c: Client, quality: Quality, stamped = false) {
    this.takeNonton(c)
    if (this.viewer && this.viewer !== c) this.viewer.json({ t: 'screen', state: 'taken' })
    if (this.viewer) this.stopScreen(this.viewer)
    this.viewer = c
    c.stamped = stamped
    c.resetVideo()
    const screen: Screen = new Screen(
      (key, au, at) => { if (c.screen === screen) c.video(key, au, at) },
      message => {
        if (c.screen !== screen) return
        this.stopScreen(c)
        c.json({ t: 'screen', state: 'error', message })
      })
    c.screen = screen
    this.input.start()
    try {
      return await screen.start(quality)
    } catch (e) {
      this.stopScreen(c)
      throw e
    }
  }

  private stopScreen(c: Client) {
    c.screen?.stop()
    c.screen = undefined
    c.stamped = false
    if (this.viewer === c) {
      this.viewer = undefined
      this.input.stop()
    }
  }
}

const stillPaired = (d: Device) => listDevices().some(x => x.id === d.id && x.hash === d.hash)

export function tailscaleIp(): string | undefined {
  return networkInterfaces().tailscale0?.find(a => a.family === 'IPv4')?.address
}
