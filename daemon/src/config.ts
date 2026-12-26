import { mkdirSync, readFileSync, renameSync, writeFileSync } from 'node:fs'
import { homedir, hostname } from 'node:os'
import { join } from 'node:path'

export const configDir = process.env.CONTROL_CONFIG_DIR ?? join(homedir(), '.config/control')

export function readJson<T>(name: string, fallback: T): T {
  try {
    return JSON.parse(readFileSync(join(configDir, name), 'utf8')) as T
  } catch (e) {
    if ((e as NodeJS.ErrnoException).code === 'ENOENT') return fallback
    throw e
  }
}

export function writeJson(name: string, value: unknown): void {
  mkdirSync(configDir, { recursive: true, mode: 0o700 })
  const path = join(configDir, name)
  writeFileSync(path + '.tmp', JSON.stringify(value, null, 2), { mode: 0o600 })
  renameSync(path + '.tmp', path)
}

/** Pilihan yang bisa diubah dari HP dan dari laptop. Daemon memantau file ini. */
export interface State { remote: boolean; standby: boolean; claude: boolean }
export const readState = (): State => ({ remote: true, standby: false, claude: false, ...readJson<Partial<State>>('state.json', {}) })
export const saveState = (change: Partial<State>) => writeJson('state.json', { ...readState(), ...change })

export const config = {
  port: 8765,
  name: hostname(),
  projectsDir: join(homedir(), 'Documents/project'),
  claudePath: join(homedir(), '.local/bin/claude'),
  antigravityPath: '/opt/antigravity-ide-Linux/antigravity-ide',
  sites: [
    { name: 'YouTube', url: 'https://www.youtube.com' },
    { name: 'Netflix', url: 'https://www.netflix.com' },
    { name: 'Disney+', url: 'https://www.disneyplus.com' },
    { name: 'Prime Video', url: 'https://www.primevideo.com' },
    { name: 'Twitch', url: 'https://www.twitch.tv' },
  ],
  ...readJson<Record<string, never>>('config.json', {}),
}
