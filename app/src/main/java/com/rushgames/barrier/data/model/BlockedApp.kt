package com.rushgames.barrier.data.model

import androidx.room.Entity

@Entity(tableName = "blocked_apps", primaryKeys = ["packageName", "blocklistId"])
data class BlockedApp(
    val packageName: String,
    val appName: String,
    val blocklistId: Long,
    val addedAt: Long = System.currentTimeMillis()
)
