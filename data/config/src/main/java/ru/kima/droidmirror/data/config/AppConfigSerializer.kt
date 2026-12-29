package ru.kima.droidmirror.data.config

import androidx.datastore.core.CorruptionException
import androidx.datastore.core.Serializer
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerializationException
import kotlinx.serialization.protobuf.ProtoBuf
import java.io.InputStream
import java.io.OutputStream

@OptIn(ExperimentalSerializationApi::class)
object AppConfigSerializer : Serializer<AppConfig> {
    private val protoBuf = ProtoBuf {
        encodeDefaults = true
    }

    override val defaultValue: AppConfig = AppConfig()

    override suspend fun readFrom(input: InputStream): AppConfig {
        return try {
            protoBuf.decodeFromByteArray(AppConfig.serializer(), input.readBytes())
        } catch (exception: SerializationException) {
            throw CorruptionException("Unable to deserialize AppConfig", exception)
        } catch (exception: Exception) {
            throw CorruptionException("Invalid AppConfig data", exception)
        }
    }

    override suspend fun writeTo(t: AppConfig, output: OutputStream) {
        output.write(protoBuf.encodeToByteArray(AppConfig.serializer(), t))
        output.flush()
    }
}
