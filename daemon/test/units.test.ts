import './helpers.ts'
import { parseMedia } from '../src/media.ts'
import assert from 'node:assert/strict'
import { test } from 'node:test'
import { siteUrl } from '../src/actions.ts'
import { Claude, type QueryFn } from '../src/claude.ts'
import { CaptureClock, RtpH264 } from '../src/rtp.ts'
import { Nonton, type Laptop } from '../src/nonton.ts'
import { cleanUserText, describeTool, ItemBuilder, pickAlways } from '../src/items.ts'

const rtp = (seq: number, ts: number, last: boolean, ...body: number[]) =>
  Buffer.from([0x80, 96 | (last ? 128 : 0), seq >> 8, seq & 255, 0, 0, ts >> 8, ts & 255, 0, 0, 0, 0, ...body])

test('RTP H.264 disusun menjadi frame, dan paket hilang menunggu keyframe', () => {
  const got: [boolean, string, number][] = []
  const p = new RtpH264((k, au, ts) => got.push([k, au.toString('hex'), ts]))
  p.push(rtp(65534, 1, false, 24, 0, 2, 0x67, 1, 0, 2, 0x68, 2)) // SPS dan PPS dalam satu paket
  p.push(rtp(65535, 1, false, 0x7c, 0x85, 3, 4)) // IDR dipecah dua
  p.push(rtp(0, 1, true, 0x7c, 0x45, 5))
  p.push(rtp(1, 2, true, 0x61, 9))
  p.push(rtp(3, 3, true, 0x61, 8)) // nomor 2 hilang
  p.push(rtp(4, 4, true, 0x65, 7))
  assert.deepEqual(got, [
    [true, '000000016701' + '000000016802' + '0000000165030405', 1], [false, '000000016109', 2], [true, '000000016507', 4],
  ])
})

test('waktu tangkap mengikuti frame tercepat dan melewati putaran 32 bit', () => {
  const c = new CaptureClock()
  assert.equal(c.at(2 ** 32 - 9000, 600_000), 600_000)
  assert.equal(Math.round(c.at(0, 650_000)), 650_000) // 100 ms kemudian menurut kamera, baru 50 ms menurut jam: antrean awal habis
  assert.equal(Math.round(c.at(9000, 780_000)), 750_000)
})

test('pesan internal Claude Code tidak tampil', () => {
  assert.equal(cleanUserText('<system-reminder>x</system-reminder>\nhalo'), 'halo')
  assert.equal(cleanUserText('<command-name>/model</command-name><command-args>opus</command-args>'), '/model opus')
  assert.equal(cleanUserText('<local-command-stdout>ok</local-command-stdout>'), '')
})

test('Edit tampil sebagai diff', () => {
  const d = describeTool('Edit', { file_path: '/a.ts', old_string: 'a\nb', new_string: 'c' })
  assert.deepEqual(d, { title: '/a.ts', body: '- a\n- b\n+ c' })
})

test('blok yang datang terpisah mendapat id sesuai indeks streaming; isi subagent dilewati', () => {
  const b = new ItemBuilder()
  const a = (content: object[], parent: string | null = null) =>
    b.from({ type: 'assistant', parent_tool_use_id: parent, message: { id: 'm', content } })
  assert.equal(a([{ type: 'thinking', thinking: '' }]).length, 0)
  assert.equal(a([{ type: 'text', text: 'x' }], 'agent').length, 0)
  assert.equal(a([{ type: 'text', text: 'x' }])[0].id, 'm:1')
})

test('pickAlways: ganti mode hanya kalau tidak ada aturan', () => {
  const mode = { type: 'setMode', mode: 'acceptEdits' }
  assert.equal(pickAlways([mode])?.label, 'Terima semua edit di sesi ini')
  assert.equal(pickAlways([{ type: 'addRules', rules: [{ toolName: 'WebFetch' }] }, mode])?.updates.length, 1)
  assert.equal(pickAlways([]), null)
})

test('media yang sedang diputar didahulukan', () => {
  assert.equal(parseMedia(''), null)
  assert.equal(parseMedia('mpv\tStopped\t\t\t\t'), null)
  const m = parseMedia('vlc\tPaused\tA\t\t1000000\t\nfirefox.i1\tPlaying\tFilm | bagian 1\tKanal\t61500000\t7200000000')!
  assert.deepEqual(m, { player: 'firefox.i1', playing: true, title: 'Film | bagian 1', artist: 'Kanal', position: 62, length: 7200 })
})

test('situs: nama dari daftar atau alamat http(s) saja', () => {
  assert.equal(siteUrl('YouTube'), 'https://www.youtube.com/')
  assert.equal(siteUrl(' vidio.com/live '), 'https://vidio.com/live')
  for (const bad of ['', undefined, '--profile', 'about:config', 'file:///etc/passwd', 'javascript:alert(1)', 'moz-extension://a.b/c'])
    assert.throws(() => siteUrl(bad), /tidak valid/, String(bad))
})

function fakeLaptop() {
  const s = { muted: false, light: 500, awake: false, playing: true, log: [] as string[], broken: false }
  const laptop: Laptop = {
    sink: async () => ({ name: 'speaker', muted: s.muted }),
    mute: async (_, on) => { if (s.broken) throw new Error('rusak'); s.muted = on; s.log.push(on ? 'bisu' : 'bunyi') },
    light: async () => s.light,
    setLight: async v => { s.light = v },
    awake: async () => s.awake,
    setAwake: async on => { s.awake = on },
    pause: async () => { s.playing = false; s.log.push('jeda') },
  }
  return { s, laptop }
}

test('nonton: laptop kembali seperti semula setelah berganti-ganti mode', async () => {
  const { s, laptop } = fakeLaptop()
  const n = new Nonton(laptop)
  await n.apply({ out: 'hp', dim: true })
  assert.deepEqual([s.muted, s.light, s.awake], [true, 0, true])
  await n.apply({ out: 'dua', dim: true })
  await n.apply({ out: 'hp', dim: false })
  assert.deepEqual([s.muted, s.light], [true, 500])
  assert.equal(await n.restore(), true)
  assert.deepEqual([s.muted, s.light, s.awake, s.playing], [false, 500, false, true])
})

test('nonton: laptop yang memang bisu tetap bisu', async () => {
  const { s, laptop } = fakeLaptop()
  s.muted = true
  const n = new Nonton(laptop)
  await n.apply({ out: 'dua', dim: false })
  assert.equal(s.muted, false)
  await n.restore()
  assert.equal(s.muted, true)
})

test('nonton: daemon baru memulihkan sisa daemon lama, video dijeda dulu, yang gagal dicoba lagi', async () => {
  const { s, laptop } = fakeLaptop()
  await new Nonton(laptop).apply({ out: 'hp', dim: true })
  s.log = []
  s.broken = true
  const n = new Nonton(laptop)
  assert.equal(await n.restore(true), false)
  assert.deepEqual([s.muted, s.light], [true, 500])
  s.broken = false
  await n.recover(2, 1)
  assert.equal(s.muted, false)
  assert.equal(s.log[0], 'jeda')
  assert.equal(s.log.at(-1), 'bunyi')
})

test('claude: proses yang menganggur ditutup lebih cepat saat app di HP tidak dibuka, yang bekerja tidak', async () => {
  let open = true
  const fake = (({ prompt }: { prompt: AsyncIterable<{ message: { content: string } }> }) => Object.assign((async function* () {
    for await (const m of prompt) if (m.message.content === 'cepat') yield { type: 'result', subtype: 'success', result: '', uuid: 'r' }
  })(), { close: () => {} })) as unknown as QueryFn
  const c = new Claude({ event: () => {}, notify: () => {}, live: () => {}, open: () => open }, fake, () => new Map())
  const done = c.create('/tmp'), busy = c.create('/tmp')
  c.send(done.id, 'cepat', false)
  c.send(busy.id, 'lama', false)
  while (done.meta.state !== 'idle') await new Promise(r => setTimeout(r, 5))
  const later = Date.now() + 11 * 60_000
  c.reap(later)
  assert.equal(done.running, true)
  open = false
  c.reap(later)
  assert.deepEqual([done.running, busy.running], [false, true])
})
