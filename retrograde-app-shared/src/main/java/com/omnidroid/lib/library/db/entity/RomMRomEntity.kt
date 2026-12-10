package com.omnidroid.lib.library.db.entity

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * A rom of the connected RomM server, mirroring the subset of fields used for remote library
 * entries and for metadata lookups of locally scanned roms. The table stays empty when the
 * RomM library sync is not used.
 */
@Entity(
    tableName = "romm_roms",
    indices = [
        Index("fsName"),
        Index("fsNameNoExt"),
        Index("crcHash"),
        Index("systemId"),
    ],
)
data class RomMRomEntity(
    @PrimaryKey val romId: Int,
    val systemId: String,
    val fsName: String,
    val fsNameNoExt: String,
    val name: String? = null,
    val coverUrl: String? = null,
    val crcHash: String? = null,
)
