package com.omnidroid.lib.savesync.romm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RomMSaveSyncManagerTest {
    private fun save(
        id: Int,
        romId: Int,
        fileName: String,
        updatedAt: String?,
        fileSizeBytes: Long? = 32768,
    ) = RomMAsset(
        id = id,
        romId = romId,
        fileName = fileName,
        fileSizeBytes = fileSizeBytes,
        contentHash = null,
        updatedAt = updatedAt,
    )

    @Test
    fun newestSaveByRomPrefersAWiderClientSaveOverTheOmnidroidOne() {
        // The Final Fantasy VI Advance scenario: the user's progress was saved by the RomM web
        // player under a bracketed name, while the Omnidroid-format save is older.
        val webPlayerSave =
            save(
                16,
                3,
                "Final Fantasy 6 Advance # GBA [2026-09-11_17-37-28].srm",
                "2026-09-11T17:37:28+00:00",
            )
        val omnidroidSave =
            save(15, 3, "Final Fantasy 6 Advance # GBA.srm", "2026-09-03T12:18:24+00:00")

        val newest = newestSaveByRom(listOf(omnidroidSave, webPlayerSave))[3]

        assertEquals(webPlayerSave, newest)
    }

    @Test
    fun newestSaveByRomGroupsByRom() {
        val a1 = save(1, 10, "Game A.srm", "2026-01-02T00:00:00+00:00")
        val a2 = save(2, 10, "Game A [web].srm", "2026-01-01T00:00:00+00:00")
        val b1 = save(3, 20, "Game B.srm", "2026-01-01T00:00:00+00:00")

        val byRom = newestSaveByRom(listOf(a1, a2, b1))

        assertEquals(a1, byRom[10])
        assertEquals(b1, byRom[20])
        assertEquals(2, byRom.size)
    }

    @Test
    fun newestSaveByRomIgnoresEmptySaves() {
        val empty = save(1, 3, "Game.srm", "2026-12-05T00:00:00+00:00", fileSizeBytes = 0)
        val nonEmpty = save(2, 3, "Game [web].srm", "2026-01-01T00:00:00+00:00")

        val newest = newestSaveByRom(listOf(empty, nonEmpty))[3]

        assertEquals(nonEmpty, newest)
        assertNull(newestSaveByRom(listOf(empty))[3])
    }

    @Test
    fun newestSaveByRomComparesParsedTimestamps() {
        val withOffset =
            save(1, 3, "Game.srm", "2026-12-05T18:00:00+02:00")
        val utc = save(2, 3, "Game [web].srm", "2026-12-05T17:00:00+00:00")

        // 18:00+02:00 is 16:00 UTC, which is older than 17:00 UTC.
        val newest = newestSaveByRom(listOf(withOffset, utc))[3]

        assertEquals(utc, newest)
    }

    @Test
    fun newestSaveByRomTreatsMissingTimestampsAsOldest() {
        val noTimestamp = save(1, 3, "Game.srm", null)
        val dated = save(2, 3, "Game [web].srm", "2020-01-01T00:00:00+00:00")

        assertEquals(dated, newestSaveByRom(listOf(noTimestamp, dated))[3])
    }

    @Test
    fun normalizeServerUrlHandlesBlankSchemesAndTrailingSlashes() {
        assertEquals("", RomMConfig.normalizeServerUrl(""))
        assertEquals("", RomMConfig.normalizeServerUrl("   "))
        assertEquals("https://romm.example.com/", RomMConfig.normalizeServerUrl("romm.example.com"))
        assertEquals("http://192.168.1.5:8080/", RomMConfig.normalizeServerUrl("http://192.168.1.5:8080///"))
    }
}
