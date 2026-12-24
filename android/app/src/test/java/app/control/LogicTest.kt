package app.control

import app.control.claude.Block
import app.control.claude.Chat
import app.control.claude.joinAnswer
import app.control.claude.parseMarkdown
import app.control.claude.shortTitle
import app.control.net.Event
import app.control.net.Frame
import app.control.net.Item
import app.control.net.Meta
import app.control.net.Option
import app.control.net.Question
import app.control.net.Server
import app.control.net.Snapshot
import app.control.net.json
import app.control.nonton.Lateness
import app.control.nonton.RATE
import app.control.nonton.SoundBuffer
import app.control.nonton.SoundClock
import app.control.nonton.Step
import app.control.nonton.blend
import app.control.nonton.due
import app.control.pairing.PairLink
import app.control.screen.Viewport
import app.control.ui.composeDiff
import app.control.ui.linuxCode
import app.control.ui.terminalText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LogicTest {
    private fun chat() = Chat("s", "/home/u/proyek").apply {
        load(Snapshot("s", cwd, "e1", 3, Meta(), listOf(Item("a", "user", "hai"))))
    }

    @Test fun `delta lalu item final tidak menduplikasi teks`() {
        val c = chat()
        assertTrue(c.apply("e1", 4, Event("delta", id = "m:0", kind = "text", text = "ha")))
        assertTrue(c.apply("e1", 5, Event("delta", id = "m:0", kind = "text", text = "lo")))
        assertEquals("halo", c.items.last().text)
        assertTrue(c.apply("e1", 6, Event("item", item = Item("m:0", "text", "halo!"))))
        assertEquals(listOf("hai", "halo!"), c.items.map { it.text })
    }

    @Test fun `event lama diabaikan, celah dan epoch lain minta sinkron`() {
        val c = chat()
        assertTrue(c.apply("e1", 2, Event("delta", id = "a", text = "X")))
        assertEquals("hai", c.items[0].text)
        assertFalse(c.apply("e1", 5, Event("delta", id = "a", text = "X")))
        assertFalse(c.apply("e2", 4, Event("delta", id = "a", text = "X")))
    }

    @Test fun `pesan daemon terbaca`() {
        val f = json.decodeFromString<Frame>("""{"t":"ev","s":"s","epoch":"e","seq":4,"e":{"type":"perm","perm":{"id":"p","tool":"Bash","title":"","body":"ls","baru":1}}}""")
        assertEquals("ls", f.e?.perm?.body)
        assertNull(f.e?.perm?.always)
    }

    @Test fun `hanya host tailscale dan localhost`() {
        for (ok in listOf("100.64.0.1", "100.127.255.1", "127.0.0.1")) assertTrue(ok, Server.isAllowedHost(ok))
        for (no in listOf("100.63.0.1", "100.128.0.1", "192.168.1.2", "jahat.com", "100.64.0", "100.64.0.999", ""))
            assertFalse(no, Server.isAllowedHost(no))
        assertNull(PairLink.of("8.8.8.8", "8765", "x", "kode"))
        assertNull(PairLink.of("100.64.0.1", "0", "x", "kode"))
        assertEquals("Laptop", PairLink.of("100.64.0.1", "8765", null, "kode")?.name)
    }

    @Test fun `markdown`() {
        val b = parseMarkdown("# Judul\nteks\nlanjut\n\n- satu\n  1. dua\n```kt\nval x\n\n```\n---\n| a | b |\n|---|---|\n| ccc | d |")
        assertEquals(
            listOf(
                Block.Heading(1, "Judul"), Block.Para("teks\nlanjut"), Block.Bullet(0, "•", "satu"), Block.Bullet(1, "1.", "dua"),
                Block.Code("val x\n"), Block.Rule, Block.Code("a    b\nccc  d"),
            ), b,
        )
        assertEquals(listOf(Block.Code("belum selesai")), parseMarkdown("```\nbelum selesai"))
    }

    @Test fun `format inline`() {
        val s = app.control.claude.inlineMarkdown("a `b*` dan `` `ls` `` **tebal** [t](http://x)", androidx.compose.ui.graphics.Color.Red, androidx.compose.ui.graphics.Color.Blue)
        assertEquals("a b* dan `ls` tebal t", s.text)
    }

    @Test fun `tombol terminal dan kode linux`() {
        assertEquals("\u0003", terminalText("c", ctrl = true, alt = false))
        assertEquals("\u001bb", terminalText("b", ctrl = false, alt = true))
        assertEquals("a\rb", terminalText("a\nb", ctrl = false, alt = false))
        assertEquals(listOf(46, 47, 2, 57, 53), listOf('c', 'V', '1', ' ', '/').map(::linuxCode))
        assertNull(linuxCode('é'))
    }

    @Test fun `komposisi keyboard`() {
        assertEquals(0 to "lo", composeDiff("ha", "halo"))
        assertEquals(2 to "ri", composeDiff("halo", "hari"))
        assertEquals(1 to "", composeDiff("a😀", "a"))
    }

    @Test fun `titik sentuh dipetakan ke layar laptop`() {
        val v = Viewport()
        v.layout(1000f, 1000f, 2f) // gambar 1000x500, di tengah
        assertEquals(0.5f to 0.5f, v.map(500f, 500f))
        assertNull(v.map(500f, 100f))
        v.zoomBy(2f, 0f, 500f) // titik di bawah jari tetap di tempat
        assertEquals(0f to 0.5f, v.map(0f, 500f))
        v.pan(-9999f, 0f) // tidak bisa digeser melewati tepi
        assertEquals(1f, v.map(1000f, 500f)!!.first, 0.001f)
    }

    @Test fun `jawaban pertanyaan`() {
        val q = Question("?", options = listOf(Option("A"), Option("B")))
        assertEquals("A", joinAnswer(q, setOf("A"), " "))
        assertEquals("lain", joinAnswer(q, setOf("A"), "lain"))
        assertEquals("A, B, lain", joinAnswer(q.copy(multiSelect = true), setOf("B", "A"), "lain"))
    }

    @Test fun `judul path dipendekkan`() {
        assertEquals("src/a.ts", shortTitle("/home/u/p/src/a.ts"))
        assertEquals("ls /home/u/p/src", shortTitle("ls /home/u/p/src"))
    }

    @Test fun `deretan tool diringkas`() {
        fun tool(id: String, name: String, title: String, status: String = "ok") = Item(id, "tool", name = name, title = title, status = status)
        val items = listOf(Item("u", "user", "hai"), Item("p", "thinking", "hm"), tool("1", "Read", "/a"), tool("2", "Read", "/b"), tool("3", "Read", "/a"), tool("4", "Bash", "tes"), Item("t", "text", "ok"), tool("5", "Edit", "/x/y/z/a.kt", "running"))
        val rows = app.control.claude.group(items)
        assertEquals(listOf("u", "p", "t", "5"), rows.map { it.key })
        assertEquals("Membaca 2 file, menjalankan 1 perintah", app.control.claude.summarize((rows[1] as app.control.claude.Row.Work).items))
        assertEquals("Mengubah z/a.kt", app.control.claude.summarize((rows[3] as app.control.claude.Row.Work).items))
        assertEquals("Berpikir", app.control.claude.summarize(listOf(items[1])))
    }

    @Test fun `titik matrix menyusun gambar tujuan`() {
        val a = app.control.ui.Matrix.text("16:29")
        val b = app.control.ui.Matrix.text("1 izin")
        val plan = app.control.ui.Matrix.plan(a.cells, b.cells)
        fun at(t: Float) = app.control.ui.Matrix.snapshot(plan, t, b.w / 2f).map { it.x to it.y }.toSet()
        assertEquals(b.cells.map { it.x to it.y }.toSet(), at(1f))
        assertEquals(a.cells.map { it.x to it.y }.toSet(), at(0f))
        assertEquals(app.control.ui.Matrix.text("00:00").w, app.control.ui.Matrix.text("11:11").w)
    }

    @Test fun `gambar menunggu suaranya terdengar`() {
        assertFalse(due(1_000_000, 1_100_000, 900_000))
        assertTrue(due(1_000_000, 1_100_000, 960_000))
        assertTrue("belum ada suara", due(1_000_000, 1_000_000, null))
        assertTrue("suara macet", due(1_000_000, 1_700_000, 100_000))
    }

    @Test fun `jam suara halus, lalu mengikuti lompatan`() {
        val c = SoundClock()
        assertNull(c.at(0))
        for (i in 0L until 50) c.wrote(i * 1024, 5_000_000 + i * 1024 * 1_000_000 / RATE + if (i % 2 == 0L) 10_000 else -10_000)
        assertEquals(5_000_000.0, c.at(0)!!.toDouble(), 11_000.0)
        c.wrote(50 * 1024L, 9_000_000)
        assertEquals(9_000_000.0, c.at(50 * 1024L)!!.toDouble(), 1.0)
    }

    @Test fun `cadangan suara mengikuti keterlambatan jaringan`() {
        val b = SoundBuffer()
        val n = 240 // 5 ms
        fun ms(v: Long) = v * RATE / 1000
        assertEquals(List(7) { Step.Hold } + Step.Play, List(8) { b.arrive(0, n, 0, 0) })
        // Berlebih: dipangkas pelan-pelan sampai tinggal secukupnya
        var left = ms(100)
        repeat(200 * 10) { if (b.arrive(left, n, 0, 0) == Step.Merge) left -= n }
        assertTrue("sisa $left", left in ms(40) until ms(46))
        // Paket telat 25 ms bukan alasan untuk memangkas atau mengisi ulang
        assertEquals(Step.Play, b.arrive(ms(15), n, ms(25), ms(25)))
        // Habis karena telat 60 ms: diisi sampai sanggup menahan telat yang sama
        val refill = generateSequence { b.arrive(0, n, ms(60), ms(60)) }.takeWhile { it == Step.Hold }.count()
        assertEquals((65 + 10) / 5 - 1, refill)
        // Tumpukan setelah jaringan macet dibuang sekaligus
        assertEquals(Step.Drop, b.arrive(ms(400), n, 0, 0))
        assertEquals(Step.Drop, b.arrive(ms(100), n, 0, 0))
        assertEquals(Step.Play, b.arrive(ms(50), n, 0, 0))
    }

    @Test fun `keterlambatan terparah diingat lalu dilupakan`() {
        val l = Lateness(span = 1000)
        assertEquals(0L, l.of(0, 500))
        assertEquals(60L, l.of(100, 660))
        assertEquals(0L, l.of(200, 690)) // yang tercepat menjadi patokan baru
        assertEquals(60L, l.worst)
        l.of(1200, 1690)
        assertEquals(60L, l.worst)
        l.of(2300, 2790)
        assertEquals(0L, l.worst)
    }

    @Test fun `dua paket dilebur tanpa lompatan`() {
        val out = blend(ShortArray(512) { 1000 }, ShortArray(516) { -1000 })
        assertEquals(516, out.size)
        assertTrue(out[0] > 980 && out[511] < -980)
        assertTrue((2 until 516).all { kotlin.math.abs(out[it] - out[it - 2]) < 20 })
    }
}
