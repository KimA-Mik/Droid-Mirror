package ru.kima.droidmirror.data.database

import androidx.room.Database
import androidx.room.RoomDatabase

@Database(
    entities = [PairedDeviceEntity::class],
    version = 1,
    exportSchema = true,
)
abstract class DroidMirrorDatabase : RoomDatabase() {
    abstract fun pairedDeviceDao(): PairedDeviceDao

    companion object {
        const val DATABASE_NAME = "droid_mirror.db"
    }
}
