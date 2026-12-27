package app.funke

import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/** Verschlüsselte Anhänge nach Matrix-Spezifikation (AES-256-CTR, SHA-256 über den Chiffretext). */
object Media {
    private const val FLAGS = Base64.NO_WRAP or Base64.NO_PADDING
    private fun ctr(mode: Int, key: ByteArray, iv: ByteArray, data: ByteArray) =
        Cipher.getInstance("AES/CTR/NoPadding").run {
            init(mode, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
            doFinal(data)
        }
    private fun hash(data: ByteArray) = Base64.encodeToString(MessageDigest.getInstance("SHA-256").digest(data), FLAGS)

    fun encrypt(plain: ByteArray): Pair<ByteArray, JSONObject> {
        val random = SecureRandom()
        val key = ByteArray(32).also { random.nextBytes(it) }
        val iv = ByteArray(8).also { random.nextBytes(it) }.copyOf(16)
        val data = ctr(Cipher.ENCRYPT_MODE, key, iv, plain)
        val jwk = JSONObject().put("kty", "oct").put("alg", "A256CTR").put("ext", true)
            .put("key_ops", JSONArray(listOf("encrypt", "decrypt")))
            .put("k", Base64.encodeToString(key, FLAGS or Base64.URL_SAFE))
        return data to JSONObject().put("v", "v2").put("key", jwk)
            .put("iv", Base64.encodeToString(iv, FLAGS))
            .put("hashes", JSONObject().put("sha256", hash(data)))
    }

    fun decrypt(data: ByteArray, file: JSONObject): ByteArray {
        require(hash(data) == file.getJSONObject("hashes").getString("sha256").trimEnd('=')) { "Anhang ist beschädigt" }
        val key = Base64.decode(file.getJSONObject("key").getString("k"), Base64.URL_SAFE)
        return ctr(Cipher.DECRYPT_MODE, key, Base64.decode(file.getString("iv"), Base64.DEFAULT), data)
    }
}
