package org.froonn.all_in_one.feature.bridge.crypto

import java.io.File
import java.math.BigInteger
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import java.util.Date
import java.util.concurrent.TimeUnit
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.jce.provider.BouncyCastleProvider
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder

data class BridgeIdentity(
    val keyStore: KeyStore,
    val keyStoreFile: File,
    val keyAlias: String,
    val keyPassword: CharArray,
    val certSha256Hex: String,
    val bearerToken: String,
) {
    fun verifyBearerToken(candidate: String?): Boolean {
        if (candidate.isNullOrEmpty()) return false
        return MessageDigest.isEqual(
            bearerToken.toByteArray(Charsets.UTF_8),
            candidate.toByteArray(Charsets.UTF_8),
        )
    }
}

@Serializable
private data class EncryptedIdentityMetadata(
    val keyPasswordCipher: String,
    val bearerTokenCipher: String,
)

/**
 * Generates and persists the server ECDSA P-256 TLS certificate (PKCS12) and Bearer token.
 * Uses a private BouncyCastleProvider instance to avoid interfering with Android's Conscrypt provider.
 */
class TlsIdentityManager(
    private val storageDir: File,
    private val secretProtector: SecretProtector,
    private val commonName: String = "AllInOne Bridge",
) {
    private val lock = Any()
    private val secureRandom = SecureRandom()
    private val bcProvider = BouncyCastleProvider()
    private val json = Json { ignoreUnknownKeys = true }

    private val keyStoreFile: File get() = File(storageDir, "bridge_identity.p12")
    private val metadataFile: File get() = File(storageDir, "bridge_secrets.json")

    @Volatile
    private var cachedIdentity: BridgeIdentity? = null

    fun getOrCreateIdentity(): BridgeIdentity = synchronized(lock) {
        cachedIdentity?.let { return it }

        val loaded = runCatching { loadExistingIdentity() }.getOrNull()
        if (loaded != null) {
            cachedIdentity = loaded
            return loaded
        }

        val created = generateFreshIdentity(existingBearerToken = null)
        cachedIdentity = created
        return created
    }

    fun rotateBearerToken(): BridgeIdentity = synchronized(lock) {
        val current = getOrCreateIdentity()
        val newToken = generateHexSecret(TOKEN_BYTES)
        saveMetadata(String(current.keyPassword), newToken)
        val updated = current.copy(bearerToken = newToken)
        cachedIdentity = updated
        return updated
    }

    fun regenerateCertificate(): BridgeIdentity = synchronized(lock) {
        val fresh = generateFreshIdentity(existingBearerToken = null)
        cachedIdentity = fresh
        return fresh
    }

    private fun loadExistingIdentity(): BridgeIdentity? {
        if (!keyStoreFile.exists() || !metadataFile.exists()) return null

        val meta = json.decodeFromString<EncryptedIdentityMetadata>(metadataFile.readText())
        val keyPassword = secretProtector.decrypt(meta.keyPasswordCipher).toCharArray()
        val bearerToken = secretProtector.decrypt(meta.bearerTokenCipher)

        val keyStore = KeyStore.getInstance(KEYSTORE_TYPE)
        keyStoreFile.inputStream().use { input ->
            keyStore.load(input, keyPassword)
        }
        val cert = keyStore.getCertificate(KEY_ALIAS) as? X509Certificate ?: return null
        val sha256 = sha256Hex(cert.encoded)

        return BridgeIdentity(
            keyStore = keyStore,
            keyStoreFile = keyStoreFile,
            keyAlias = KEY_ALIAS,
            keyPassword = keyPassword,
            certSha256Hex = sha256,
            bearerToken = bearerToken,
        )
    }

    private fun generateFreshIdentity(existingBearerToken: String?): BridgeIdentity {
        storageDir.mkdirs()

        val keyPairGenerator = KeyPairGenerator.getInstance("EC", bcProvider)
        keyPairGenerator.initialize(ECGenParameterSpec("secp256r1"), secureRandom)
        val keyPair = keyPairGenerator.generateKeyPair()

        val now = System.currentTimeMillis()
        val notBefore = Date(now - TimeUnit.HOURS.toMillis(1))
        val notAfter = Date(now + TimeUnit.DAYS.toMillis(3650))
        val serial = BigInteger(128, secureRandom).abs()
        val subject = X500Name("CN=$commonName, O=AllInOne")

        val certBuilder = JcaX509v3CertificateBuilder(
            subject,
            serial,
            notBefore,
            notAfter,
            subject,
            keyPair.public,
        )
        val signer = JcaContentSignerBuilder("SHA256withECDSA")
            .setProvider(bcProvider)
            .build(keyPair.private)
        val certificate = JcaX509CertificateConverter()
            .setProvider(bcProvider)
            .getCertificate(certBuilder.build(signer))

        val keyPasswordString = generateHexSecret(PASSWORD_BYTES)
        val keyPassword = keyPasswordString.toCharArray()
        val bearerToken = existingBearerToken ?: generateHexSecret(TOKEN_BYTES)

        val keyStore = KeyStore.getInstance(KEYSTORE_TYPE)
        keyStore.load(null, keyPassword)
        keyStore.setKeyEntry(KEY_ALIAS, keyPair.private, keyPassword, arrayOf(certificate))

        keyStoreFile.outputStream().use { output ->
            keyStore.store(output, keyPassword)
        }
        saveMetadata(keyPasswordString, bearerToken)

        return BridgeIdentity(
            keyStore = keyStore,
            keyStoreFile = keyStoreFile,
            keyAlias = KEY_ALIAS,
            keyPassword = keyPassword,
            certSha256Hex = sha256Hex(certificate.encoded),
            bearerToken = bearerToken,
        )
    }

    private fun saveMetadata(keyPassword: String, bearerToken: String) {
        storageDir.mkdirs()
        val encrypted = EncryptedIdentityMetadata(
            keyPasswordCipher = secretProtector.encrypt(keyPassword),
            bearerTokenCipher = secretProtector.encrypt(bearerToken),
        )
        metadataFile.writeText(json.encodeToString(encrypted))
    }

    private fun generateHexSecret(numBytes: Int): String {
        val bytes = ByteArray(numBytes)
        secureRandom.nextBytes(bytes)
        return bytes.toLowerHex()
    }

    companion object {
        const val KEY_ALIAS = "allinone_bridge"
        private const val KEYSTORE_TYPE = "PKCS12"
        private const val PASSWORD_BYTES = 24
        private const val TOKEN_BYTES = 32

        fun sha256Hex(bytes: ByteArray): String =
            MessageDigest.getInstance("SHA-256").digest(bytes).toLowerHex()

        private fun ByteArray.toLowerHex(): String =
            joinToString(separator = "") { b -> "%02x".format(b) }
    }
}
