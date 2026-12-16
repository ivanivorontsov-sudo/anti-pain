package ru.ivanivorontsov.tropa.install

import android.content.Context
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.jce.provider.BouncyCastleProvider
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import ru.ivanivorontsov.tropa.extract.ApkSigningKey
import java.math.BigInteger
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.Security
import java.security.cert.X509Certificate
import java.util.Date

object LocalSigningKey {
    private const val FILE = "tropa-sign.p12"
    private const val ALIAS = "tropa"
    private val password = "tropa-local-apk".toCharArray()

    fun get(context: Context): ApkSigningKey {
        if (Security.getProvider(BouncyCastleProvider.PROVIDER_NAME) == null) {
            Security.addProvider(BouncyCastleProvider())
        }
        val file = context.filesDir.resolve(FILE)
        val store = KeyStore.getInstance("PKCS12")
        if (file.isFile) {
            file.inputStream().use { store.load(it, password) }
        } else {
            store.load(null, password)
            val created = create()
            store.setKeyEntry(ALIAS, created.privateKey, password, created.certificates.toTypedArray())
            file.outputStream().use { store.store(it, password) }
            return created
        }
        val privateKey = store.getKey(ALIAS, password) as java.security.PrivateKey
        val certificates = store.getCertificateChain(ALIAS).map { it as X509Certificate }
        return ApkSigningKey(privateKey, certificates)
    }

    private fun create(): ApkSigningKey {
        val generator = KeyPairGenerator.getInstance("RSA")
        generator.initialize(2048)
        val pair = generator.generateKeyPair()
        val now = Date()
        val later = Date(now.time + 366L * 24 * 60 * 60 * 1000)
        val name = X500Name("CN=Tropa")
        val builder = JcaX509v3CertificateBuilder(
            name,
            BigInteger.valueOf(now.time),
            now,
            later,
            name,
            pair.public,
        )
        val signer = JcaContentSignerBuilder("SHA256withRSA").build(pair.private)
        val certificate = JcaX509CertificateConverter().getCertificate(builder.build(signer))
        return ApkSigningKey(pair.private, listOf(certificate))
    }
}
