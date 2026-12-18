package com.orangemedia

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.nio.ByteBuffer
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

object VaultCrypto {
    private const val ALIAS = "orangemedia_vault_master_v1"
    const val CHUNK = 64 * 1024
    const val TAG = 16

    /** Non-exportable AES-256 key living in the Android Keystore. */
    private fun master(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        kg.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return kg.generateKey()
    }

    /** AES-GCM with the Keystore key. Output = 12-byte IV + ciphertext + tag. For small blobs only. */
    fun sealSmall(plain: ByteArray): ByteArray {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, master())
        return c.iv + c.doFinal(plain)
    }

    fun openSmall(blob: ByteArray): ByteArray {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, master(), GCMParameterSpec(128, blob, 0, 12))
        return c.doFinal(blob, 12, blob.size - 12)
    }

    fun randomBytes(n: Int): ByteArray = ByteArray(n).also { SecureRandom().nextBytes(it) }

    fun nonce(prefix: ByteArray, index: Long): ByteArray {
        val n = ByteArray(12)
        System.arraycopy(prefix, 0, n, 0, 4)
        ByteBuffer.wrap(n, 4, 8).putLong(index)
        return n
    }

    fun encryptChunk(key: ByteArray, nonce: ByteArray, data: ByteArray, len: Int): ByteArray {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
        return c.doFinal(data, 0, len)
    }

    fun decryptChunk(key: ByteArray, nonce: ByteArray, enc: ByteArray): ByteArray {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
        return c.doFinal(enc)
    }
}

sealed interface Verify {
    object Ok : Verify
    data class Wrong(val failures: Int, val lockMs: Long) : Verify
    data class Locked(val ms: Long) : Verify
}

/** Password gate. Only a salted PBKDF2 hash is stored, never the password. */
class VaultAuth(ctx: Context) {
    private val p = ctx.getSharedPreferences("vault_auth", Context.MODE_PRIVATE)
    private val iterations = 120_000

    fun isSet() = p.contains("hash")

    var timeoutSec: Int
        get() = p.getInt("timeout", 60)
        set(v) { p.edit().putInt("timeout", v).apply() }

    fun lockRemainingMs(): Long = maxOf(0L, p.getLong("lock_until", 0L) - System.currentTimeMillis())

    private fun derive(pw: CharArray, salt: ByteArray, it: Int): ByteArray {
        val spec = PBEKeySpec(pw, salt, it, 256)
        try {
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }

    fun setPassword(pw: CharArray) {
        val salt = VaultCrypto.randomBytes(16)
        val h = derive(pw, salt, iterations)
        p.edit()
            .putString("salt", Base64.encodeToString(salt, Base64.NO_WRAP))
            .putString("hash", Base64.encodeToString(h, Base64.NO_WRAP))
            .putInt("iter", iterations).putInt("fails", 0).putLong("lock_until", 0L)
            .apply()
    }

    fun verify(pw: CharArray): Verify {
        val left = lockRemainingMs()
        if (left > 0) return Verify.Locked(left)
        val salt = Base64.decode(p.getString("salt", "") ?: "", Base64.NO_WRAP)
        val stored = Base64.decode(p.getString("hash", "") ?: "", Base64.NO_WRAP)
        val h = derive(pw, salt, p.getInt("iter", iterations))
        if (MessageDigest.isEqual(h, stored)) {
            p.edit().putInt("fails", 0).putLong("lock_until", 0L).apply()
            return Verify.Ok
        }
        val f = p.getInt("fails", 0) + 1
        var lock = 0L
        val e = p.edit().putInt("fails", f)
        if (f >= 5) {
            lock = minOf(30_000L * (f - 4), 600_000L)
            e.putLong("lock_until", System.currentTimeMillis() + lock)
        }
        e.apply()
        return Verify.Wrong(f, lock)
    }

    /** Requires the existing password. */
    fun changePassword(old: CharArray, new: CharArray): Verify {
        val r = verify(old)
        if (r is Verify.Ok) setPassword(new)
        return r
    }
}
