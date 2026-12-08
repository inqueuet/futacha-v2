package com.valoser.futacha.wear.di

import android.content.Context
import com.google.android.gms.wearable.DataClient
import com.google.android.gms.wearable.Wearable
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import com.valoser.futacha.wear.sync.PhoneCommandClient
import com.valoser.futacha.wear.sync.WatchPhoneCommands

/**
 * The watch's Hilt module (H-4). [WearViewModel][com.valoser.futacha.wear.WearViewModel] gets its phone commands
 * from here (Phase 11, audit D03), so a test can hand it another [WatchPhoneCommands].
 */
@Module
@InstallIn(SingletonComponent::class)
object WearModule {
    @Provides
    fun phoneCommands(@ApplicationContext context: Context): WatchPhoneCommands = PhoneCommandClient(context)

    @Provides
    fun dataClient(@ApplicationContext context: Context): DataClient = Wearable.getDataClient(context)
}
