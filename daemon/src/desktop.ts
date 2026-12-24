import { execFile } from 'node:child_process'
import { promisify } from 'node:util'

const exec = promisify(execFile)

/**
 * Environment sesi desktop. Service bisa hidup sebelum Hyprland, jadi WAYLAND_DISPLAY dkk
 * dibaca dari systemd saat dibutuhkan, bukan diwarisi saat start.
 */
export async function desktopEnv(): Promise<NodeJS.ProcessEnv> {
  const { stdout } = await exec('systemctl', ['--user', 'show-environment'])
  const env = { ...process.env }
  for (const line of stdout.split('\n')) {
    const m = /^(WAYLAND_DISPLAY|DISPLAY|HYPRLAND_INSTANCE_SIGNATURE|XDG_CURRENT_DESKTOP|XDG_SESSION_TYPE)=(.*)$/.exec(line)
    if (m) env[m[1]] = m[2]
  }
  return env
}

export async function run(cmd: string, args: string[], timeout = 5000): Promise<string> {
  const { stdout } = await exec(cmd, args, { env: await desktopEnv(), timeout, maxBuffer: 8 << 20 })
  return stdout.trim()
}

let lua: boolean | undefined
/** Kirim dispatch dalam sintaks yang dipakai Hyprland saat ini (config Lua atau hyprlang). */
export async function dispatch(classic: string[], expr: string): Promise<void> {
  lua ??= /lua/i.test(await run('hyprctl', ['status']).catch(() => ''))
  const out = await run('hyprctl', ['dispatch', ...(lua ? [expr] : classic)])
  if (out !== 'ok') throw new Error(`hyprctl: ${out}`)
}

export interface Win { address: string; class: string; title: string; focused: boolean }

export async function windows(): Promise<Win[]> {
  const list = JSON.parse(await run('hyprctl', ['clients', '-j'])) as
    { address: string; class: string; title: string; mapped: boolean; focusHistoryID: number }[]
  return list
    .filter(w => w.mapped && w.class)
    .sort((a, b) => a.focusHistoryID - b.focusHistoryID)
    .map(w => ({ address: w.address, class: w.class, title: w.title, focused: w.focusHistoryID === 0 }))
}

export async function focusWindow(address: unknown): Promise<void> {
  if (typeof address !== 'string' || !/^0x[0-9a-f]+$/.test(address)) throw new Error('Alamat jendela tidak valid')
  await dispatch(['focuswindow', `address:${address}`], `hl.dsp.focus({ window = "address:${address}" })`)
}

export const screenOn = () => dispatch(['dpms', 'on'], 'hl.dsp.dpms({ action = "enable" })')
