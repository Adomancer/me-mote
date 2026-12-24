import { randomUUID } from 'node:crypto'
import { existsSync, readdirSync, readFileSync, statSync } from 'node:fs'
import { homedir } from 'node:os'
import { basename, join } from 'node:path'
import {
  getSessionInfo, getSessionMessages, listSessions, query,
  type CanUseTool, type PermissionMode, type PermissionResult, type Query, type SDKMessage, type SDKUserMessage,
} from '@anthropic-ai/claude-agent-sdk'
import { config } from './config.ts'
import { ItemBuilder, pickAlways, toPerm } from './items.ts'
import {
  OpError,
  type Answer, type Item, type ItemKind, type LiveInfo, type Meta, type Notify, type Perm, type SeqEvent, type SessionEvent,
} from './protocol.ts'

const MODES = ['default', 'acceptEdits', 'plan', 'auto']
const MAX_ITEMS = 400
const MAX_REPLAY = 2000
const IDLE_CLOSE = 30 * 60_000
const AWAY_CLOSE = 10 * 60_000 // app di HP tidak dibuka: jangan membebani laptop
const DELTA_MS = 60

export type QueryFn = (args: Parameters<typeof query>[0]) => Query
interface Pending { perm: Perm; settle: (a: Answer) => void }
export interface Hooks {
  event(s: Session, ev: SeqEvent): void
  notify(n: Notify): void
  live(): void
  /** Ada HP yang sedang membuka app. */
  open?(): boolean
}

/** Antrean pesan user yang dibaca SDK selama proses Claude hidup. */
class Inbox implements AsyncIterable<SDKUserMessage> {
  private items: SDKUserMessage[] = []
  private wake?: () => void
  private closed = false
  push(m: SDKUserMessage) { this.items.push(m); this.wake?.() }
  close() { this.closed = true; this.wake?.() }
  async *[Symbol.asyncIterator]() {
    for (;;) {
      const next = this.items.shift()
      if (next) yield next
      else if (this.closed) return
      else await new Promise<void>(r => { this.wake = r })
    }
  }
}

function childEnv(): NodeJS.ProcessEnv {
  // Penanda sesi induk harus dibuang kalau daemon dijalankan dari dalam Claude Code
  return Object.fromEntries(Object.entries(process.env).filter(([k]) => k !== 'CLAUDECODE' && !k.startsWith('CLAUDE_CODE_')))
}

export class Session {
  readonly epoch = randomUUID()
  readonly items = new Map<string, Item>()
  readonly pending = new Map<string, Pending>()
  meta: Meta = { state: 'idle', mode: '', model: '', title: '' }
  seq = 0
  finishedAt = 0
  lastActive = Date.now()
  id: string
  cwd: string
  private log: SeqEvent[] = []
  private builder = new ItemBuilder()
  private q?: Query
  private inbox?: Inbox
  private streamId = ''
  private deltas = new Map<string, { kind: ItemKind; text: string }>()
  private deltaTimer?: NodeJS.Timeout
  /** Sudah punya transkrip di disk, jadi proses berikutnya memakai resume. */
  private started: boolean
  private forkFrom?: string
  private stopping = false
  private hooks: Hooks
  private queryFn: QueryFn

  constructor(id: string, cwd: string, hooks: Hooks, queryFn: QueryFn, opts: { started?: boolean; forkFrom?: string; mode?: string; model?: string }) {
    this.id = id
    this.cwd = cwd
    this.hooks = hooks
    this.queryFn = queryFn
    this.started = opts.started ?? false
    this.forkFrom = opts.forkFrom
    if (opts.mode) this.meta.mode = checkMode(opts.mode)
    if (opts.model) this.meta.model = opts.model
  }

  get running() { return !!this.q }
  get onDisk() { return this.started }

  async loadHistory(from = this.id) {
    const messages = await getSessionMessages(from, { dir: this.cwd })
    this.items.clear()
    this.builder = new ItemBuilder()
    for (const m of messages) for (const it of this.builder.from(m)) this.items.set(it.id, it)
    this.builder.abandon()
    this.trim()
    this.meta.title = (await getSessionInfo(from, { dir: this.cwd }).catch(() => undefined))?.summary ?? this.meta.title
  }

  snapshot() {
    this.flushDeltas()
    return {
      id: this.id, cwd: this.cwd, epoch: this.epoch, seq: this.seq, meta: this.meta,
      items: [...this.items.values()], pending: [...this.pending.values()].map(p => p.perm),
    }
  }

  /** Event sesudah `after`, atau null kalau sudah tidak tersimpan dan klien perlu snapshot. */
  replay(epoch: unknown, after: unknown): SeqEvent[] | null {
    this.flushDeltas()
    if (epoch !== this.epoch || typeof after !== 'number' || after > this.seq) return null
    if (after === this.seq) return []
    if (!this.log.length || this.log[0].seq > after + 1) return null
    return this.log.filter(e => e.seq > after)
  }

  private emit(e: SessionEvent) {
    if (e.type !== 'delta') this.flushDeltas()
    // Item bisa berubah lagi nanti; simpan salinannya supaya replay tetap urut
    const ev = { seq: ++this.seq, e: structuredClone(e) }
    this.log.push(ev)
    if (this.log.length > MAX_REPLAY) this.log.splice(0, this.log.length - MAX_REPLAY)
    this.hooks.event(this, ev)
  }

  private put(item: Item) {
    this.items.set(item.id, item)
    this.trim()
    this.emit({ type: 'item', item })
  }

  private trim() {
    for (const k of this.items.keys()) {
      if (this.items.size <= MAX_ITEMS) break
      this.items.delete(k)
    }
  }

  private setMeta(p: Partial<Meta>) {
    const next = { ...this.meta, ...p }
    if (JSON.stringify(next) === JSON.stringify(this.meta)) return
    this.meta = next
    this.emit({ type: 'meta', meta: next })
    this.hooks.live()
  }

  private delta(id: string, kind: ItemKind, text: string) {
    const d = this.deltas.get(id) ?? { kind, text: '' }
    d.text += text
    this.deltas.set(id, d)
    this.deltaTimer ??= setTimeout(() => this.flushDeltas(), DELTA_MS)
  }

  private flushDeltas() {
    clearTimeout(this.deltaTimer)
    this.deltaTimer = undefined
    const batch = [...this.deltas]
    this.deltas.clear()
    for (const [id, d] of batch) {
      const it = this.items.get(id) ?? { id, kind: d.kind, text: '' }
      it.text += d.text
      this.items.set(id, it)
      this.emit({ type: 'delta', id, kind: d.kind, text: d.text })
    }
  }

  send(text: string) {
    this.lastActive = Date.now()
    if (!this.q) this.start()
    const uuid = randomUUID()
    if (!this.meta.title) this.meta.title = text.slice(0, 80)
    this.put({ id: uuid, kind: 'user', text })
    this.inbox!.push({ type: 'user', uuid, parent_tool_use_id: null, message: { role: 'user', content: text } })
    if (this.meta.state === 'idle') this.setMeta({ state: 'running' })
  }

  private start() {
    const inbox = new Inbox()
    const from = this.forkFrom ?? (this.started ? this.id : undefined)
    const q = this.queryFn({
      prompt: inbox,
      options: {
        cwd: this.cwd,
        env: childEnv(),
        pathToClaudeCodeExecutable: config.claudePath,
        includePartialMessages: true,
        canUseTool: this.canUseTool,
        permissionMode: (this.meta.mode || undefined) as PermissionMode | undefined,
        model: this.meta.model || undefined,
        ...(from ? { resume: from } : { sessionId: this.id }),
        ...(this.forkFrom ? { forkSession: true, sessionId: this.id } : {}),
      },
    })
    this.inbox = inbox
    this.q = q
    void this.pump(q)
  }

  private async pump(q: Query) {
    let error: string | undefined
    try {
      for await (const m of q) this.handle(m)
    } catch (e) {
      error = e instanceof Error ? e.message : String(e)
    }
    if (this.q !== q) return
    this.q = undefined
    this.inbox = undefined
    const busy = this.meta.state !== 'idle'
    this.settleAll('Proses Claude berhenti')
    for (const t of this.builder.abandon()) this.put(t)
    if (error || busy) {
      const text = error ?? 'Proses Claude berhenti sebelum selesai'
      this.put({ id: randomUUID(), kind: 'error', text })
      this.hooks.notify({ kind: 'error', s: this.id, title: this.meta.title || basename(this.cwd), body: text })
    }
    this.setMeta({ state: 'idle' })
  }

  private handle(m: SDKMessage) {
    this.lastActive = Date.now()
    switch (m.type) {
      case 'system':
        if (m.subtype === 'init') {
          this.started = true
          this.forkFrom = undefined
          this.setMeta({ mode: m.permissionMode, model: this.meta.model || m.model })
        } else if (m.subtype === 'status' && m.permissionMode) this.setMeta({ mode: m.permissionMode })
        else if (m.subtype === 'compact_boundary') this.put({ id: m.uuid, kind: 'info', text: 'Percakapan diringkas' })
        break
      case 'stream_event': {
        if (m.parent_tool_use_id) break
        const e = m.event
        if (e.type === 'message_start') this.streamId = e.message.id
        else if (e.type === 'content_block_delta') {
          const id = `${this.streamId}:${e.index}`
          if (e.delta.type === 'text_delta') this.delta(id, 'text', e.delta.text)
          else if (e.delta.type === 'thinking_delta') this.delta(id, 'thinking', e.delta.thinking)
        }
        break
      }
      case 'assistant':
        // Teks final menggantikan hasil delta, jadi sisa delta tidak boleh ditambahkan sesudahnya
        this.flushDeltas()
        for (const it of this.builder.from(m)) this.put(it)
        if (this.meta.state === 'idle') this.setMeta({ state: 'running' })
        break
      case 'user': {
        const own = m.uuid && this.items.has(m.uuid)
        for (const it of this.builder.from(m)) if (!(own && it.kind === 'user')) this.put(it)
        break
      }
      case 'result': {
        this.finishedAt = Date.now()
        if (this.stopping) {
          this.stopping = false
          for (const t of this.builder.abandon()) this.put(t)
          this.put({ id: m.uuid, kind: 'info', text: 'Dihentikan' })
          this.setMeta({ state: 'idle' })
          break
        }
        if (m.subtype !== 'success') {
          const text = m.errors?.join('\n') || m.subtype
          this.put({ id: m.uuid, kind: 'error', text })
        }
        this.setMeta({ state: 'idle' })
        const body = m.subtype === 'success' ? m.result : 'Berhenti karena error'
        this.hooks.notify({
          kind: m.subtype === 'success' ? 'done' : 'error', s: this.id,
          title: this.meta.title || basename(this.cwd), body: body.slice(0, 200),
        })
        void getSessionInfo(this.id, { dir: this.cwd })
          .then(i => { if (i?.summary) this.setMeta({ title: i.summary }) })
          .catch(() => {})
        break
      }
    }
  }

  private canUseTool: CanUseTool = (tool, input, o) =>
    new Promise<PermissionResult>(resolve => {
      const always = o.suppressAlwaysAllowRule ? null : pickAlways(o.suggestions)
      const perm = toPerm(o.toolUseID, tool, input, o.decisionReason, always?.label)
      const done = (r: PermissionResult) => {
        if (!this.pending.delete(perm.id)) return
        o.signal.removeEventListener('abort', onAbort)
        this.emit({ type: 'permDone', id: perm.id })
        if (this.meta.state === 'waiting' && !this.pending.size) this.setMeta({ state: 'running' })
        else this.hooks.live()
        resolve(r)
      }
      const onAbort = () => done({ behavior: 'deny', message: 'Dibatalkan' })
      const settle = (a: Answer) => {
        if (a.decision === 'deny') return done({ behavior: 'deny', message: a.message || 'Ditolak oleh user' })
        done({
          behavior: 'allow',
          updatedInput: perm.questions ? { ...input, answers: a.answers ?? {} } : input,
          ...(a.decision === 'always' && always ? { updatedPermissions: always.updates } : {}),
        })
      }
      this.pending.set(perm.id, { perm, settle })
      o.signal.addEventListener('abort', onAbort, { once: true })
      this.emit({ type: 'perm', perm })
      this.setMeta({ state: 'waiting' })
      this.hooks.notify({
        kind: 'perm', s: this.id, title: perm.questions ? 'Claude bertanya' : `Claude minta izin: ${tool}`,
        body: perm.title || perm.body.slice(0, 200),
      })
    })

  answer(id: unknown, a: Answer) {
    const p = this.pending.get(String(id))
    if (!p) throw new OpError('gone', 'Permintaan ini sudah tidak berlaku')
    if (!['allow', 'always', 'deny'].includes(a.decision)) throw new OpError('bad', 'Jawaban tidak dikenal')
    p.settle(a)
  }

  private settleAll(message: string) {
    for (const p of [...this.pending.values()]) p.settle({ decision: 'deny', message })
  }

  async stop() {
    if (!this.q || this.meta.state === 'idle') return
    this.stopping = true
    this.settleAll('Dihentikan oleh user')
    await this.q.interrupt()
  }

  async setMode(mode: unknown) {
    const m = checkMode(mode)
    await this.q?.setPermissionMode(m as PermissionMode)
    this.setMeta({ mode: m })
  }

  async setModel(model: unknown) {
    if (typeof model !== 'string' || !/^[\w.[\]-]{1,80}$/.test(model)) throw new OpError('bad', 'Model tidak valid')
    await this.q?.setModel(model)
    this.setMeta({ model })
  }

  async commands() {
    return this.q ? (await this.q.supportedCommands()).map(c => ({ name: c.name, description: c.description.slice(0, 160) })) : null
  }

  close() {
    const q = this.q
    this.q = undefined // pump() tidak perlu melaporkan penutupan yang disengaja
    this.settleAll('Sesi ditutup')
    this.inbox?.close()
    this.inbox = undefined
    q?.close()
    for (const t of this.builder.abandon()) this.put(t)
    this.setMeta({ state: 'idle' })
  }

  info(): LiveInfo {
    return { id: this.id, cwd: this.cwd, ...this.meta, pending: this.pending.size, finishedAt: this.finishedAt }
  }
}

function checkMode(m: unknown): string {
  if (typeof m !== 'string' || !MODES.includes(m)) throw new OpError('bad', 'Mode izin tidak dikenal')
  return m
}

/** Sesi yang sedang dibuka proses Claude lain (terminal atau Antigravity), bukan anak daemon ini. */
export function externalSessions(dir = join(homedir(), '.claude/sessions')): Map<string, string> {
  const out = new Map<string, string>()
  let files: string[] = []
  try { files = readdirSync(dir).filter(f => /^\d+\.json$/.test(f)) } catch { return out }
  for (const f of files) {
    try {
      const j = JSON.parse(readFileSync(join(dir, f), 'utf8')) as { pid: number; sessionId: string; entrypoint?: string }
      const stat = readFileSync(`/proc/${j.pid}/stat`, 'utf8') // gagal = proses sudah mati
      const ppid = Number(stat.slice(stat.lastIndexOf(')') + 2).split(' ')[1])
      if (ppid !== process.pid) out.set(j.sessionId, j.entrypoint === 'claude-vscode' ? 'Antigravity' : 'terminal')
    } catch { /* file basi */ }
  }
  return out
}

export function checkDir(dir: unknown): string {
  if (typeof dir !== 'string' || !dir.startsWith('/') || !existsSync(dir) || !statSync(dir).isDirectory())
    throw new OpError('bad', 'Folder tidak ditemukan')
  return dir
}

export class Claude {
  readonly sessions = new Map<string, Session>()
  private commandCache = new Map<string, unknown>()
  private hooks: Hooks
  private queryFn: QueryFn
  private external: () => Map<string, string>

  constructor(hooks: Hooks, queryFn: QueryFn = query, external = externalSessions) {
    this.hooks = hooks
    this.queryFn = queryFn
    this.external = external
    setInterval(() => this.reap(), 60_000).unref()
  }

  reap(now = Date.now()) {
    const limit = this.hooks.open?.() === false ? AWAY_CLOSE : IDLE_CLOSE
    for (const s of this.sessions.values())
      if (s.running && s.meta.state === 'idle' && now - s.lastActive > limit) s.close()
  }

  projects() {
    return readdirSync(config.projectsDir, { withFileTypes: true })
      .filter(d => d.isDirectory() && !d.name.startsWith('.'))
      .map(d => ({ name: d.name, path: join(config.projectsDir, d.name) }))
      .map(p => ({ ...p, modified: statSync(p.path).mtimeMs }))
      .sort((a, b) => b.modified - a.modified)
  }

  async list(dir: unknown) {
    const external = this.external()
    const list = await listSessions({ ...(dir ? { dir: checkDir(dir) } : {}), limit: 40 })
    const rows = list.map(s => ({
      id: s.sessionId, title: s.summary, cwd: s.cwd ?? String(dir ?? ''), modified: s.lastModified,
      external: external.get(s.sessionId) ?? null, state: this.sessions.get(s.sessionId)?.meta.state ?? null,
    }))
    return rows
  }

  get(id: unknown): Session {
    const s = this.sessions.get(String(id))
    if (!s) throw new OpError('gone', 'Sesi belum dibuka')
    return s
  }

  create(cwd: unknown, mode?: string, model?: string): Session {
    const s = new Session(randomUUID(), checkDir(cwd), this.hooks, this.queryFn, { mode: mode || undefined, model: model || undefined })
    this.sessions.set(s.id, s)
    return s
  }

  async open(id: unknown, cwd: unknown): Promise<Session> {
    if (typeof id !== 'string' || !/^[0-9a-f-]{36}$/.test(id)) throw new OpError('bad', 'ID sesi tidak valid')
    const cur = this.sessions.get(id)
    // Sesi yang tidak punya proses mungkin sudah bertambah dari laptop, jadi dibaca ulang dari disk
    if (cur && (cur.running || !cur.onDisk)) return cur
    const s = new Session(id, checkDir(cwd ?? cur?.cwd), this.hooks, this.queryFn, { started: true, mode: cur?.meta.mode, model: cur?.meta.model })
    await s.loadHistory()
    this.sessions.set(id, s)
    return s
  }

  send(id: unknown, text: unknown, force: unknown) {
    const s = this.get(id)
    if (typeof text !== 'string' || !text.trim()) throw new OpError('bad', 'Pesan kosong')
    const where = !s.running && !force && this.external().get(s.id)
    if (where) throw new OpError('busy_elsewhere', `Sesi ini masih terbuka di ${where}`)
    s.send(text)
  }

  async fork(id: unknown): Promise<Session> {
    const src = this.get(id)
    const s = new Session(randomUUID(), src.cwd, this.hooks, this.queryFn, { forkFrom: src.id, mode: src.meta.mode, model: src.meta.model })
    await s.loadHistory(src.id)
    this.sessions.set(s.id, s)
    return s
  }

  async commands(id: unknown) {
    const s = this.get(id)
    const fresh = await s.commands()
    if (fresh) this.commandCache.set(s.cwd, fresh)
    return fresh ?? this.commandCache.get(s.cwd) ?? []
  }

  live(): LiveInfo[] {
    return [...this.sessions.values()].filter(s => s.running || s.pending.size).map(s => s.info())
  }

  closeAll() {
    for (const s of this.sessions.values()) if (s.running) s.close()
  }
}
