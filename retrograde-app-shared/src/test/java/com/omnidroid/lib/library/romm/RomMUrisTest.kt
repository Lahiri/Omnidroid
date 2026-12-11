package com.omnidroid.lib.library.romm

import com.omnidroid.lib.library.db.entity.RomMRomEntity
import com.omnidroid.lib.savesync.romm.RomMRom
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RomMUrisTest {
    private fun rom(
        fsName: String = "Game (USA).gba",
        urlCover: String? = null,
        pathCoverSmall: String? = null,
        pathCoverS: String? = null,
    ) = RomMRom(
        id = 1,
        platformId = 1,
        fsName = fsName,
        fsNameNoExt = fsName.substringBeforeLast('.'),
        urlCover = urlCover,
        pathCoverSmall = pathCoverSmall,
        pathCoverS = pathCoverS,
    )

    @Test
    fun remoteUrisRoundTripTheRomId() {
        assertEquals(42, RomMUris.romId(RomMUris.remoteUri(42)))
        assertTrue(RomMUris.isRemoteUri(RomMUris.remoteUri(42)))
        assertFalse(RomMUris.isRemoteUri("content://folder/Game.zip"))
        assertFalse(RomMUris.isRemoteUri("file:///storage/Game.zip"))
        assertNull(RomMUris.romId("content://folder/Game.zip"))
        assertNull(RomMUris.romId("romm://not-a-number"))
        assertNull(RomMUris.romId("42"))
    }

    @Test
    fun prefersCoversServedByRomM() {
        assertEquals(
            "https://romm.example.com/assets/romm/resources/roms/1/1/cover/small.png?ts=2026",
            rom(pathCoverSmall = "/assets/romm/resources/roms/1/1/cover/small.png?ts=2026")
                .smallCoverUrl("https://romm.example.com/"),
        )
    }

    @Test
    fun fallsBackToTheRomM4CoverPathThenToTheExternalUrl() {
        assertEquals(
            "https://romm.example.com/assets/romm/resources/1/cover/s.png",
            rom(pathCoverSmall = "   ", pathCoverS = "/assets/romm/resources/1/cover/s.png")
                .smallCoverUrl("https://romm.example.com/"),
        )
        assertEquals(
            "https://images.igdb.com/igdb/image/upload/t_cover_big/co1r7r.jpg",
            rom(urlCover = "https://images.igdb.com/igdb/image/upload/t_original/co1r7r.jpg")
                .smallCoverUrl("https://romm.example.com/"),
        )
        assertNull(rom(pathCoverSmall = "", pathCoverS = "", urlCover = "  ").smallCoverUrl("https://romm.example.com/"))
        assertNull(rom().smallCoverUrl("https://romm.example.com/"))
    }
}

class RomMMatchingTest {
    @Test
    fun localArchiveMatchesItsDocumentNameAndInnerRomName() {
        assertEquals(
            setOf("inner.gba", "inner", "archive.zip", "archive"),
            localFileNames("Inner.gba", "Archive.zip"),
        )
        assertEquals(setOf("game.gba", "game"), localFileNames("Game.gba", null))
    }

    @Test
    fun refusesMatchesAcrossDifferentSystems() {
        val gba = RomMRomEntity(1, "gba", "Tetris.zip", "Tetris")
        val gb = RomMRomEntity(2, "gb", "Tetris.zip", "Tetris")
        assertNull(emptyList<RomMRomEntity>().singleSystemMatch())
        assertEquals(gba, listOf(gba, gba.copy(romId = 3)).singleSystemMatch())
        assertNull(listOf(gba, gb).singleSystemMatch())
    }
}
