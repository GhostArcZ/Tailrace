package com.tailrace.app.data.backup

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class BackupLockTest {
    private val backup = """{"app":"Tailrace","version":1,"downloads":[{"fileName":"holiday.mp4"}]}""".toByteArray()

    /** Few rounds: the tests don't need it slow. */
    private fun key(password: String) = BackupKey.of(password, ByteArray(16) { it.toByte() }, 10)

    @Test
    fun onlyItsPasswordOpensIt() {
        val locked = BackupLock.lock(backup, key("correct horse"))
        assertTrue(BackupLock.isLocked(locked))
        assertFalse(BackupLock.isLocked(backup))
        assertFalse("nothing of it can be read", "holiday" in locked.decodeToString())
        assertArrayEquals(backup, BackupLock.unlock(locked, "correct horse"))
        assertThrows(WrongPasswordException::class.java) { BackupLock.unlock(locked, "correct horsf") }
    }

    @Test
    fun aRealKeyWorksToo() {
        assertArrayEquals(backup, BackupLock.unlock(BackupLock.lock(backup, BackupKey.of("påssword")), "påssword"))
        // The same letters, the accent written as a character of its own.
        assertArrayEquals(backup, BackupLock.unlock(BackupLock.lock(backup, key("påssword")), "pa\u030Assword"))
    }

    @Test
    fun aKeptKeyLocksAsThePasswordDoes() {
        val kept = BackupKey.decode(key("correct horse").encoded())!!
        assertArrayEquals(backup, BackupLock.unlock(BackupLock.lock(backup, kept), "correct horse"))
        assertEquals(null, BackupKey.decode("nonsense"))
        // Twice the same backup and key never give the same file.
        assertFalse(BackupLock.lock(backup, kept).contentEquals(BackupLock.lock(backup, kept)))
    }

    @Test
    fun aDamagedOrForeignFileIsRefused() {
        val locked = BackupLock.lock(backup, key("correct horse")).decodeToString()
        listOf(
            locked.replace("\"iterations\":10", "\"iterations\":999999999"),
            locked.replace("\"iterations\":10", "\"iterations\":0"),
            locked.replace("Tailrace", "Other"),
            locked.replace("\"data\":\"", "\"data\":\"%%"),
            locked.dropLast(20),
        ).forEach { file ->
            val e = assertThrows(IOException::class.java) { BackupLock.unlock(file.toByteArray(), "correct horse") }
            assertFalse("it isn't the password's fault", e is WrongPasswordException)
        }
    }
}
