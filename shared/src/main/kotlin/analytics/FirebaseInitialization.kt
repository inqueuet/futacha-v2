package com.valoser.futacha.shared.analytics

import android.content.Context
import android.os.Looper
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.remoteconfig.FirebaseRemoteConfig
import com.google.firebase.remoteconfig.RemoteConfigComponent
import com.valoser.futacha.shared.util.Logger

/**
 * Firebase is started here only, on the main thread, by [FirebaseStart.onMainThread]; everything else takes the app
 * it started ([startedFirebaseApp]) and never starts it.
 *
 * Firebase is not started by its startup ContentProvider (it ran before the first frame). Starting it off the main
 * thread went wrong in every lock order, because Firebase's own locks are taken in different orders by different
 * threads, and Play services' background detector tells Firebase and Remote Config on the main thread when the app
 * comes to the front:
 * - `FirebaseApp.initializeApp(context)` (the one-argument form) holds Firebase's global lock while it starts every
 *   part; starting Remote Config waits for the detector, which the main thread holds while it waits for the global
 *   lock. The app froze.
 * - The form with options takes the global lock only to register the app, but then Remote Config added an instance
 *   while the main thread walked them (Remote Config guards the two with different locks), and the app crashed.
 * - Holding the detector over the start froze again: Firebase's own threads make Remote Config holding a part's lock
 *   and then wait for the detector, while the start held the detector and waited for that part.
 * On the main thread, the start and the detector's calls run one after the other, never at once, and every Remote
 * Config instance the app's parts use is made by the start, so no other thread adds one later.
 */
object FirebaseStart {
    /**
     * Starts Firebase, once; on the main thread only (off it, nothing starts and false is returned). True when Firebase
     * runs. The app calls it after its first frame, so the start does not hold the first frame back.
     */
    fun onMainThread(context: Context): Boolean = ensureFirebaseInitialized(context) != null
}

/** [options] and [made] are for tests; the app reads the options from its resources and makes the instances. */
internal fun ensureFirebaseInitialized(
    context: Context,
    options: () -> FirebaseOptions? = { FirebaseOptions.fromResource(context.applicationContext) },
    made: (FirebaseApp) -> Unit = ::makeRemoteConfigInstances
): FirebaseApp? {
    if (Looper.myLooper() != Looper.getMainLooper()) {
        Logger.w("FirebaseStart", "Firebase is started on the main thread only; not started")
        return null
    }
    val appContext = context.applicationContext
    return runCatching {
        val app = startedFirebaseApp(appContext)
            ?: options()?.let { found -> FirebaseApp.initializeApp(appContext, found, FirebaseApp.DEFAULT_APP_NAME) }
        app?.also(made)
    }.getOrNull()
}

/** The Firebase app [FirebaseStart] started, or null; this never starts Firebase. */
internal fun startedFirebaseApp(context: Context): FirebaseApp? = runCatching {
    FirebaseApp.getApps(context.applicationContext).firstOrNull { it.name == FirebaseApp.DEFAULT_APP_NAME }
}.getOrNull()

/** The Remote Config namespaces of the app's Firebase parts: Crashlytics' rollouts and Performance's settings. */
internal const val FIREPERF_REMOTE_CONFIG_NAMESPACE = "fireperf"
internal val FIREBASE_REMOTE_CONFIG_NAMESPACES = listOf("firebase", FIREPERF_REMOTE_CONFIG_NAMESPACE)

internal fun makeRemoteConfigInstances(app: FirebaseApp) {
    // The default namespace (Crashlytics' rollouts) through the public way in.
    val _ = FirebaseRemoteConfig.getInstance(app) // made now, so no Firebase thread adds it later; not used here
    // Performance's own namespace has no public way in: the component's get is marked for tests, and it is how
    // Performance makes the instance itself. It is made here for the reason above (the start's lock order).
    @Suppress("VisibleForTests")
    val _ = app.get(RemoteConfigComponent::class.java).get(FIREPERF_REMOTE_CONFIG_NAMESPACE)
}
