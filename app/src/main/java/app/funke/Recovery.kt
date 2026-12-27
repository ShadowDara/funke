package app.funke

import android.util.Base64
import org.json.JSONObject
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/** Liest den Secret Storage (m.secret_storage.v1.aes-hmac-sha2) mit dem Wiederherstellungsschlüssel. */
class SecretStorage(recoveryKey: String) {
    private val key: ByteArray

    init {
        val abc = "123456789ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz"
        var n = java.math.BigInteger.ZERO
        for (ch in recoveryKey.filterNot { it.isWhitespace() }) {
            val v = abc.indexOf(ch)
            require(v >= 0) { "Ungültiges Zeichen im Wiederherstellungsschlüssel" }
            n = n * 58.toBigInteger() + v.toBigInteger()
        }
        val b = n.toByteArray().dropWhile { it == 0.toByte() }.toByteArray()
        require(b.size == 35 && b[0] == 0x8B.toByte() && b[1] == 1.toByte() &&
            b.fold(0) { a, x -> a xor x.toInt() } == 0) { "Das ist kein gültiger Wiederherstellungsschlüssel" }
        key = b.copyOfRange(2, 34)
    }

    private fun hmac(k: ByteArray, data: ByteArray) =
        Mac.getInstance("HmacSHA256").run { init(SecretKeySpec(k, "HmacSHA256")); doFinal(data) }

    fun open(name: String, accountData: JSONObject, keyId: String): String {
        val e = accountData.getJSONObject("encrypted").getJSONObject(keyId)
        fun bytes(field: String) = Base64.decode(e.getString(field), Base64.DEFAULT)
        val prk = hmac(ByteArray(32), key)
        val aes = hmac(prk, name.toByteArray() + 1.toByte())
        val mac = hmac(prk, aes + name.toByteArray() + 2.toByte())
        val data = bytes("ciphertext")
        require(java.security.MessageDigest.isEqual(hmac(mac, data), bytes("mac"))) { "Wiederherstellungsschlüssel passt nicht" }
        val c = Cipher.getInstance("AES/CTR/NoPadding")
        c.init(Cipher.DECRYPT_MODE, SecretKeySpec(aes, "AES"), IvParameterSpec(bytes("iv")))
        return String(c.doFinal(data))
    }
}
