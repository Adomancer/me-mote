import { homedir } from 'node:os'
import { spawn, type IPty } from 'node-pty'
import { run } from './desktop.ts'

const clamp = (v: unknown, lo: number, hi: number, d: number) =>
  typeof v === 'number' && Number.isFinite(v) ? Math.min(hi, Math.max(lo, Math.floor(v))) : d

/** Server tmux dijalankan di scope sendiri supaya terminal tidak ikut mati saat daemon restart. */
export async function ensureTmux() {
  try {
    await run('tmux', ['has-session', '-t', '=hp'])
  } catch {
    await run('systemd-run', ['--user', '--scope', '--collect', '--quiet', 'tmux', 'new-session', '-d', '-s', 'hp', '-c', homedir()])
  }
}

/** Klien tmux untuk satu HP. Sesi "hp" sendiri tetap hidup di tmux saat koneksi putus. */
export class Terminal {
  private pty: IPty
  private paused = false

  constructor(cols: unknown, rows: unknown, onData: (d: Buffer) => void, onExit: () => void) {
    const { TMUX: _, ...env } = process.env
    this.pty = spawn('tmux', ['new-session', '-A', '-s', 'hp', ';', 'set-option', 'mouse', 'on'], {
      name: 'xterm-256color', cols: clamp(cols, 10, 400, 80), rows: clamp(rows, 5, 200, 24),
      cwd: homedir(), encoding: null, env: { ...env, COLORTERM: 'truecolor' },
    })
    this.pty.onData(d => onData(d as unknown as Buffer))
    this.pty.onExit(onExit)
  }

  write(d: Buffer) { this.pty.write(d.toString('utf8')) }
  resize(cols: unknown, rows: unknown) { this.pty.resize(clamp(cols, 10, 400, 80), clamp(rows, 5, 200, 24)) }
  /** Tahan output saat jaringan tidak sanggup mengikuti. */
  pace(congested: boolean) {
    if (congested === this.paused) return
    this.paused = congested
    if (congested) this.pty.pause()
    else this.pty.resume()
  }
  close() { this.pty.kill() }
}
