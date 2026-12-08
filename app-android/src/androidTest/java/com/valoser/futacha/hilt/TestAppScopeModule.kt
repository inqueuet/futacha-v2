package com.valoser.futacha.hilt

import com.valoser.futacha.di.AppScopeModule
import com.valoser.futacha.di.ApplicationScope
import dagger.Module
import dagger.Provides
import dagger.hilt.components.SingletonComponent
import dagger.hilt.testing.TestInstallIn
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/**
 * The @TestInstallIn example (H-5): Hilt tests get an application scope they can see fail.
 * Errors are not swallowed by the app's logging handler, so a failing launch in the scope
 * reaches the test through [TestAppScopeModule.failures].
 */
@Module
@TestInstallIn(components = [SingletonComponent::class], replaces = [AppScopeModule::class])
object TestAppScopeModule {
    val failures = java.util.concurrent.CopyOnWriteArrayList<Throwable>()

    @Provides
    @Singleton
    @ApplicationScope
    fun applicationScope(): CoroutineScope =
        CoroutineScope(
            SupervisorJob() + Dispatchers.IO +
                kotlinx.coroutines.CoroutineExceptionHandler { _, error -> failures += error }
        )
}
