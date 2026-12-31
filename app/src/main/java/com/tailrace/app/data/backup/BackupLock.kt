package com.tailrace.app.data.backup

import kotlinx.serialization.SerializationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.SecureRandom
import java.text.Normalizer
import java.util.Base64
import javax.crypto.BadPaddingException
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/** The backup has a password, and none was given. */
class BackupLockedException : IOException("The backup is locked with a password")

/** The password isn't the backup's (or the locked file was damaged, which looks the same). */
class WrongPasswordException : IOException("Wrong password")

/**
 * What a password becomes: the key that locks a backup, and how it was made, which the file says so
 * that the password makes it again. Automatic backups keep this, never the password itself.
 */
class BackupKey(val salt: ByteArray, val iterations: Int, val secret: ByteArray) {
    /** As one line of text, for the settings. */
    fun encoded(): String = listOf(iterations.toString(), base64(salt), base64(secret)).joinToString(":")

    companion object {
        private const val KEY_BYTES = 32

        /** What OWASP asks of PBKDF2 with SHA-256; a second or a few on a phone, and each guess costs as much. */
        private const val ITERATIONS = 600_000

        /** More than this and the file isn't one of ours, and would keep the phone busy for minutes. */
        private const val MAX_ITERATIONS = 5_000_000
        private const val KEY_BITS = 256

        /** A new key for [password], with a salt of its own. Takes a second or a few. */
        fun of(password: String): BackupKey = of(password, ByteArray(16).also(SecureRandom()::nextBytes), ITERATIONS)

        internal fun of(password: String, salt: ByteArray, iterations: Int): BackupKey {
            if (iterations !in 1..MAX_ITERATIONS || salt.isEmpty()) throw IOException("Not a Tailrace backup")
            // The same password typed on two keyboards can differ in how an accent is written.
            val spec = PBEKeySpec(Normalizer.normalize(password, Normalizer.Form.NFC).toCharArray(), salt, iterations, KEY_BITS)
            return try {
                BackupKey(salt, iterations, SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded)
            } finally {
                spec.clearPassword()
            }
        }

        fun decode(text: String): BackupKey? = runCatching {
            val (iterations, salt, secret) = text.split(':')
            BackupKey(fromBase64(salt), iterations.toInt(), fromBase64(secret))
        }.getOrNull()?.takeIf { it.iterations in 1..MAX_ITERATIONS && it.salt.isNotEmpty() && it.secret.size == KEY_BYTES }
    }
}

/** A backup locked with a password: the backup's own text, encrypted (AES-256-GCM). */
@Serializable
private data class LockedFile(val app: String, val lock: Lock, val data: String) {
    @Serializable
    data class Lock(val version: Int, val iterations: Int, val salt: String, val iv: String)
}

internal object BackupLock {
    private const val VERSION = 1
    private const val IV_BYTES = 12
    private const val TAG_BITS = 128
    private const val HEAD_BYTES = 200
    private val json = Json { ignoreUnknownKeys = true }

    /** The object [LockedFile.lock] is; no text in a backup without a password can look like it, as its quotes are escaped. */
    private val LOCK = Regex("\"lock\"\\s*:\\s*\\{")

    fun lock(backup: ByteArray, key: BackupKey): ByteArray {
        // The key may lock many backups (automatic ones): the IV is new each time.
        val iv = ByteArray(IV_BYTES).also(SecureRandom()::nextBytes)
        val data = cipher(Cipher.ENCRYPT_MODE, key, iv).doFinal(backup)
        val file = LockedFile(BackupFile.APP, LockedFile.Lock(VERSION, key.iterations, base64(key.salt), base64(iv)), base64(data))
        return json.encodeToString(LockedFile.serializer(), file).toByteArray()
    }

    /** Whether [raw] is a backup [lock] made: it says so at its start. */
    fun isLocked(raw: ByteArray): Boolean = LOCK.containsMatchIn(raw.decodeToString(0, minOf(raw.size, HEAD_BYTES)))

    /** The backup inside [raw]. Throws [WrongPasswordException], or an [IOException] when it is no locked backup of ours. */
    fun unlock(raw: ByteArray, password: String): ByteArray {
        try {
            val file = json.decodeFromString(LockedFile.serializer(), raw.decodeToString())
            if (file.app != BackupFile.APP || file.lock.version != VERSION) throw IOException("Not a Tailrace backup")
            val iv = fromBase64(file.lock.iv)
            if (iv.size != IV_BYTES) throw IOException("Not a Tailrace backup")
            val key = BackupKey.of(password, fromBase64(file.lock.salt), file.lock.iterations)
            return cipher(Cipher.DECRYPT_MODE, key, iv).doFinal(fromBase64(file.data))
        } catch (e: BadPaddingException) {
            throw WrongPasswordException()
        } catch (e: SerializationException) {
            throw IOException("Not a Tailrace backup", e)
        } catch (e: IllegalArgumentException) {
            throw IOException("Not a Tailrace backup", e)
        } catch (e: GeneralSecurityException) {
            throw IOException("Not a Tailrace backup", e)
        }
    }

    private fun cipher(mode: Int, key: BackupKey, iv: ByteArray): Cipher =
        Cipher.getInstance("AES/GCM/NoPadding").apply { init(mode, SecretKeySpec(key.secret, "AES"), GCMParameterSpec(TAG_BITS, iv)) }
}

private fun base64(bytes: ByteArray): String = Base64.getEncoder().encodeToString(bytes)

private fun fromBase64(text: String): ByteArray = Base64.getDecoder().decode(text)
