package com.macedonga.visor.core.link

import kotlinx.serialization.Serializable
import org.bouncycastle.asn1.ASN1EncodableVector
import org.bouncycastle.asn1.ASN1Encoding
import org.bouncycastle.asn1.ASN1Integer
import org.bouncycastle.asn1.DERBitString
import org.bouncycastle.asn1.DERSequence
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.asn1.x509.AlgorithmIdentifier
import org.bouncycastle.asn1.x509.SubjectPublicKeyInfo
import org.bouncycastle.asn1.x509.Time
import org.bouncycastle.asn1.x509.V3TBSCertificateGenerator
import org.bouncycastle.asn1.x9.X9ObjectIdentifiers
import java.math.BigInteger
import java.net.Socket
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.Certificate
import java.security.cert.CertificateException
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Date
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.X509ExtendedTrustManager

/**
 * One end's key and the certificate that carries it. Nobody signs the certificate: each end pins the other's key at
 * pairing and looks at nothing else in it.
 */
actual class LinkIdentity private constructor(actual val id: String, private val key: PrivateKey, val certificate: X509Certificate) {
    /** What the other end pins. */
    actual val keyHash: ByteArray = keyHash(certificate)

    /** TLS with this end's certificate. [trusted] decides on the other end's key hash during the handshake. */
    fun tls(trusted: (ByteArray) -> Boolean): SSLContext {
        val store = KeyStore.getInstance(KeyStore.getDefaultType())
        store.load(null, null)
        store.setKeyEntry("visor", key, PASSWORD, arrayOf(certificate))
        val keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
        keys.init(store, PASSWORD)
        return SSLContext.getInstance("TLS").apply { init(keys.keyManagers, arrayOf(Pin(trusted)), null) }
    }

    internal fun stored(): Stored = Stored(id, key.encoded.base64(), certificate.encoded.base64())

    @Serializable
    internal class Stored(val id: String, val key: String, val certificate: String)

    companion object {
        private val PASSWORD = "visor".toCharArray()
        private const val DAY_MS = 86_400_000L

        fun create(): LinkIdentity {
            val pair = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
            return LinkIdentity(random(6).base64(), pair.private, selfSigned(pair))
        }

        internal fun of(stored: Stored): LinkIdentity? = try {
            val key = KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(stored.key.unbase64()))
            val certificate = CertificateFactory.getInstance("X.509")
                .generateCertificate(stored.certificate.unbase64()!!.inputStream()) as X509Certificate
            LinkIdentity(stored.id, key, certificate)
        } catch (e: Exception) {
            null
        }

        private fun selfSigned(pair: KeyPair): X509Certificate {
            val algorithm = AlgorithmIdentifier(X9ObjectIdentifiers.ecdsa_with_SHA256)
            val name = X500Name("CN=Visor")
            val now = System.currentTimeMillis()
            val body = V3TBSCertificateGenerator().apply {
                setSerialNumber(ASN1Integer(BigInteger(63, SecureRandom()).add(BigInteger.ONE)))
                setSignature(algorithm)
                setIssuer(name)
                setSubject(name)
                // Nobody reads the dates; they only have to be there.
                setStartDate(Time(Date(now - DAY_MS)))
                setEndDate(Time(Date(now + 36_500 * DAY_MS)))
                setSubjectPublicKeyInfo(SubjectPublicKeyInfo.getInstance(pair.public.encoded))
            }.generateTBSCertificate()
            val signature = Signature.getInstance("SHA256withECDSA").run {
                initSign(pair.private)
                update(body.getEncoded(ASN1Encoding.DER))
                sign()
            }
            val parts = ASN1EncodableVector().apply {
                add(body)
                add(algorithm)
                add(DERBitString(signature))
            }
            return CertificateFactory.getInstance("X.509")
                .generateCertificate(DERSequence(parts).encoded.inputStream()) as X509Certificate
        }
    }
}

/** SHA-256 of a certificate's public key. */
fun keyHash(certificate: Certificate): ByteArray = sha256(certificate.publicKey.encoded)

/** Trust by key alone: the chain, the names and the dates say nothing here. */
private class Pin(private val trusted: (ByteArray) -> Boolean) : X509ExtendedTrustManager() {
    private fun check(chain: Array<out X509Certificate>?) {
        val leaf = chain?.firstOrNull() ?: throw CertificateException("No certificate")
        if (!trusted(keyHash(leaf))) throw CertificateException("Not the linked device")
    }

    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = check(chain)
    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?, socket: Socket?) = check(chain)
    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?, engine: SSLEngine?) = check(chain)
    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = check(chain)
    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?, socket: Socket?) = check(chain)
    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?, engine: SSLEngine?) = check(chain)
    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
}
