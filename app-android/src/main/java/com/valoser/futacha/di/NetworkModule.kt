package com.valoser.futacha.di

import com.valoser.futacha.shared.ai.sharedOpenAiHttp
import com.valoser.futacha.shared.download.sharedAssetDownloadHttp
import com.valoser.futacha.shared.network.aimoge.AimogeSharedClient
import com.valoser.futacha.shared.network.http.FutachaHttp
import com.valoser.futacha.shared.network.http.createRootOkHttpClient
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import okhttp3.OkHttpClient
import javax.inject.Qualifier
import javax.inject.Singleton

/** The あいもげ use of the app's port (no cookies, no redirects, the app's User-Agent). */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class AimogeHttp

/** The OpenAI use of the app's port. */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class OpenAiHttp

/** The asset and model download use of the app's port. */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class AssetHttp

/**
 * The app's one root [OkHttpClient] (Phase 10 design 0-1 / 10-4). Each use is a `newBuilder()` of it (the Futaba
 * and image clients in [NetworkServices]), so they share its connection pool. Take it as dagger.Lazy and call
 * get() off the main thread. The Futaba and image ports are [NetworkServices.futabaHttp] and
 * [NetworkServices.imageHttp] (they share the cookie store and pool with the Ktor clients); the other uses are the
 * qualified [FutachaHttp]s below (10-7 step 1). Take them as dagger.Lazy too.
 */
@Module
@InstallIn(SingletonComponent::class)
object NetworkModule {
    @Provides
    @Singleton
    fun rootOkHttpClient(): OkHttpClient = createRootOkHttpClient()

    @Provides
    @Singleton
    @AimogeHttp
    fun aimogeHttp(): FutachaHttp = AimogeSharedClient.http()

    @Provides
    @Singleton
    @OpenAiHttp
    fun openAiHttp(): FutachaHttp = sharedOpenAiHttp()

    @Provides
    @Singleton
    @AssetHttp
    fun assetHttp(): FutachaHttp = sharedAssetDownloadHttp()
}
