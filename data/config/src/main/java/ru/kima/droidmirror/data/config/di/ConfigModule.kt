package ru.kima.droidmirror.data.config.di

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.DataStoreFactory
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import ru.kima.droidmirror.data.config.AppConfig
import ru.kima.droidmirror.data.config.AppConfigSerializer
import java.io.File
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object ConfigModule {
    private const val DATASTORE_DIRECTORY = "datastore"
    private const val CONFIG_FILE_NAME = "droid_mirror_config.pb"

    @Provides
    @Singleton
    fun provideAppConfigDataStore(
        @ApplicationContext context: Context,
    ): DataStore<AppConfig> {
        val directory = File(context.filesDir, DATASTORE_DIRECTORY).apply {
            if (!exists()) mkdirs()
        }
        val file = File(directory, CONFIG_FILE_NAME)

        return DataStoreFactory.create(
            serializer = AppConfigSerializer,
            corruptionHandler = ReplaceFileCorruptionHandler { AppConfig() },
            produceFile = { file },
        )
    }
}
