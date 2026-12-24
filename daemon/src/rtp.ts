const START = Buffer.from([0, 0, 0, 1])

/**
 * Susun paket RTP H.264 menjadi frame Annex-B. RTP dipakai karena wf-recorder langsung mengirim tiap frame,
 * sedangkan format lain ditahannya di buffer. `ts` adalah waktu tangkap, dalam 1/90.000 detik.
 */
export class RtpH264 {
  private parts: Buffer[] = []
  private key = false
  private seq = -1
  /** Ada paket hilang: frame dibuang sampai keyframe berikutnya. */
  private broken = false
  private onFrame: (key: boolean, au: Buffer, ts: number) => void

  constructor(onFrame: (key: boolean, au: Buffer, ts: number) => void) { this.onFrame = onFrame }

  push(m: Buffer) {
    if (m.length < 14 || m[0] >> 6 !== 2) return
    const seq = m.readUInt16BE(2)
    if (this.seq >= 0 && seq !== ((this.seq + 1) & 0xffff)) this.broken = true
    this.seq = seq
    const p = m.subarray(12)
    const type = p[0] & 0x1f
    if (type === 24) { // STAP-A: beberapa NAL kecil
      for (let i = 1; i + 2 <= p.length;) {
        const n = p.readUInt16BE(i)
        this.nal(p.subarray(i + 2, i + 2 + n))
        i += 2 + n
      }
    } else if (type === 28) { // FU-A: potongan satu NAL besar
      if (p[1] & 0x80) this.nal(Buffer.from([(p[0] & 0xe0) | (p[1] & 0x1f)]))
      this.parts.push(p.subarray(2))
    } else this.nal(p)
    if (!(m[1] & 0x80)) return // belum paket terakhir dari frame ini
    const { key } = this
    const au = Buffer.concat(this.parts)
    this.parts = []
    this.key = false
    if (this.broken && !key) return
    this.broken = false
    this.onFrame(key, au, m.readUInt32BE(4))
  }

  private nal(n: Buffer) {
    if (!n.length) return
    if ((n[0] & 0x1f) === 5) this.key = true
    this.parts.push(START, n)
  }
}

/** Waktu tangkap RTP menjadi jam daemon (mikrodetik), memakai frame yang paling cepat sampai sebagai patokan. */
export class CaptureClock {
  private offset = Infinity
  private last = -1
  private wraps = 0

  at(ts: number, now: number): number {
    if (this.last >= 0 && ts < this.last - 2 ** 31) this.wraps++
    this.last = ts
    const t = (ts + this.wraps * 2 ** 32) / 0.09
    this.offset = Math.min(this.offset, now - t)
    return t + this.offset
  }
}
