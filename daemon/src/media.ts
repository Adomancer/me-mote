import { run } from './desktop.ts'
import { OpError } from './protocol.ts'

const FIELDS = ['playerInstance', 'status', 'title', 'artist', 'position', 'mpris:length']

export interface Media { player: string; playing: boolean; title: string; artist: string; position: number; length: number; seek: boolean }

/** Baris `playerctl -a metadata`; yang sedang diputar didahulukan. */
export function parseMedia(out: string): Omit<Media, 'seek'> | null {
  const all = out.split('\n').filter(Boolean).map(l => {
    const [player, status, title = '', artist = '', pos, len] = l.split('\t')
    const sec = (v?: string) => Math.max(0, Math.round(Number(v ?? 0) / 1e6)) || 0
    return { player, playing: status === 'Playing', title, artist, position: sec(pos), length: sec(len), stopped: status === 'Stopped' }
  }).filter(m => m.player && !m.stopped)
  const best = all.find(m => m.playing) ?? all[0]
  if (!best) return null
  const { stopped: _, ...m } = best
  return m
}

/** Pemutar media laptop (MPRIS): Firefox, mpv, VLC, Spotify. Null kalau tidak ada yang diputar. */
export async function media(): Promise<Media | null> {
  const m = parseMedia(await run('playerctl', ['-a', 'metadata', '-f', FIELDS.map(f => `{{${f}}}`).join('\t')]).catch(() => ''))
  if (!m) return null
  const can = await run('busctl', ['--user', 'get-property', `org.mpris.MediaPlayer2.${m.player}`, '/org/mpris/MediaPlayer2', 'org.mpris.MediaPlayer2.Player', 'CanSeek']).catch(() => '')
  return { ...m, seek: can === 'b true' }
}

export async function mediaDo(what: unknown, value: unknown): Promise<Media | null> {
  const m = await media()
  if (!m) throw new OpError('no_media', 'Tidak ada yang sedang diputar')
  const p = (...a: string[]) => run('playerctl', ['-p', m.player, ...a])
  const n = typeof value === 'number' && Number.isFinite(value) ? Math.round(value) : 0
  if (what === 'toggle') await p('play-pause')
  else if (what === 'play' || what === 'pause') await p(what)
  else if (what === 'by') await p('position', `${Math.abs(n)}${n < 0 ? '-' : '+'}`)
  else if (what === 'to') await p('position', String(Math.max(0, n)))
  else throw new OpError('bad', 'Aksi media tidak dikenal')
  await new Promise(r => setTimeout(r, 250)) // pemutar melaporkan keadaan barunya sedikit terlambat
  return media()
}
