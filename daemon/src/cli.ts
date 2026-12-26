#!/usr/bin/env node
import { readFileSync } from 'node:fs'
import { join } from 'node:path'
import qrcode from 'qrcode-terminal'
import { createPairing, listDevices, revoke } from './auth.ts'
import { config, readState, saveState } from './config.ts'
import { run } from './desktop.ts'
import { Daemon, tailscaleIp } from './server.ts'

const [cmd, arg] = process.argv.slice(2)
const statusFile = join(process.env.XDG_RUNTIME_DIR ?? `/run/user/${process.getuid!()}`, 'me-mote.json')

switch (cmd) {
  case 'serve': {
    const d = new Daemon()
    d.followState(statusFile)
    void d.nonton.recover()
    await d.listen('127.0.0.1')
    console.log(`Listen di 127.0.0.1:${config.port}`)
    await d.followTailscale()
    for (const sig of ['SIGINT', 'SIGTERM'] as const) process.on(sig, () => {
      d.close()
      const bye = () => process.exit(0)
      setTimeout(bye, 4000)
      void d.nonton.restore(true).finally(bye)
    })
    break
  }
  case 'on':
    saveState({ remote: true })
    await run('systemctl', ['--user', 'start', 'control-daemon'])
    console.log('Sambungan HP menyala')
    break
  case 'off':
    saveState({ remote: false })
    console.log('Sambungan HP mati. HP tetap terpasang dan tersambung lagi setelah: control on')
    break
  case 'standby':
    if (arg !== 'on' && arg !== 'off') { console.error('Pakai: control standby on|off'); process.exit(1) }
    saveState({ standby: arg === 'on' })
    console.log(`Siaga ${arg === 'on' ? 'menyala' : 'mati'}${arg === 'on' && !readState().remote ? ', berlaku setelah: control on' : ''}`)
    break
  case 'claude':
    if (arg !== 'on' && arg !== 'off') { console.error('Pakai: control claude on|off'); process.exit(1) }
    saveState({ claude: arg === 'on' })
    console.log(arg === 'on' ? 'Halaman Claude tampil di HP' : 'Halaman Claude disembunyikan dari HP')
    break
  case 'status': {
    let live: { phones: string[]; holding: boolean } | undefined
    try { live = JSON.parse(readFileSync(statusFile, 'utf8')) } catch { /* daemon tidak jalan */ }
    const s = readState()
    console.log(`Daemon        ${live ? 'jalan' : 'tidak jalan'}`)
    console.log(`Sambungan HP  ${s.remote ? 'menyala' : 'mati'}`)
    console.log(`Siaga         ${!s.standby ? 'mati' : live?.holding ? 'menyala, laptop tidak bisa suspend' : 'menyala, tapi sedang tidak menahan suspend'}`)
    console.log(`Claude        ${s.claude ? 'menyala' : 'mati'}`)
    console.log(`Tersambung    ${live?.phones.join(', ') || 'tidak ada'}`)
    break
  }
  case 'pair': {
    if (!readState().remote) { console.error('Sambungan HP sedang mati. Jalankan: control on'); process.exit(1) }
    const usb = arg === '--usb' // lewat `adb reverse`, tanpa Tailscale
    const host = usb ? '127.0.0.1' : tailscaleIp()
    if (!host) {
      console.error('Tailscale belum tersambung. Jalankan: sudo tailscale up')
      process.exit(1)
    }
    const url = `control://pair?${new URLSearchParams({ host, port: String(config.port), name: config.name, code: createPairing() })}`
    qrcode.generate(url, { small: true })
    console.log('Scan dengan kamera HP. Kode berlaku 5 menit dan hanya sekali pakai.')
    if (usb) console.log(url)
    break
  }
  case 'devices':
    for (const d of listDevices()) console.log(d.id, d.name, new Date(d.pairedAt).toLocaleString('id-ID'))
    break
  case 'revoke':
    if (!arg) { console.error('Pakai: control revoke <id|all>'); process.exit(1) }
    console.log(`${revoke(arg)} perangkat dicabut`)
    break
  default:
    console.log('Pakai: control status | on | off | standby on|off | claude on|off | pair [--usb] | devices | revoke <id|all>')
    process.exit(cmd ? 1 : 0)
}
