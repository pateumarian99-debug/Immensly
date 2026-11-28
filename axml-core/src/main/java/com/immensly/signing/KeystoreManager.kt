package com.immensly.signing

import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.cert.X509v3CertificateBuilder
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import java.io.File
import java.math.BigInteger
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.Security
import java.security.cert.X509Certificate
import java.util.Date
import org.bouncycastle.jce.provider.BouncyCastleProvider

/** The signing identity a clone is built with: a private key plus its self-signed certificate. */
data class SigningIdentity(val privateKey: PrivateKey, val certificate: X509Certificate)

/**
 * Generates and persists a single self-signed RSA signing identity (as a PKCS12
 * keystore), reused for every clone this app produces. Using one stable key per
 * installation means clone updates/reinstalls keep working, while every clone is still
 * independently installable (distinct package name) alongside the original app and
 * other clones.
 */
object KeystoreManager {
    private const val ALIAS = "immensly-clone-key"
    private const val KEYSTORE_PASSWORD = "immensly" // local on-device file, not a network secret

    init {
        if (Security.getProvider("BC") == null) Security.addProvider(BouncyCastleProvider())
    }

    fun loadOrCreate(keystoreFile: File): SigningIdentity {
        val ks = KeyStore.getInstance("PKCS12")
        if (keystoreFile.exists()) {
            keystoreFile.inputStream().use { ks.load(it, KEYSTORE_PASSWORD.toCharArray()) }
            val key = ks.getKey(ALIAS, KEYSTORE_PASSWORD.toCharArray()) as PrivateKey
            val cert = ks.getCertificate(ALIAS) as X509Certificate
            return SigningIdentity(key, cert)
        }

        val identity = generate()
        ks.load(null, null)
        ks.setKeyEntry(
            ALIAS,
            identity.privateKey,
            KEYSTORE_PASSWORD.toCharArray(),
            arrayOf(identity.certificate),
        )
        keystoreFile.parentFile?.mkdirs()
        keystoreFile.outputStream().use { ks.store(it, KEYSTORE_PASSWORD.toCharArray()) }
        return identity
    }

    private fun generate(): SigningIdentity {
        val keyPair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()

        val now = System.currentTimeMillis()
        val notBefore = Date(now - 24L * 60 * 60 * 1000)
        val notAfter = Date(now + 30L * 365 * 24 * 60 * 60 * 1000) // ~30 years, like debug keys
        val subject = X500Name("CN=Immensly Clone, O=Immensly")

        val builder: X509v3CertificateBuilder = JcaX509v3CertificateBuilder(
            subject,
            BigInteger.valueOf(now),
            notBefore,
            notAfter,
            subject,
            keyPair.public,
        )
        val signer = JcaContentSignerBuilder("SHA256withRSA").build(keyPair.private)
        val cert = JcaX509CertificateConverter().getCertificate(builder.build(signer))
        return SigningIdentity(keyPair.private, cert)
    }
}
