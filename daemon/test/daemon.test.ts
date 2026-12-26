import { Phone, until, type Json } from './helpers.ts'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { after, before, test } from 'node:test'
import type { QueryFn } from '../src/claude.ts'

const { saveState } = await import('../src/config.ts')
const auth = await import('../src/auth.ts')
const { Daemon } = await import('../src/server.ts')

const decisions: Json[] = []
const external = new Map<string, string>()

/** Claude palsu: membalas teks bertahap, lalu meminta izin Bash kalau pesannya "izin". */
const fakeQuery = (({ prompt, options }: Json) => {
  let interrupted: (() => void) | undefined
  const gen = (async function* () {
    yield { type: 'system', subtype: 'init', permissionMode: options.permissionMode ?? 'default', model: 'fake', uuid: 'i' }
    let n = 0
    for await (const m of prompt) {
      const id = `m${++n}`
      if (m.message.content === 'gantung') {
        await new Promise<void>(r => { interrupted = r })
        yield { type: 'result', subtype: 'error_during_execution', uuid: `r${n}`, errors: ['x'] }
        continue
      }
      yield { type: 'stream_event', parent_tool_use_id: null, event: { type: 'message_start', message: { id } } }
      for (const t of ['ha', 'lo']) yield { type: 'stream_event', parent_tool_use_id: null, event: { type: 'content_block_delta', index: 0, delta: { type: 'text_delta', text: t } } }
      yield { type: 'assistant', parent_tool_use_id: null, message: { id, content: [{ type: 'text', text: 'halo' }] } }
      if (m.message.content === 'izin') {
        const input = { command: 'rm x' }
        yield { type: 'assistant', parent_tool_use_id: null, message: { id, content: [{ type: 'tool_use', id: `t${n}`, name: 'Bash', input }] } }
        const r = await options.canUseTool('Bash', input, {
          signal: new AbortController().signal, toolUseID: `t${n}`,
          suggestions: [
            { type: 'addRules', rules: [{ toolName: 'Bash', ruleContent: 'rm x' }], behavior: 'allow', destination: 'localSettings' },
            { type: 'setMode', mode: 'acceptEdits', destination: 'session' },
          ],
        })
        decisions.push(r)
        yield { type: 'user', parent_tool_use_id: null, uuid: `u${n}`, message: { content: [{ type: 'tool_result', tool_use_id: `t${n}`, content: 'selesai', is_error: r.behavior === 'deny' }] } }
      }
      yield { type: 'result', subtype: 'success', result: 'halo', uuid: `r${n}` }
    }
  })()
  return Object.assign(gen, {
    interrupt: async () => interrupted?.(), close: () => {}, setPermissionMode: async () => {}, setModel: async () => {},
    supportedCommands: async () => [{ name: 'compact', description: 'Ringkas' }],
  })
}) as unknown as QueryFn

const daemon = new Daemon(fakeQuery, () => external)
let port = 0
let token = ''

async function phone() {
  const p = new Phone(port)
  await p.open()
  const r = await p.call('auth', { token })
  assert.equal(r.ok, true)
  return p
}
const idle = (p: Phone) => p.until(m => m.t === 'notify' && m.kind === 'done')

before(async () => { port = await daemon.listen('127.0.0.1', 0) })
after(() => daemon.close())

test('pairing: sekali pakai, lalu token berlaku', async () => {
  const code = auth.createPairing()
  const a = new Phone(port); await a.open()
  const r = await a.call('pair', { code, name: 'HP uji' })
  assert.equal(r.ok, true)
  token = r.data.token
  const b = new Phone(port); await b.open()
  assert.equal((await b.call('pair', { code, name: 'lain' })).ok, false)
  assert.equal(await until(() => b.closed), 4001)
  assert.ok(!JSON.stringify(auth.listDevices()).includes(token), 'token tidak boleh tersimpan apa adanya')
  await phone()
})

test('pairing: kode kedaluwarsa dan kode salah ditolak', () => {
  const code = auth.createPairing(Date.now() - 6 * 60_000)
  assert.equal(auth.redeemPairing(code, 'x'), null)
  auth.createPairing()
  assert.equal(auth.redeemPairing('salah', 'x'), null)
  assert.equal(auth.redeemPairing(undefined, 'x'), null)
})

test('token salah dan operasi sebelum auth ditolak', async () => {
  for (const [op, args] of [['auth', { token: 'salah' }], ['projects', {}], ['action', { name: 'lock' }]] as const) {
    const p = new Phone(port); await p.open()
    assert.equal((await p.call(op, args)).ok, false)
    assert.equal(await until(() => p.closed), 4001)
  }
})

test('koneksi dari browser (ada Origin) ditolak', async () => {
  const p = new Phone(port, { origin: 'http://jahat.example' })
  await assert.rejects(p.open())
})

test('chat: delta lalu teks final, tanpa duplikat', async () => {
  const p = await phone()
  const s = (await p.call('new', { cwd: tmpdir() })).data.snapshot.id
  assert.equal((await p.call('send', { s, text: 'hai' })).ok, true)
  await idle(p)
  assert.ok(p.events.some(m => m.e?.type === 'delta'))
  const snap = daemon.claude.get(s).snapshot()
  assert.deepEqual(snap.items.map(i => [i.kind, i.text]), [['user', 'hai'], ['text', 'halo']])
  assert.equal(snap.meta.state, 'idle')
})

test('izin: HP putus, izin menunggu, event dikirim ulang, lalu dijawab', async () => {
  const p = await phone()
  const s = (await p.call('new', { cwd: tmpdir() })).data.snapshot
  await p.call('send', { s: s.id, text: 'izin' })
  const first = await p.until(m => m.t === 'ev')
  p.ws.terminate()
  await until(() => daemon.claude.get(s.id).pending.size)

  const q = new Phone(port); await q.open()
  const hello = await q.call('auth', { token })
  assert.equal(hello.data.sessions.find((x: Json) => x.id === s.id).pending, 1)
  const r = await q.call('open', { s: s.id, cwd: tmpdir(), epoch: first.epoch, after: first.seq })
  const seqs = r.data.events.map((e: Json) => e.seq)
  assert.deepEqual(seqs, seqs.map((_: number, i: number) => first.seq + 1 + i), 'event harus lengkap dan urut')
  const perm = r.data.events.find((e: Json) => e.e.type === 'perm').e.perm
  assert.equal(perm.body, 'rm x')
  assert.equal(perm.always, 'Bash(rm x)')

  assert.equal((await q.call('answer', { s: s.id, perm: perm.id, decision: 'always' })).ok, true)
  await idle(q)
  const d = decisions.at(-1)!
  assert.equal(d.behavior, 'allow')
  assert.deepEqual(d.updatedPermissions.map((u: Json) => u.type), ['addRules'], 'mode tidak boleh ikut berubah')
  assert.equal((await q.call('answer', { s: s.id, perm: perm.id, decision: 'allow' })).code, 'gone')
  const tool = daemon.claude.get(s.id).snapshot().items.find(i => i.kind === 'tool')!
  assert.deepEqual([tool.status, tool.output], ['ok', 'selesai'])

  await q.call('send', { s: s.id, text: 'izin' })
  const next = await q.until(m => m.e?.type === 'perm')
  await q.call('answer', { s: s.id, perm: next.e.perm.id, decision: 'deny', message: 'jangan' })
  await until(() => decisions.at(-1)!.behavior === 'deny')
  assert.equal(decisions.at(-1)!.message, 'jangan')
})

test('epoch lama mendapat snapshot penuh', async () => {
  const p = await phone()
  const s = (await p.call('new', { cwd: tmpdir() })).data.snapshot.id
  await p.call('send', { s, text: 'hai' })
  await idle(p)
  const r = await p.call('open', { s, cwd: tmpdir(), epoch: 'lama', after: 1 })
  assert.equal(r.data.snapshot.items.length, 2)
})

test('stop menghentikan tanpa dilaporkan sebagai error', async () => {
  const p = await phone()
  const s = (await p.call('new', { cwd: tmpdir() })).data.snapshot.id
  await p.call('send', { s, text: 'gantung' })
  await new Promise(r => setTimeout(r, 50))
  await p.call('stop', { s })
  await until(() => daemon.claude.get(s).meta.state === 'idle')
  assert.equal(daemon.claude.get(s).snapshot().items.at(-1)!.text, 'Dihentikan')
  assert.ok(!p.events.some(m => m.t === 'notify' && m.kind === 'error'))
})

test('sesi yang terbuka di laptop tidak ditulis tanpa konfirmasi', async () => {
  const p = await phone()
  const s = (await p.call('new', { cwd: tmpdir() })).data.snapshot.id
  external.set(s, 'terminal')
  assert.equal((await p.call('send', { s, text: 'hai' })).code, 'busy_elsewhere')
  assert.equal((await p.call('send', { s, text: 'hai', force: true })).ok, true)
  external.clear()
})

test('argumen berbahaya ditolak', async () => {
  const p = await phone()
  for (const [op, args] of [
    ['action', { name: 'constructor' }], ['action', { name: 'rm -rf' }], ['new', { cwd: '/tidak/ada' }],
    ['new', { cwd: tmpdir(), mode: 'bypassPermissions' }], ['open', { s: '../../etc/passwd' }], ['focus', { address: '0x1" })' }],
  ] as const) assert.equal((await p.call(op, args)).ok, false, `${op} ${JSON.stringify(args)}`)
})

test('ping menerima mode senyap', async () => {
  const p = await phone()
  assert.equal((await p.call('ping', { quiet: true })).ok, true)
  assert.equal((await p.call('ping', { quiet: false })).ok, true)
})

test('revoke langsung mencabut token', () => {
  assert.ok(auth.verifyToken(token))
  auth.revoke('all')
  assert.equal(auth.verifyToken(token), null)
})

test('laptop mematikan sambungan: HP diputus dan ditolak, pairing tetap, lalu bisa lagi', async () => {
  const file = join(tmpdir(), `me-mote-test-${process.pid}.json`)
  const read = (): Json => JSON.parse(readFileSync(file, 'utf8'))
  const code = auth.createPairing()
  const a = new Phone(port); await a.open()
  token = (await a.call('pair', { code, name: 'HP saklar' })).data.token
  daemon.followState(file)
  assert.ok(read().phones.includes('HP saklar'))

  saveState({ remote: false })
  await until(() => a.closed)
  await until(() => !read().remote && read().phones.length === 0)
  await assert.rejects(new Phone(port).open())
  assert.equal(auth.listDevices().length, 1)

  saveState({ remote: true })
  await until(() => read().remote)
  await phone()
  assert.deepEqual(read().phones, ['HP saklar'])
})

test('claude dimatikan: HP tersambung lagi tanpa fitur Claude, dan operasinya ditolak', async () => {
  const a = await phone()
  saveState({ claude: false })
  await until(() => a.closed)
  const b = new Phone(port); await b.open()
  const hello = await b.call('auth', { token })
  assert.ok(!hello.data.features.includes('claude'))
  assert.deepEqual(hello.data.sessions, [])
  assert.equal((await b.call('new', { cwd: tmpdir() })).code, 'off')
  assert.equal((await b.call('ping')).ok, true)
  saveState({ claude: true })
  await until(() => b.closed)
  const c = new Phone(port); await c.open()
  assert.ok((await c.call('auth', { token })).data.features.includes('claude'))
})
