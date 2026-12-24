// Bentuk pesan antara daemon dan HP. Cerminan Kotlin: android/.../net/Protocol.kt
//
// Teks (JSON)
//   HP -> daemon : { id, op, ...argumen }            pesan pertama wajib op "auth" atau "pair"
//   daemon -> HP : { t: "res", id, ok, data | error, code? }
//                  { t: "ev", s, epoch, seq, e }     event satu sesi Claude
//                  { t: "notify", kind, s, title, body }
//                  { t: "live", sessions }           ringkasan sesi yang hidup di daemon
//                  { t: "look", look }               palet dan wallpaper me-shell berubah
//                  { t: "screen", state, message? } | { t: "term", state }
//                  { t: "nonton", state: "taken" | "error", message? }
// Biner: byte pertama = kanal
export const CH_VIDEO = 1 // daemon -> HP: [1][flag: 1 = keyframe, 2 = ada waktu][waktu, 8 byte mikrodetik][H.264 Annex-B]
export const CH_TERM = 2 // dua arah: [2][byte terminal]
export const CH_AUDIO = 3 // daemon -> HP: [3][waktu, 8 byte mikrodetik][PCM 48 kHz stereo s16le]

export type ItemKind = 'user' | 'text' | 'thinking' | 'tool' | 'info' | 'error'
export interface Item {
  id: string
  kind: ItemKind
  text: string
  name?: string
  title?: string
  status?: 'running' | 'ok' | 'error'
  output?: string
}

export interface Question {
  question: string
  header: string
  multiSelect: boolean
  options: { label: string; description: string }[]
}
export interface Perm {
  id: string
  tool: string
  title: string
  body: string
  reason?: string
  /** Keterangan tombol "Selalu izinkan"; kosong = tombol tidak ditampilkan. */
  always?: string
  questions?: Question[]
}

export type SessionState = 'idle' | 'running' | 'waiting'
export interface Meta {
  state: SessionState
  mode: string
  model: string
  title: string
}
export type SessionEvent =
  | { type: 'item'; item: Item }
  | { type: 'delta'; id: string; kind: ItemKind; text: string }
  | { type: 'meta'; meta: Meta }
  | { type: 'perm'; perm: Perm }
  | { type: 'permDone'; id: string }
export interface SeqEvent { seq: number; e: SessionEvent }

export interface Answer {
  decision: 'allow' | 'always' | 'deny'
  message?: string
  answers?: Record<string, string>
}

export interface LiveInfo extends Meta {
  id: string
  cwd: string
  pending: number
  finishedAt: number
}

export interface Notify { kind: 'perm' | 'done' | 'error'; s: string; title: string; body: string }

export class OpError extends Error {
  code: string
  constructor(code: string, message: string) {
    super(message)
    this.code = code
  }
}
