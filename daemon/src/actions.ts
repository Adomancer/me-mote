import { spawn, type ChildProcess } from 'node:child_process'
import { readdirSync, readFileSync } from 'node:fs'
import { basename } from 'node:path'
import { checkDir } from './claude.ts'
import { config, readJson, writeJson } from './config.ts'
import { focusWindow, run, windows } from './desktop.ts'
import { OpError } from './protocol.ts'

const shell = (...args: string[]) => run('qs', ['-c', 'me-shell', 'ipc', 'call', ...args])

/** Menahan suspend otomatis dan suspend saat lid ditutup. Lock dan layar mati tetap berjalan. */
export class Standby {
  private child?: ChildProcess
  get on() { return !!this.child }

  restore() { if (readJson('state.json', { standby: false }).standby) this.hold() }
  set(on: boolean) {
    writeJson('state.json', { standby: on })
    if (on) this.hold()
    else this.release()
  }
  private hold() {
    if (this.child) return
    const c = spawn('systemd-inhibit', ['--what=sleep:handle-lid-switch', '--mode=block', '--who=me-mote', '--why=Siaga remote dari HP', 'sleep', 'infinity'],
      { stdio: ['ignore', 'ignore', 'inherit'] })
    const gone = () => { if (this.child === c) this.child = undefined }
    c.on('exit', gone)
    c.on('error', gone)
    this.child = c
  }
  release() {
    this.child?.kill()
    this.child = undefined
  }
}

function battery() {
  try {
    const dir = '/sys/class/power_supply'
    const bat = readdirSync(dir).find(d => d.startsWith('BAT'))
    if (!bat) return null
    const read = (f: string) => readFileSync(`${dir}/${bat}/${f}`, 'utf8').trim()
    return { percent: Number(read('capacity')), discharging: read('status') === 'Discharging' }
  } catch { return null }
}

export async function status(standby: Standby) {
  const none = () => ''
  const [vol, bright, locked, awake] = await Promise.all([
    run('wpctl', ['get-volume', '@DEFAULT_AUDIO_SINK@']).catch(none),
    run('brightnessctl', ['-m', '-c', 'backlight']).catch(none),
    shell('lock', 'isLocked').catch(none),
    shell('idle', 'isInhibited').catch(none),
  ])
  return {
    battery: battery(),
    volume: Math.round(Number(/[\d.]+/.exec(vol)?.[0] ?? 0) * 100),
    muted: vol.includes('MUTED'),
    brightness: Number(/(\d+)%/.exec(bright)?.[1] ?? 0),
    locked: locked === 'true',
    awake: awake === 'true',
    standby: standby.on,
  }
}

/** Jalankan app di luar cgroup daemon supaya tidak ikut mati saat daemon restart. */
const launch = (...cmd: string[]) => run('systemd-run', ['--user', '--collect', '--quiet', '--', ...cmd])

async function openAntigravity(arg: unknown) {
  const dir = checkDir(arg)
  await launch(config.antigravityPath, dir)
  for (let i = 0; i < 40; i++) {
    const win = (await windows()).find(w => w.class === 'antigravity-ide' && w.title.includes(basename(dir)))
    if (win) return focusWindow(win.address)
    await new Promise(r => setTimeout(r, 500))
  }
  throw new OpError('timeout', 'Jendela Antigravity belum muncul setelah 20 detik')
}

const percent = (v: unknown, min: number) => {
  if (typeof v !== 'number' || !Number.isFinite(v)) throw new OpError('bad', 'Nilai tidak valid')
  return Math.round(Math.min(100, Math.max(min, v)))
}

/** Daftar tetap: HP hanya bisa menyebut nama aksi, bukan command. */
export function makeActions(standby: Standby): Record<string, (arg: unknown) => unknown> {
  return {
    lock: () => shell('lock', 'lock'),
    awake: async on => {
      const now = (await shell('idle', 'isInhibited')) === 'true'
      if (now !== (on === true)) await shell('idle', 'inhibit') // me-shell hanya punya toggle
    },
    standby: on => standby.set(on === true),
    volume: v => run('wpctl', ['set-volume', '@DEFAULT_AUDIO_SINK@', `${percent(v, 0)}%`]),
    mute: () => run('wpctl', ['set-mute', '@DEFAULT_AUDIO_SINK@', 'toggle']),
    brightness: v => run('brightnessctl', ['-q', '-c', 'backlight', 'set', `${percent(v, 1)}%`]),
    suspend: async () => {
      await shell('lock', 'lock').catch(() => {})
      standby.release() // pilihan siaga tetap tersimpan dan aktif lagi setelah laptop bangun
      setTimeout(() => {
        run('systemctl', ['suspend']).catch(e => console.error('suspend:', e.message)).finally(() => {
          setTimeout(() => standby.restore(), 10_000)
        })
      }, 800)
    },
    firefox: () => launch('firefox'),
    kitty: () => launch('kitty'),
    antigravity: openAntigravity,
  }
}
