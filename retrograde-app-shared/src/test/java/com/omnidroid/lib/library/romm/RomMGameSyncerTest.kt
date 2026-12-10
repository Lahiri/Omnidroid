package com.omnidroid.lib.library.romm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RomMGameSyncerTest {
    @Test
    fun stateSuffixMatchesStatesManagerNamingScheme() {
        assertEquals(".state", stateSuffix("Game (USA).gba.state", "Game (USA).gba"))
        assertEquals(".slot1", stateSuffix("Game (USA).gba.slot1", "Game (USA).gba"))
        assertEquals(".state.metadata", stateSuffix("Game (USA).gba.state.metadata", "Game (USA).gba"))
        assertEquals(".slot2.metadata", stateSuffix("Game (USA).gba.slot2.metadata", "Game (USA).gba"))
    }

    @Test
    fun stateSuffixRejectsOtherFiles() {
        assertNull(stateSuffix("Another Game.state", "Game (USA).gba"))
        assertNull(stateSuffix("Game (USA).gba", "Game (USA).gba"))
        assertNull(stateSuffix("Game (USA).gba.srm", "Game (USA).gba"))
        assertNull(stateSuffix("Game (USA).zip", "Game (USA).gba"))
    }

    @Test
    fun stateSuffixIsCaseInsensitive() {
        assertEquals(".STATE", stateSuffix("Game (USA).gba.STATE", "Game (USA).gba"))
        assertEquals(".slot1", stateSuffix("game (usa).gba.slot1", "Game (USA).gba"))
    }
}
