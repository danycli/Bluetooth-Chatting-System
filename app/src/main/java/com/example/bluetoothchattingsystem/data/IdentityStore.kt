package com.example.bluetoothchattingsystem.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.util.Base64
import android.util.Log
import androidx.core.content.edit
import com.example.bluetoothchattingsystem.mesh.Identity
import java.security.KeyStore
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Keeps the private key on disk only in a form that this phone's keystore can open. */
class IdentityStore(context: Context, private val wrapper: KeyWrapper = KeystoreWrapper()) {
    class MissingKeyException : Exception("The key that protects the identity is gone")

    interface KeyWrapper {
        fun wrap(secret: ByteArray): ByteArray
        fun unwrap(blob: ByteArray): ByteArray
        fun forget()
    }

    private val prefs = context.getSharedPreferences("bchat_identity", Context.MODE_PRIVATE)

    fun loadOrCreate(): Identity {
        val saved = prefs.getString(KEY, null) ?: return create()
        var problem: Exception? = null
        for (attempt in 0 until ATTEMPTS) {
            if (attempt > 0) Thread.sleep(PAUSE_MS * attempt)
            try {
                return Identity.fromSecret(wrapper.unwrap(Base64.decode(saved, Base64.NO_WRAP)))
            } catch (e: Exception) {
                Log.w("IdentityStore", "Stored identity could not be opened", e)
                problem = e
            }
        }
        // A keystore that is only busy or restarting must not cost someone their identity: better not to start this time.
        if (!isLost(problem!!)) throw IllegalStateException("The phone's keystore is not answering", problem)
        // Happens after restoring the app's files onto another phone. Keep the old copy, though it cannot be read.
        prefs.edit(commit = true) { putString("$KEY-lost-${System.currentTimeMillis()}", saved) }
        if (causes(problem).any { it is KeyPermanentlyInvalidatedException }) wrapper.forget()
        return create()
    }

    private fun causes(e: Throwable) = generateSequence(e) { it.cause }.take(8)

    private fun isLost(e: Exception) = causes(e).any {
        it is AEADBadTagException || it is KeyPermanentlyInvalidatedException || it is MissingKeyException || it is IllegalArgumentException
    }

    private fun create(): Identity {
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

        private fun existingKey(): SecretKey? = store.getKey(ALIAS, null) as? SecretKey

        private fun key(): SecretKey {
            existingKey()?.let { return it }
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
            cipher.init(Cipher.DECRYPT_MODE, existingKey() ?: throw MissingKeyException(), GCMParameterSpec(128, blob, 0, IV))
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
        const val ATTEMPTS = 4
        const val PAUSE_MS = 150L
    }
}
