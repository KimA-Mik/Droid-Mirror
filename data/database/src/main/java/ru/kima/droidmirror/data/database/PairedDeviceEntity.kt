package ru.kima.droidmirror.data.database

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "paired_devices")
data class PairedDeviceEntity(
    @PrimaryKey
    val deviceId: String,
    val deviceName: String,
    val pairedToken: String,
    val lastHostAddress: String? = null,
    val lastHostPort: Int? = null,
    val lastConnectedAtEpochMs: Long = 0L,
)
