package ru.kima.droidmirror.data.database.di

import android.content.Context
import androidx.room.Room
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import ru.kima.droidmirror.data.database.DroidMirrorDatabase
import ru.kima.droidmirror.data.database.PairedDeviceDao
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object DatabaseModule {
    @Provides
    @Singleton
    fun provideDroidMirrorDatabase(
        @ApplicationContext context: Context,
    ): DroidMirrorDatabase {
        return Room.databaseBuilder(
            context.applicationContext,
            DroidMirrorDatabase::class.java,
            DroidMirrorDatabase.DATABASE_NAME,
        ).build()
    }

    @Provides
    @Singleton
    fun providePairedDeviceDao(database: DroidMirrorDatabase): PairedDeviceDao {
        return database.pairedDeviceDao()
    }
}
