package app.funke

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.lifecycle.AndroidViewModel
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Geheimnisse liegen AES-verschlüsselt in den Einstellungen, der Schlüssel im Android Keystore. */
object Vault {
    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey("funke", null) as SecretKey?)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder("funke", KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
            generateKey()
        }
    }

    fun seal(plain: ByteArray): ByteArray {
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key()) }
        return c.iv + c.doFinal(plain)
    }

    fun open(data: ByteArray): ByteArray {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, data, 0, 12))
        return c.doFinal(data, 12, data.size - 12)
    }

    @Synchronized
    fun save(prefs: SharedPreferences, name: String, value: String) {
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key()) }
        val data = c.iv + c.doFinal(value.toByteArray())
        prefs.edit().putString("v_$name", Base64.encodeToString(data, Base64.NO_WRAP)).remove(name).apply()
    }

    @Synchronized
    fun load(prefs: SharedPreferences, name: String): String? {
        prefs.getString(name, null)?.let { save(prefs, name, it); return it } // alte Klartextwerte umziehen
        val data = Base64.decode(prefs.getString("v_$name", null) ?: return null, Base64.NO_WRAP)
        return runCatching {
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, data, 0, 12))
            String(c.doFinal(data, 12, data.size - 12))
        }.getOrNull()
    }
}

fun slots(context: Context): List<String> =
    context.getSharedPreferences("accounts", 0).getStringSet("slots", setOf(""))!!.sorted()

class Accounts(app: Application) : AndroidViewModel(app) {
    val list = mutableStateListOf<Matrix>().apply { slots(app).forEach { add(Matrix(app, it)) } }
    var current by mutableStateOf(list.first())
    var showSettings by mutableStateOf(false)
    var share by mutableStateOf<Shared?>(null)
    var target by mutableStateOf<Pair<String, String>?>(null)
    var push by mutableStateOf(PushService.enabled(app))
        private set

    fun togglePush() {
        push = !push
        PushService.set(getApplication(), push)
    }

    private fun persist() = getApplication<Application>().getSharedPreferences("accounts", 0)
        .edit().putStringSet("slots", list.map { it.slot }.toSet()).apply()

    fun add() {
        current = Matrix(getApplication(), "_${System.currentTimeMillis()}")
        list.add(current)
        persist()
    }

    fun remove(m: Matrix) {
        if (list.size < 2) return
        m.shutdown()
        list.remove(m)
        current = list.first()
        persist()
    }

    fun logout(m: Matrix, deleteArchive: Boolean = false) { m.logout(deleteArchive).invokeOnCompletion { remove(m) } }

    override fun onCleared() = list.forEach { it.shutdown() }
}

@Composable
fun AccountMenu(accounts: Accounts) {
    var open by remember { mutableStateOf(false) }
    TextButton({ open = true }) { Text("Konten") }
    DropdownMenu(open, { open = false }) {
        accounts.list.filter { it.loggedIn }.forEach { a ->
            DropdownMenuItem({ Text((if (a == accounts.current) "✓ " else "") + a.me) }, { accounts.current = a; open = false })
        }
        HorizontalDivider()
        DropdownMenuItem({ Text("Konto hinzufügen") }, { open = false; accounts.add() })
        DropdownMenuItem({ Text("Einstellungen") }, { open = false; accounts.showSettings = true })
    }
}
