package com.tailrace.app.data.backup

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** A backup can come from anyone: only what can be a download is taken over as one. */
class BackupLocationsTest {
    private val app = "com.tailrace.app"
    private val finished = File("/storage/emulated/0/Android/data/$app/files/Download")

    private fun usable(location: String) = BackupLocations.isUsable(location, app, finished)

    @Test
    fun downloadsInSharedStorageAreTaken() {
        assertTrue(usable("/storage/emulated/0/Download/a.zip"))
        assertTrue(usable("/sdcard/Download/a.zip"))
        assertTrue(usable("/storage/1234-ABCD/Films/b.mkv"))
        assertTrue(usable("content://media/external/downloads/12"))
        assertTrue(usable("content://com.android.externalstorage.documents/tree/primary%3AFilms/document/primary%3AFilms%2Fb.mkv"))
        assertTrue(usable("$finished/a.zip"))
    }

    @Test
    fun filesOfTheAppItselfAreNot() {
        assertFalse(usable("/data/data/$app/databases/tailrace.db"))
        assertFalse(usable("/data/user/0/$app/files/datastore/proxy.preferences_pb"))
        assertFalse(usable("/storage/emulated/0/../../../data/data/$app/databases/tailrace.db"))
        assertFalse(usable("/storage/emulated/0/Android/data/$app/files/x.part"))
        assertFalse(usable("$finished/../x.part"))
        assertFalse(usable("content://$app.files/x"))
        assertFalse(usable("databases/tailrace.db"))
        assertFalse(usable(""))
    }
}
