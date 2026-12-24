package app.control.pairing

import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.control.app
import app.control.claude.CodeBox
import app.control.net.Server
import app.control.ui.Mark
import app.control.ui.Matrix
import app.control.ui.MatrixDisplay
import app.control.ui.Pill
import app.control.ui.SheetTitle
import app.control.ui.Type
import app.control.ui.palette
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

data class PairLink(val host: String, val port: Int, val name: String, val code: String) {
    companion object {
        fun parse(uri: Uri?): PairLink? {
            if (uri?.scheme != "control" || uri.host != "pair") return null
            return of(uri.getQueryParameter("host"), uri.getQueryParameter("port"), uri.getQueryParameter("name"), uri.getQueryParameter("code"))
        }

        fun of(host: String?, port: String?, name: String?, code: String?): PairLink? {
            val p = port?.toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
            if (host == null || !Server.isAllowedHost(host) || code.isNullOrEmpty()) return null
            return PairLink(host, p, name.orEmpty().take(60).ifBlank { "Laptop" }, code)
        }
    }
}

@Composable
fun PairingHelp() {
    val p = palette
    Column(Modifier.fillMaxSize().systemBarsPadding().padding(28.dp), verticalArrangement = Arrangement.Bottom) {
        Mark(56.dp)
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) { MatrixDisplay(remember { Matrix.text("halo:") }, 9.5.dp) }
        Text("Sambungkan laptopmu", style = Type.title)
        Text("Nyalakan Tailscale di HP dan laptop dengan akun yang sama, lalu jalankan ini di terminal laptop.", Modifier.padding(top = 10.dp, bottom = 18.dp), color = p.dim)
        CodeBox("control pair")
        Text("Scan QR yang muncul dengan aplikasi kamera, lalu buka tautannya.", Modifier.padding(top = 18.dp, bottom = 24.dp), color = p.dim)
    }
}

/** Konfirmasi wajib: tautan control:// bisa datang dari mana saja, termasuk halaman web. */
@Composable
fun PairPanel(link: PairLink, onDone: () -> Unit) {
    val conn = LocalContext.current.app.conn
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    SheetTitle("Sambungkan ke ${link.name}?", error ?: "Alamatnya ${link.host}. Lanjutkan hanya kalau kamu baru saja menjalankan control pair di laptopmu.")
    Row(Modifier.padding(horizontal = 24.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Pill(if (error == null) "Batal" else "Tutup", onDone, Modifier.weight(1f), enabled = !busy)
        if (error == null) Pill(if (busy) "Menyambungkan…" else "Sambungkan", {
            busy = true
            scope.launch {
                try {
                    conn.pair(link.host, link.port, link.name, link.code)
                    onDone()
                } catch (e: CancellationException) { throw e } catch (e: Exception) {
                    error = "${e.message}. Kode hanya berlaku 5 menit dan sekali pakai, jadi jalankan control pair lagi."
                    busy = false
                }
            }
        }, Modifier.weight(1f), strong = true, enabled = !busy)
    }
}
