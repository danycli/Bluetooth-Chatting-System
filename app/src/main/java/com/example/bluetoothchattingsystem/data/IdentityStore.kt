package com.example.bluetoothchattingsystem.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.util.Log
import androidx.core.content.edit
import com.example.bluetoothchattingsystem.mesh.Identity
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Keeps the private key on disk only in a form that this phone's keystore can open. */
class IdentityStore(context: Context, private val wrapper: KeyWrapper = KeystoreWrapper()) {
    interface KeyWrapper {
        fun wrap(secret: ByteArray): ByteArray
        fun unwrap(blob: ByteArray): ByteArray
        fun forget()
    }

    private val prefs = context.getSharedPreferences("bchat_identity", Context.MODE_PRIVATE)

    fun loadOrCreate(): Identity {
        prefs.getString(KEY, null)?.let { saved ->
            try {
                return Identity.fromSecret(wrapper.unwrap(Base64.decode(saved, Base64.NO_WRAP)))
            } catch (e: Exception) {
                // Happens after restoring the app's files onto another phone. The old key cannot be recovered.
                Log.e("IdentityStore", "Stored identity cannot be opened, creating a new one", e)
            }
        }
        val fresh = Identity.generate()
        prefs.edit(commit = true) { putString(KEY, Base64.encodeToString(wrapper.wrap(fresh.exportSecret()), Base64.NO_WRAP)) }
        return fresh
    }

    fun erase() {
        prefs.edit(commit = true) { clear() }
        wrapper.forget()
    }

    private class KeystoreWrapper : KeyWrapper {
        private val store: KeyStore by lazy { KeyStore.getInstance("AndroidKeyStore").apply { load(null) } }

        private fun key(): SecretKey {
            (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
            val spec = KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
            return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run { init(spec); generateKey() }
        }

        override fun wrap(secret: ByteArray): ByteArray {
            val cipher = Cipher.getInstance(MODE).apply { init(Cipher.ENCRYPT_MODE, key()) }
            return cipher.iv + cipher.doFinal(secret)
        }

        override fun unwrap(blob: ByteArray): ByteArray {
            val cipher = Cipher.getInstance(MODE)
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, blob, 0, IV))
            return cipher.doFinal(blob, IV, blob.size - IV)
        }

        override fun forget() {
            runCatching { store.deleteEntry(ALIAS) }
        }

        private companion object {
            const val ALIAS = "bchat_identity_wrap"
            const val MODE = "AES/GCM/NoPadding"
            const val IV = 12
        }
    }

    private companion object {
        const val KEY = "secret"
    }
}
