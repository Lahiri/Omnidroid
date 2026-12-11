package com.omnidroid.lib.library.romm

import com.omnidroid.lib.library.SystemID
import java.util.Locale

/**
 * Maps RomM platforms to Omnidroid systems. RomM identifies a platform with a slug (e.g. "ngp") and
 * a folder slug (e.g. "neo-geo-pocket"), which differ for some platforms, so both are accepted.
 * Platforms with no mapping, or not supported by Omnidroid cores, are ignored.
 *
 * Note the naming trap: Omnidroid's [SystemID.NGC] is Neo Geo Pocket **Color** (RomM slug "ngpc"),
 * while Nintendo GameCube is the separate [SystemID.GAMECUBE] (RomM slug "gc").
 */
object RomMPlatformMapper {
    private val SLUGS_TO_SYSTEM: Map<String, SystemID> =
        buildMap {
            fun system(
                system: SystemID,
                vararg slugs: String,
            ) {
                slugs.forEach { put(it.lowercase(Locale.ROOT), system) }
            }

            system(SystemID.NES, "nes", "famicom", "nintendo-entertainment-system")
            system(SystemID.SNES, "snes", "sfam", "super-famicom", "super-nintendo")
            system(SystemID.GB, "gb", "gameboy", "game-boy")
            system(SystemID.GBC, "gbc", "gameboycolor", "game-boy-color")
            system(SystemID.GBA, "gba", "gameboyadvance", "game-boy-advance")
            system(SystemID.N64, "n64", "nintendo64", "nintendo-64")
            system(SystemID.NDS, "nds", "nintendods", "nintendo-ds", "ds")
            system(SystemID.NINTENDO_3DS, "3ds", "n3ds", "nintendo3ds", "nintendo-3ds")
            system(SystemID.DOS, "dos", "ms-dos", "pc-dos")
            system(SystemID.PSX, "psx", "ps1", "playstation", "sony-playstation")
            system(SystemID.PS2, "ps2", "playstation2", "sony-playstation2")
            system(SystemID.PS3, "ps3", "playstation3", "sony-playstation3")
            system(SystemID.PSP, "psp", "playstationportable", "sony-playstation-portable")
            system(SystemID.GENESIS, "genesis", "mega-drive", "megadrive", "sega-genesis", "md")
            system(SystemID.SEGACD, "segacd", "sega-cd", "sega-mega-cd", "mega-cd", "megacd", "scd")
            system(SystemID.SEGA32X, "32x", "sega32x", "sega-32x", "sega_32x", "mega-32x")
            system(SystemID.SMS, "sms", "mastersystem", "master-system", "sega-master-system")
            system(SystemID.SG1000, "sg1000", "sg-1000", "sega-sg1000")
            system(SystemID.GG, "gg", "gamegear", "game-gear", "sega-game-gear")
            system(SystemID.ATARI2600, "atari2600", "atari-2600", "a2600", "2600")
            system(SystemID.ATARI5200, "atari5200", "atari-5200", "a5200", "5200")
            system(SystemID.ATARI7800, "atari7800", "atari-7800", "a7800", "7800")
            system(SystemID.ATARI800, "atari800", "atari-800", "a800", "800")
            system(SystemID.LYNX, "lynx", "atari-lynx", "atarilynx")
            system(SystemID.JAGUAR, "jaguar", "atari-jaguar", "atarijaguar")
            system(SystemID.PC_ENGINE, "pce", "pc-engine", "pcengine", "tg16", "turbografx-16", "turbografx16")
            system(
                SystemID.PC_ENGINE_CD,
                "pce-cd",
                "pc-engine-cd",
                "pcengine-cd",
                "pcenginecd",
                "pcecd",
                "tgcd",
                "turbografx-cd",
                "turbografx16-cd",
            )
            system(SystemID.NGP, "ngp", "neo-geo-pocket", "neogeo-pocket")
            system(SystemID.NGC, "ngpc", "neo-geo-pocket-color", "neogeo-pocket-color")
            system(SystemID.WS, "ws", "wonderswan", "wswan", "bandai-wonderswan")
            system(SystemID.WSC, "wsc", "wonderswan-color", "wonderswan-colour", "wswancol")
            system(SystemID.FBNEO, "arcade", "fbneo", "finalburn-neo", "neogeo", "neogeoaes", "neogeomvs")
            system(SystemID.GAMECUBE, "gc", "gamecube", "nintendo-gamecube", "ngc")
            system(SystemID.WII, "wii", "nintendo-wii")
            system(SystemID.WII_U, "wiiu", "wii-u", "nintendo-wii-u")
            system(SystemID.SWITCH, "switch", "nintendo-switch", "nx")
            system(SystemID.DREAMCAST, "dc", "dreamcast", "sega-dreamcast")
            system(SystemID.SATURN, "saturn", "sega-saturn", "segasaturn")
            system(SystemID.THREE_DO, "3do", "panasonic-3do", "3do-interactive-multiplayer")
            system(SystemID.COLECOVISION, "colecovision", "coleco")
            system(SystemID.C64, "c64", "commodore64", "commodore-64")
            system(SystemID.MSX, "msx")
            system(SystemID.MSX2, "msx2", "msx2+")
            system(SystemID.APPLE2, "apple2", "apple-ii", "appleii")
            system(SystemID.CDI, "cdi", "philips-cdi", "cd-i")
        }

    fun mapToSystem(vararg slugs: String?): SystemID? =
        slugs.firstNotNullOfOrNull { slug ->
            slug?.let { SLUGS_TO_SYSTEM[it.lowercase(Locale.ROOT)] }
        }
}
