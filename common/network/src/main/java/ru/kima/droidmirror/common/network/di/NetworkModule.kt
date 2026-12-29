package ru.kima.droidmirror.common.network.di

import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import ru.kima.droidmirror.common.protocol.ControlCodec
import ru.kima.droidmirror.common.protocol.ProtocolCodec
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object NetworkModule {
    @Provides
    @Singleton
    fun provideProtocolCodec(): ProtocolCodec = ProtocolCodec()

    @Provides
    @Singleton
    fun provideControlCodec(): ControlCodec = ControlCodec()
}
