package ru.kima.droidmirror.data.config

import androidx.datastore.core.CorruptionException
import androidx.datastore.core.DataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

class AppConfigTest {
    @Test
    fun `serializer round trips protobuf config`() = runBlocking {
        val config = AppConfig(
            deviceId = "device-123",
            deviceName = "Test Phone",
            hostPort = 9000,
            videoConfig = VideoConfig(
                width = 1920,
                height = 1080,
                fps = 60,
                bitrateKbps = 45_000,
            ),
            themeMode = ThemeMode.DARK,
            dynamicColor = false,
        )

        val output = ByteArrayOutputStream()
        AppConfigSerializer.writeTo(config, output)

        val decoded = AppConfigSerializer.readFrom(
            ByteArrayInputStream(output.toByteArray()),
        )

        assertEquals(config, decoded)
    }

    @Test
    fun `serializer converts malformed bytes into CorruptionException`() = runBlocking {
        var thrown: Throwable? = null
        try {
            AppConfigSerializer.readFrom(
                ByteArrayInputStream(byteArrayOf(0x0A, 0x7F)),
            )
        } catch (cause: Throwable) {
            thrown = cause
        }

        assertTrue(thrown is CorruptionException)
    }

    @Test
    fun `video config supports 1080p at 60 fps`() {
        val config = VideoConfig(
            width = 1920,
            height = 1080,
            fps = 60,
            bitrateKbps = 50_000,
        )

        assertEquals(1920, config.width)
        assertEquals(1080, config.height)
        assertEquals(60, config.fps)
        assertTrue(config in VideoConfig.presets)
    }

    @Test
    fun `repository ensures device id and persists settings updates`() = runBlocking {
        val store = InMemoryDataStore(AppConfig())
        val repository = AppConfigRepository(store)
        val initial = repository.getConfig()
        assertEquals("", initial.deviceId)
        assertTrue(initial.deviceName.isNotBlank())

        val deviceId = repository.ensureDeviceId()
        assertTrue(deviceId.isNotBlank())
        assertEquals(deviceId, repository.ensureDeviceId())

        repository.setDeviceName("  My Phone  ")
        repository.setHostPort(9123)
        repository.setVideoResolution(854, 480)
        repository.setVideoFps(60)
        repository.setVideoBitrate(35_000)
        repository.setThemeMode(ThemeMode.DARK)
        repository.setDynamicColor(false)

        val updated = repository.getConfig()
        assertEquals(deviceId, updated.deviceId)
        assertEquals("My Phone", updated.deviceName)
        assertEquals(9123, updated.hostPort)
        assertEquals(
            VideoConfig(width = 854, height = 480, fps = 60, bitrateKbps = 35_000),
            updated.videoConfig,
        )
        assertEquals(ThemeMode.DARK, updated.themeMode)
        assertFalse(updated.dynamicColor)
        assertNotEquals(initial, updated)
    }

    @Test
    fun `blank device name falls back to default name`() = runBlocking {
        val repository = AppConfigRepository(InMemoryDataStore(AppConfig(deviceName = "Old")))
        repository.setDeviceName("   ")

        assertTrue(repository.getConfig().deviceName.isNotBlank())
    }

    private class InMemoryDataStore(
        initialValue: AppConfig,
    ) : DataStore<AppConfig> {
        private val state = MutableStateFlow(initialValue)

        override val data: Flow<AppConfig> = state

        override suspend fun updateData(transform: suspend (t: AppConfig) -> AppConfig): AppConfig {
            val updated = transform(state.value)
            state.value = updated
            return updated
        }
    }
}
