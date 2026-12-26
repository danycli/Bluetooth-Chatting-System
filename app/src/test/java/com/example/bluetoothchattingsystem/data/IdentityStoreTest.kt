package com.example.bluetoothchattingsystem.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.security.ProviderException
import javax.crypto.AEADBadTagException

@RunWith(RobolectricTestRunner::class)
class IdentityStoreTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    /** A keystore that fails with the given problems first. */
    private class Wrapper(vararg problems: Exception) : IdentityStore.KeyWrapper {
        private val left = ArrayDeque(problems.toList())
        override fun wrap(secret: ByteArray) = secret.reversedArray()
        override fun unwrap(blob: ByteArray): ByteArray = left.removeFirstOrNull()?.let { throw it } ?: blob.reversedArray()
        override fun forget() = Unit
    }

    private fun load(vararg problems: Exception) = IdentityStore(context, Wrapper(*problems)).loadOrCreate().peerId

    @Test fun `it stays the same person`() {
        val me = load()
        assertEquals(me, load())
        assertEquals("a hiccup passes", me, load(ProviderException(), ProviderException()))
    }

    @Test fun `a keystore that does not answer costs nobody their identity`() {
        val me = load()
        assertThrows(IllegalStateException::class.java) { load(*Array(10) { ProviderException("busy") }) }
        assertEquals(me, load())
    }

    @Test fun `a key that is truly gone gives a new identity and keeps the old copy`() {
        for (gone in listOf(AEADBadTagException(), IdentityStore.MissingKeyException())) {
            val me = load()
            val other = load(*Array(10) { gone })
            assertNotEquals(me, other)
            assertEquals(other, load())
        }
        val saved = context.getSharedPreferences("bchat_identity", Context.MODE_PRIVATE).all.keys
        assertTrue("$saved", saved.count { it.startsWith("secret-lost-") } == 2)
    }
}
