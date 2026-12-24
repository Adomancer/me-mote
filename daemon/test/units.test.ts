import { parseMedia } from '../src/media.ts'
import assert from 'node:assert/strict'
import { test } from 'node:test'
import { FlvParser } from '../src/flv.ts'
import { cleanUserText, describeTool, ItemBuilder, pickAlways } from '../src/items.ts'

const tag = (body: number[]) => {
  const size = body.length
  return [9, size >> 16, (size >> 8) & 255, size & 255, 0, 0, 0, 0, 0, 0, 0, ...body, 0, 0, 0, 0]
}

test('FLV dipecah benar walau datanya datang per byte', () => {
  const stream = Buffer.from([
    0x46, 0x4c, 0x56, 1, 1, 0, 0, 0, 9, 0, 0, 0, 0,
    ...tag([0x17, 0, 0, 0, 0, 1, 77, 0, 40, 0xff, 0xe1, 0, 2, 0x67, 1, 1, 0, 2, 0x68, 2]),
    ...tag([0x17, 1, 0, 0, 0, 0, 0, 0, 2, 0x65, 9]),
    ...tag([0x27, 1, 0, 0, 0, 0, 0, 0, 1, 0x41]),
  ])
  const got: [boolean, string][] = []
  const p = new FlvParser((k, au) => got.push([k, au.toString('hex')]))
  for (const b of stream) p.push(Buffer.from([b]))
  assert.deepEqual(got, [
    [true, '000000016701' + '000000016802' + '000000016509'],
    [false, '0000000141'],
  ])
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
