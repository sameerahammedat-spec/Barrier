package com.rushgames.barrier.data.model

import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * Durable deletion marker. Kept after local deletion so another signed-in device
 * cannot resurrect a blocklist from an older cloud snapshot.
 */
@Entity(tableName = "blocklist_tombstones")
data class BlocklistTombstone(
    @PrimaryKey val syncId: String,
    val deletedAt: Long = System.currentTimeMillis()
)
