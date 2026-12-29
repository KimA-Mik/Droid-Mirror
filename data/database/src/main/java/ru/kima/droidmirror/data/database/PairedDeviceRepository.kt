package ru.kima.droidmirror.data.database

import kotlinx.coroutines.flow.Flow
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class PairedDeviceRepository @Inject constructor(
    private val dao: PairedDeviceDao,
) {
    fun observeAll(): Flow<List<PairedDeviceEntity>> = dao.observeAll()

    suspend fun getByDeviceId(deviceId: String): PairedDeviceEntity? =
        dao.getByDeviceId(deviceId)

    suspend fun upsert(device: PairedDeviceEntity) {
        require(device.deviceId.isNotBlank()) { "deviceId must not be blank" }
        dao.upsert(device)
    }

    suspend fun delete(device: PairedDeviceEntity) {
        dao.delete(device)
    }

    suspend fun delete(deviceId: String) {
        dao.deleteByDeviceId(deviceId)
    }

    suspend fun deleteAll() {
        dao.deleteAll()
    }
}
