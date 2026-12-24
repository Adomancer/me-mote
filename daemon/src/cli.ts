#!/usr/bin/env node
import qrcode from 'qrcode-terminal'
import { createPairing, listDevices, revoke } from './auth.ts'
import { config } from './config.ts'
import { Daemon, tailscaleIp } from './server.ts'

const [cmd, arg] = process.argv.slice(2)

switch (cmd) {
  case 'serve': {
    const d = new Daemon()
    d.standby.restore()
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
  case 'pair': {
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
    console.log('Pakai: control serve | pair [--usb] | devices | revoke <id|all>')
    process.exit(cmd ? 1 : 0)
}
