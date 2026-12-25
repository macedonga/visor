package com.macedonga.visor.core.identity

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.ProviderException
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Seals data with an AES-GCM key kept in the Android Keystore. */
class KeystoreSealer(private val alias: String = DEFAULT_ALIAS) : Sealer {

    override fun seal(data: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key() ?: generate())
        cipher.updateAAD(MAGIC)
        // The keystore picks the IV and refuses one we pick.
        val iv = cipher.iv
        check(iv.size == IV_BYTES) { "the keystore chose a ${iv.size} byte IV" }
        return MAGIC + iv + cipher.doFinal(data)
    }

    /** @throws SealLostException if the blob is damaged or its key is gone, [SealingException] if the keystore fails, now or for good. */
    override fun unseal(blob: ByteArray): ByteArray {
        if (!blob.startsWithMagic()) throw SealLostException("not a sealed blob")
        if (blob.size < MAGIC.size + IV_BYTES) {
            throw SealLostException("the store is damaged")
        }
        val key = key() ?: throw SealLostException("the key of the store is gone")
        return try {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(
                Cipher.DECRYPT_MODE,
                key,
                GCMParameterSpec(TAG_BITS, blob, MAGIC.size, IV_BYTES),
            )
            cipher.updateAAD(MAGIC)
            cipher.doFinal(blob, MAGIC.size + IV_BYTES, blob.size - MAGIC.size - IV_BYTES)
        } catch (error: AEADBadTagException) {
            throw SealLostException("the store was sealed with another key", error)
        } catch (error: GeneralSecurityException) {
            throw SealingException("the store will not open", error)
        } catch (error: ProviderException) {
            throw SealingException("the store will not open", error)
        }
    }

    private fun ByteArray.startsWithMagic(): Boolean = size >= MAGIC.size && MAGIC.indices.all { this[it] == MAGIC[it] }

    // Null only when Android says there is no such key. getEntry says null for a keystore that failed too, and a key made
    // then would replace the one that opens the store.
    private fun key(): SecretKey? = try {
        KeyStore.getInstance(PROVIDER).apply { load(null) }.getKey(alias, null) as SecretKey?
    } catch (error: GeneralSecurityException) {
        throw SealingException("the keystore does not give the key", error)
    } catch (error: ProviderException) {
        throw SealingException("the keystore does not give the key", error)
    }

    private fun generate(): SecretKey {
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER)
        generator.init(
            KeyGenParameterSpec.Builder(
                alias,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(KEY_BITS)
                .setUserAuthenticationRequired(false)
                .build(),
        )
        return generator.generateKey()
    }

    companion object {
        private const val DEFAULT_ALIAS = "visor.identity.store"

        /** Marks a sealed blob; also the GCM associated data. */
        private val MAGIC: ByteArray = "VKS1".toByteArray(Charsets.US_ASCII)

        private const val PROVIDER = "AndroidKeyStore"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val KEY_BITS = 256
        private const val IV_BYTES = 12
        private const val TAG_BITS = 128
    }
}
