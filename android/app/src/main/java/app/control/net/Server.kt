package app.control.net

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.core.content.edit
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.serialization.Serializable

@Serializable
data class Server(val host: String, val port: Int, val name: String, val token: String) {
    companion object {
        /** Hanya IP Tailscale (100.64.0.0/10) atau localhost lewat `adb reverse`, karena ws:// tidak dienkripsi sendiri. */
        fun isAllowedHost(host: String): Boolean {
            if (host == "127.0.0.1") return true
            val p = host.split('.').map { it.toIntOrNull()?.takeIf { n -> n in 0..255 } ?: return false }
            return p.size == 4 && p[0] == 100 && p[1] in 64..127
        }
    }
}

/** Data pairing, dienkripsi dengan kunci yang tidak bisa keluar dari Android Keystore. */
class ServerStore(context: Context) {
    private val prefs = context.getSharedPreferences("server", Context.MODE_PRIVATE)

    fun load(): Server? = runCatching {
        val raw = Base64.decode(prefs.getString("data", null) ?: return null, Base64.NO_WRAP)
        val cipher = Cipher.getInstance(ALGO)
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, raw, 0, IV))
        json.decodeFromString<Server>(cipher.doFinal(raw, IV, raw.size - IV).decodeToString())
    }.getOrNull()

    fun save(server: Server?) {
        if (server == null) return prefs.edit { clear() }
        val cipher = Cipher.getInstance(ALGO)
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val body = cipher.doFinal(json.encodeToString(Server.serializer(), server).encodeToByteArray())
        prefs.edit { putString("data", Base64.encodeToString(cipher.iv + body, Base64.NO_WRAP)) }
    }

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey("server", null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(
                KeyGenParameterSpec.Builder("server", KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .build(),
            )
            generateKey()
        }
    }

    private companion object {
        const val ALGO = "AES/GCM/NoPadding"
        const val IV = 12
    }
}
