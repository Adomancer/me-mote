import type { Item, Perm, Question } from './protocol.ts'

const MAX_BODY = 12_000
const MAX_OUTPUT = 4_000

export const cut = (s: string, max: number) =>
  s.length <= max ? s : `${s.slice(0, max)}\n… (${s.length - max} karakter lagi)`

const str = (v: unknown) => (typeof v === 'string' ? v : v == null ? '' : JSON.stringify(v, null, 2))
const mark = (sign: string, v: unknown) => str(v).split('\n').map(l => `${sign} ${l}`).join('\n')

/** Judul singkat dan isi sebuah pemanggilan tool. Baris "- " / "+ " diwarnai sebagai diff di HP. */
export function describeTool(name: string, input: Record<string, unknown>): { title: string; body: string } {
  const file = str(input.file_path ?? input.notebook_path)
  let title = file || str(input.description ?? input.pattern ?? input.query ?? input.url ?? input.skill)
  let body = ''
  switch (name) {
    case 'Bash':
      title = str(input.description) || str(input.command).split('\n')[0]
      body = str(input.command)
      break
    case 'Edit':
      body = `${mark('-', input.old_string)}\n${mark('+', input.new_string)}`
      break
    case 'Write':
      body = mark('+', input.content)
      break
    case 'Read':
    case 'Glob':
      break
    case 'ExitPlanMode':
      title = 'Rencana siap'
      body = str(input.plan)
      break
    case 'AskUserQuestion':
      title = ((input.questions as Question[] | undefined) ?? []).map(q => q.question).join(' · ')
      break
    default:
      body = str(input)
  }
  return { title: cut(title, 300), body: cut(body, MAX_BODY) }
}

/** Buang pembungkus internal Claude Code dari pesan user; '' berarti tidak perlu ditampilkan. */
export function cleanUserText(s: string): string {
  const cmd = /<command-name>([\s\S]*?)<\/command-name>/.exec(s)
  if (cmd) {
    const args = /<command-args>([\s\S]*?)<\/command-args>/.exec(s)
    return `${cmd[1].trim()} ${args?.[1].trim() ?? ''}`.trim()
  }
  return s
    .replace(/<(system-reminder|local-command-caveat|local-command-stdout|local-command-stderr|ide_opened_file|ide_selection|task-notification|command-message)>[\s\S]*?<\/\1>/g, '')
    .trim()
}

interface Block {
  type: string
  text?: string
  thinking?: string
  id?: string
  name?: string
  input?: Record<string, unknown>
  tool_use_id?: string
  content?: unknown
  is_error?: boolean
}
interface Msg { type: string; uuid?: string; parent_tool_use_id?: string | null; isSynthetic?: boolean; message?: unknown }

function resultText(content: unknown): string {
  if (typeof content === 'string') return content
  if (!Array.isArray(content)) return ''
  return (content as Block[]).map(b => (b.type === 'text' ? b.text ?? '' : `[${b.type}]`)).join('\n')
}

/**
 * Ubah pesan SDK menjadi item tampilan. Dipakai untuk riwayat maupun sesi langsung.
 * Satu pesan API bisa datang sebagai beberapa pesan SDK (satu per blok), jadi nomor blok dihitung sendiri
 * supaya id-nya sama dengan id delta streaming.
 */
export class ItemBuilder {
  private blocks = new Map<string, number>()
  private tools = new Map<string, Item>()

  from(m: Msg): Item[] {
    if (m.parent_tool_use_id) return [] // isi subagent tidak ditampilkan, cukup tool Agent-nya
    const msg = m.message as { id?: string; content?: string | Block[] } | undefined
    if (!msg?.content) return []
    const content: Block[] = typeof msg.content === 'string' ? [{ type: 'text', text: msg.content }] : msg.content
    const out: Item[] = []
    if (m.type === 'assistant') {
      const mid = msg.id ?? m.uuid ?? ''
      for (const b of content) {
        const n = this.blocks.get(mid) ?? 0
        this.blocks.set(mid, n + 1)
        const id = `${mid}:${n}`
        if (b.type === 'text' && b.text?.trim()) out.push({ id, kind: 'text', text: b.text })
        else if (b.type === 'thinking' && b.thinking?.trim()) out.push({ id, kind: 'thinking', text: b.thinking })
        else if (b.type === 'tool_use' && b.id) {
          const d = describeTool(b.name ?? '', b.input ?? {})
          const item: Item = { id: b.id, kind: 'tool', name: b.name, title: d.title, text: d.body, status: 'running' }
          this.tools.set(b.id, item)
          out.push(item)
        }
      }
    } else if (m.type === 'user') {
      const texts: string[] = []
      for (const b of content) {
        if (b.type === 'tool_result' && b.tool_use_id) {
          const t = this.tools.get(b.tool_use_id)
          if (!t) continue
          t.status = b.is_error ? 'error' : 'ok'
          t.output = cut(resultText(b.content), MAX_OUTPUT)
          out.push(t)
        } else if (b.type === 'text' && b.text) texts.push(b.text)
        else if (b.type === 'image') texts.push('[gambar]')
      }
      const text = m.isSynthetic ? '' : cleanUserText(texts.join('\n'))
      if (text) out.push({ id: m.uuid ?? crypto.randomUUID(), kind: 'user', text })
    }
    return out
  }

  /** Tandai tool yang tidak pernah selesai (sesi dihentikan). */
  abandon(): Item[] {
    const left = [...this.tools.values()].filter(t => t.status === 'running')
    for (const t of left) t.status = 'error'
    return left
  }
}

interface Suggestion { type: string; mode?: string; rules?: { toolName: string; ruleContent?: string }[]; directories?: string[] }

/**
 * Pilih saran izin untuk tombol "Selalu izinkan". Kalau ada aturan spesifik, pergantian mode tidak ikut
 * diterapkan diam-diam; kalau adanya hanya pergantian mode, tombolnya menyebutkan itu.
 */
export function pickAlways<T extends Suggestion>(suggestions: T[] = []): { label: string; updates: T[] } | null {
  const rules = suggestions.filter(s => s.type === 'addRules')
  if (rules.length) {
    const names = rules.flatMap(s => s.rules ?? []).map(r => (r.ruleContent ? `${r.toolName}(${r.ruleContent})` : r.toolName))
    const dirs = suggestions.filter(s => s.type === 'addDirectories')
    return {
      label: [...names, ...dirs.flatMap(s => s.directories ?? []).map(d => `akses ${d}`)].join(', '),
      updates: [...rules, ...dirs],
    }
  }
  const edits = suggestions.filter(s => s.type === 'setMode' && s.mode === 'acceptEdits')
  return edits.length ? { label: 'Terima semua edit di sesi ini', updates: edits } : null
}

export function toPerm(id: string, tool: string, input: Record<string, unknown>, reason?: string, always?: string): Perm {
  const d = describeTool(tool, input)
  return {
    id, tool, title: d.title, body: d.body, reason, always,
    questions: tool === 'AskUserQuestion' ? (input.questions as Question[]) : undefined,
  }
}
