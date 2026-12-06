package org.froonn.all_in_one.feature.bridge.crypto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class TlsIdentityManagerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val fakeProtector = object : SecretProtector {
        override fun encrypt(plainText: String): String = "enc:$plainText"
        override fun decrypt(cipherText: String): String = cipherText.removePrefix("enc:")
    }

    @Test
    fun generatesPersistsRotatesTokenAndRegeneratesCertificate() {
        val dir = tempFolder.newFolder("bridge")
        val manager = TlsIdentityManager(dir, fakeProtector)

        val first = manager.getOrCreateIdentity()
        assertEquals(64, first.certSha256Hex.length)
        assertEquals(64, first.bearerToken.length)
        assertTrue(first.verifyBearerToken(first.bearerToken))
        assertFalse(first.verifyBearerToken("wrong-token"))
        assertTrue(first.keyStoreFile.exists())

        // Reloading from disk with a fresh manager preserves both fingerprint and token
        val reloaded = TlsIdentityManager(dir, fakeProtector).getOrCreateIdentity()
        assertEquals(first.certSha256Hex, reloaded.certSha256Hex)
        assertEquals(first.bearerToken, reloaded.bearerToken)

        // Rotating token keeps certificate fingerprint identical
        val rotated = manager.rotateBearerToken()
        assertEquals(first.certSha256Hex, rotated.certSha256Hex)
        assertNotEquals(first.bearerToken, rotated.bearerToken)
        assertFalse(rotated.verifyBearerToken(first.bearerToken))
        assertTrue(rotated.verifyBearerToken(rotated.bearerToken))

        // Regenerating certificate replaces both fingerprint and token
        val regenerated = manager.regenerateCertificate()
        assertNotEquals(first.certSha256Hex, regenerated.certSha256Hex)
        assertNotEquals(rotated.bearerToken, regenerated.bearerToken)
    }
}
