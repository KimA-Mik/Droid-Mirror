package ru.kima.droidmirror.data.database

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PairedDeviceRepositoryTest {
    @Test
    fun `repository upserts observes and deletes paired devices`() = runBlocking {
        val dao = FakePairedDeviceDao()
        val repository = PairedDeviceRepository(dao)
        val first = PairedDeviceEntity(
            deviceId = "device-1",
            deviceName = "Phone",
            pairedToken = "token-1",
        )
        val second = PairedDeviceEntity(
            deviceId = "device-2",
            deviceName = "Tablet",
            pairedToken = "token-2",
        )

        repository.upsert(first)
        repository.upsert(second)
        assertEquals(setOf(first, second), repository.observeAll().first().toSet())
        assertEquals(first, repository.getByDeviceId("device-1"))

        val updatedFirst = first.copy(deviceName = "Updated Phone", pairedToken = "token-3")
        repository.upsert(updatedFirst)
        assertEquals(2, repository.observeAll().first().size)
        assertEquals(updatedFirst, repository.getByDeviceId("device-1"))

        repository.delete("device-1")
        assertNull(repository.getByDeviceId("device-1"))
        assertEquals(listOf(second), repository.observeAll().first())

        repository.delete(second)
        assertEquals(emptyList<PairedDeviceEntity>(), repository.observeAll().first())
    }

    private class FakePairedDeviceDao : PairedDeviceDao {
        private val state = MutableStateFlow<List<PairedDeviceEntity>>(emptyList())

        override fun observeAll(): Flow<List<PairedDeviceEntity>> = state

        override suspend fun getByDeviceId(deviceId: String): PairedDeviceEntity? =
            state.value.firstOrNull { it.deviceId == deviceId }

        override suspend fun upsert(device: PairedDeviceEntity) {
            state.value = state.value.filterNot { it.deviceId == device.deviceId } + device
        }

        override suspend fun delete(device: PairedDeviceEntity) {
            state.value = state.value.filterNot { it.deviceId == device.deviceId }
        }

        override suspend fun deleteByDeviceId(deviceId: String) {
            state.value = state.value.filterNot { it.deviceId == deviceId }
        }

        override suspend fun deleteAll() {
            state.value = emptyList()
        }
    }
}
