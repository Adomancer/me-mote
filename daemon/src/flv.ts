const START = Buffer.from([0, 0, 0, 1])

/**
 * Pecah FLV dari ffmpeg menjadi frame H.264 Annex-B. FLV dipakai karena ukuran tiap frame tertulis di depan,
 * jadi frame bisa langsung dikirim tanpa menunggu frame berikutnya.
 */
export class FlvParser {
  private buf: Buffer = Buffer.alloc(0)
  private header = false
  private config: Buffer = Buffer.alloc(0)
  private onFrame: (key: boolean, au: Buffer) => void

  constructor(onFrame: (key: boolean, au: Buffer) => void) { this.onFrame = onFrame }

  push(d: Buffer) {
    this.buf = this.buf.length ? Buffer.concat([this.buf, d]) : d
    if (!this.header) {
      if (this.buf.length < 13) return
      if (this.buf.toString('latin1', 0, 3) !== 'FLV') throw new Error('Output encoder bukan FLV')
      this.buf = this.buf.subarray(13)
      this.header = true
    }
    while (this.buf.length >= 11) {
      const size = this.buf.readUIntBE(1, 3)
      if (this.buf.length < size + 15) return
      if (this.buf[0] === 9) this.video(this.buf.subarray(11, 11 + size))
      this.buf = this.buf.subarray(size + 15)
    }
  }

  private video(b: Buffer) {
    if ((b[0] & 0x0f) !== 7) return
    const body = b.subarray(5)
    if (b[1] === 0) this.config = parseAvcC(body)
    else if (b[1] === 1) {
      const key = b[0] >> 4 === 1
      const out: Buffer[] = key ? [this.config] : []
      for (let i = 0; i + 4 <= body.length;) {
        const n = body.readUInt32BE(i)
        out.push(START, body.subarray(i + 4, i + 4 + n))
        i += 4 + n
      }
      this.onFrame(key, Buffer.concat(out))
    }
  }
}

function parseAvcC(b: Buffer): Buffer {
  const out: Buffer[] = []
  let i = 5
  for (const mask of [0x1f, 0xff]) { // SPS, lalu PPS
    let n = b[i++] & mask
    while (n--) {
      const len = b.readUInt16BE(i)
      out.push(START, b.subarray(i + 2, i + 2 + len))
      i += 2 + len
    }
  }
  return Buffer.concat(out)
}
