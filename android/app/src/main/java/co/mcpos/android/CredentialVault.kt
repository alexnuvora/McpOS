package co.mcpos.android

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONObject
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal data class DeviceCredential(val id: String, val token: String)
internal class CredentialVault(context: Context) {
    private val prefs = context.getSharedPreferences("encrypted_pairing", Context.MODE_PRIVATE)
    private val alias = "mcpos_android_pairing_v1"
    private val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    private fun key(): SecretKey {
        (store.getKey(alias, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256).build())
        }.generateKey()
    }
    fun save(value: DeviceCredential) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val raw = JSONObject().put("id",value.id).put("token",value.token).toString().toByteArray(Charsets.UTF_8)
        val sealed = cipher.doFinal(raw)
        check(prefs.edit().putString("iv",Base64.encodeToString(cipher.iv,Base64.NO_WRAP))
            .putString("data",Base64.encodeToString(sealed,Base64.NO_WRAP)).commit())
    }
    fun load(): DeviceCredential? {
        val data = prefs.getString("data",null) ?: return null
        val iv = prefs.getString("iv",null) ?: return null
        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE,key(),GCMParameterSpec(128,Base64.decode(iv,Base64.NO_WRAP)))
            val obj = JSONObject(String(cipher.doFinal(Base64.decode(data,Base64.NO_WRAP)),Charsets.UTF_8))
            DeviceCredential(obj.getString("id"),obj.getString("token"))
        } catch (_:Exception) { clear(); null }
    }
    fun clear() { prefs.edit().clear().commit(); store.deleteEntry(alias) }
}
