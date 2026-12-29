package ru.kima.droidmirror.data.database

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Query
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
interface PairedDeviceDao {
    @Query(
        "SELECT * FROM paired_devices " +
                "ORDER BY lastConnectedAtEpochMs DESC, deviceName COLLATE NOCASE ASC",
    )
    fun observeAll(): Flow<List<PairedDeviceEntity>>

    @Query("SELECT * FROM paired_devices WHERE deviceId = :deviceId LIMIT 1")
    suspend fun getByDeviceId(deviceId: String): PairedDeviceEntity?

    @Upsert
    suspend fun upsert(device: PairedDeviceEntity)

    @Delete
    suspend fun delete(device: PairedDeviceEntity)

    @Query("DELETE FROM paired_devices WHERE deviceId = :deviceId")
    suspend fun deleteByDeviceId(deviceId: String)

    @Query("DELETE FROM paired_devices")
    suspend fun deleteAll()
}
