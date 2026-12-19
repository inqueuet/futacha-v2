package com.valoser.futacha.di

import android.content.Context
import com.valoser.futacha.shared.state.classicstore.AndroidCompatibilityStore
import com.valoser.futacha.compat.AndroidExperienceProfileStore
import com.valoser.futacha.compat.AndroidLauncherAliasManager
import com.valoser.futacha.compat.AndroidModeSwitchCoordinator
import com.valoser.futacha.shared.network.PersistentCookieStorage
import com.valoser.futacha.shared.repository.CookieRepository
import com.valoser.futacha.shared.repository.SavedThreadRepository
import com.valoser.futacha.shared.util.AUTO_SAVE_DIRECTORY
import com.valoser.futacha.shared.state.AppStateStore
import com.valoser.futacha.shared.state.room.StoreFactory
import com.valoser.futacha.shared.util.FileSystem
import com.valoser.futacha.shared.util.createFileSystem
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Qualifier
import javax.inject.Singleton

/** The auto-save [SavedThreadRepository] (under [AUTO_SAVE_DIRECTORY]). */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class AutoSaved

/**
 * The storage objects FutachaApplication built by hand (Phase 10, 10-5 step 3). Each
 * provider is the line it replaced; FutachaApplication still decides when they are made
 * by taking them as dagger.Lazy.
 */
@Module
@InstallIn(SingletonComponent::class)
object StorageModule {
    @Provides
    @Singleton
    fun fileSystem(@ApplicationContext context: Context): FileSystem = createFileSystem(context)

    @Provides
    @Singleton
    fun appStateStore(
        @ApplicationContext context: Context,
        fileSystem: FileSystem,
        // 12-S6 (design §4): the one compatibility store, lazily (the AppState store is made first at the start).
        compatibilityStore: dagger.Lazy<AndroidCompatibilityStore>,
    ): AppStateStore = StoreFactory.appStateStore(context, fileSystem) { compatibilityStore.get() }

    @Provides
    @Singleton
    fun compatibilityStore(
        @ApplicationContext context: Context,
        fileSystem: FileSystem
    ): AndroidCompatibilityStore = StoreFactory.compatibilityStore(context, fileSystem)

    @Provides
    @Singleton
    fun experienceProfileStore(@ApplicationContext context: Context): AndroidExperienceProfileStore =
        AndroidExperienceProfileStore(context)

    @Provides
    @Singleton
    fun modeSwitchCoordinator(
        @ApplicationContext context: Context,
        profileStore: AndroidExperienceProfileStore
    ): AndroidModeSwitchCoordinator = AndroidModeSwitchCoordinator(
        profileStore = profileStore,
        aliasReconciler = AndroidLauncherAliasManager(context)
    )

    @Provides
    @Singleton
    fun cookieStorage(fileSystem: FileSystem): PersistentCookieStorage = PersistentCookieStorage(fileSystem)

    @Provides
    @Singleton
    fun cookieRepository(cookieStorage: PersistentCookieStorage): CookieRepository = CookieRepository(cookieStorage, com.valoser.futacha.shared.ui.web.androidWebViewCookies())

    @Provides
    @Singleton
    @AutoSaved
    fun autoSavedThreadRepository(fileSystem: FileSystem): SavedThreadRepository =
        StoreFactory.savedThreadRepository(fileSystem, baseDirectory = AUTO_SAVE_DIRECTORY)
}
