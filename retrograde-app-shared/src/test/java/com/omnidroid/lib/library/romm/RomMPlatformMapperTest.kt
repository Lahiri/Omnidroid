package com.omnidroid.lib.library.romm

import com.omnidroid.lib.library.SystemID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RomMPlatformMapperTest {
    @Test
    fun mapsSlugsOfBothRomMConventions() {
        assertEquals(SystemID.GENESIS, RomMPlatformMapper.mapToSystem("genesis"))
        assertEquals(SystemID.GENESIS, RomMPlatformMapper.mapToSystem("mega-drive"))
        assertEquals(SystemID.SEGACD, RomMPlatformMapper.mapToSystem("sega-cd"))
        assertEquals(SystemID.SEGACD, RomMPlatformMapper.mapToSystem("segacd"))
        assertEquals(SystemID.GENESIS, RomMPlatformMapper.mapToSystem(null, "megadrive"))
        assertEquals(SystemID.FBNEO, RomMPlatformMapper.mapToSystem("neogeoaes"))
        assertEquals(SystemID.FBNEO, RomMPlatformMapper.mapToSystem("neogeomvs"))
        assertEquals(SystemID.FBNEO, RomMPlatformMapper.mapToSystem("arcade"))
    }

    @Test
    fun neoGeoPocketColorIsNotGameCube() {
        assertEquals(SystemID.NGC, RomMPlatformMapper.mapToSystem("ngpc"))
        assertEquals(SystemID.NGC, RomMPlatformMapper.mapToSystem("neo-geo-pocket-color"))
        assertEquals(SystemID.NGP, RomMPlatformMapper.mapToSystem("ngp"))
        assertEquals(SystemID.GAMECUBE, RomMPlatformMapper.mapToSystem("gc"))
        assertEquals(SystemID.GAMECUBE, RomMPlatformMapper.mapToSystem("gamecube"))
    }

    @Test
    fun ignoresUnknownPlatforms() {
        assertNull(RomMPlatformMapper.mapToSystem("totally-unknown-slug"))
        assertNull(RomMPlatformMapper.mapToSystem(null, null))
    }

    @Test
    fun fallsBackToTheFolderSlug() {
        assertEquals(SystemID.SNES, RomMPlatformMapper.mapToSystem("snes", "super-famicom"))
        assertEquals(SystemID.WSC, RomMPlatformMapper.mapToSystem(null, "wonderswan-color"))
        // The first match wins when both slugs are known.
        assertEquals(SystemID.NES, RomMPlatformMapper.mapToSystem("nes", "super-famicom"))
    }

    @Test
    fun mapsSystemsOmnidroidSupportsBeyondLemuroid() {
        assertEquals(SystemID.SWITCH, RomMPlatformMapper.mapToSystem("switch"))
        assertEquals(SystemID.PS3, RomMPlatformMapper.mapToSystem("ps3"))
        assertEquals(SystemID.WII_U, RomMPlatformMapper.mapToSystem("wiiu"))
        assertEquals(SystemID.DREAMCAST, RomMPlatformMapper.mapToSystem("dc"))
        assertEquals(SystemID.SATURN, RomMPlatformMapper.mapToSystem("saturn"))
        assertEquals(SystemID.PS2, RomMPlatformMapper.mapToSystem("ps2"))
        assertEquals(SystemID.PC_ENGINE_CD, RomMPlatformMapper.mapToSystem("pcengine-cd"))
        assertEquals(SystemID.WII, RomMPlatformMapper.mapToSystem("WII"))
    }
}
