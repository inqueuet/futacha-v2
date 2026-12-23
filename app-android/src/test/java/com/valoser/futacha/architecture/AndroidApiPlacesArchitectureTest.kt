package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Android APIs whose misuse leaks, loses data or blocks the UI are used in one part each (CLAUDE.md, safety across
 * components): the part keeps the safety every caller needs, and a use anywhere else fails here. Each row names the API
 * and the files allowed to use it.
 */
class AndroidApiPlacesArchitectureTest {
    /** [use] counts only in files that also match [inFilesUsing] (null: in every file). */
    private data class Place(val api: String, val use: Regex, val allowed: Set<String>, val why: String, val inFilesUsing: Regex?)

    private val places = listOf(
        Place(
            "CookieManager",
            Regex("""\bandroid\.webkit\.CookieManager\b|\bCookieManager\.getInstance\("""),
            setOf("WebViewCookieBridge.kt"),
            "cookies cross into and out of a WebView only through the transfer that keeps their attributes",
            null,
        ),
        Place(
            "cookie jar clear",
            Regex("""\.(clearAll|removeCookie)\s*\("""),
            setOf("CookieRepository.kt", "PersistentCookieStorage.kt"),
            "the jar is cleared only through CookieRepository, which clears the WebView's own store first",
            Regex("""\bPersistentCookieStorage\b"""),
        ),
        Place(
            "logcat",
            Regex("""\bimport android\.util\.Log\b|\bandroid\.util\.Log\.|\bprintln\s*\(|\bprintStackTrace\s*\(|\bSystem\.(out|err)\b"""),
            // The benchmark build's two receivers print their measurement where the harness reads it (tag and line,
            // tools/dev/ai-split.sh, the smoke journeys); only the shell can send to them (DUMP).
            setOf("Logger.kt", "WearLog.kt", "BenchmarkDetectionReceiver.kt", "BenchmarkWatchAlertReceiver.kt"),
            "the phone logs through Logger (it cuts quoted input and URLs), the watch through WearLog (no throwable at all)",
            null,
        ),
        Place(
            "WebView",
            // Also written with its package (`android.webkit.WebView(`) or as a constructor reference (`::WebView`).
            Regex("""(?<![A-Za-z0-9_.])(?:android\.webkit\.)?WebView\s*\(|::WebView\b"""),
            setOf("FutachaWebViews.kt"),
            "every WebView is made by FutachaWebViews, so every page stops while the app lock is up",
            null,
        ),
        Place(
            "WebView.destroy",
            Regex("""\.destroy\(\)"""),
            setOf("FutachaWebViews.kt"),
            "a WebView is destroyed only by FutachaWebViews.destroy, which takes it off the list first",
            Regex("""\bWebView\b"""),
        ),
        Place(
            "window insets listener",
            Regex("""\bsetOnApplyWindowInsetsListener\b"""),
            setOf("FutachaWebViews.kt"),
            "a view is kept clear of the system bars by the frame of FutachaWebViews.insideSystemBars: a WebView of Android 8 ignores its own padding",
            null,
        ),
        Place(
            "FutachaWebViews.hold",
            Regex("""\bhold\s*\(\s*\)"""),
            setOf("FutachaWebViews.kt"),
            "the pages run under the lock only inside withPagesRunning or keepPagesRunningWhileResumed, which give the hold back",
            Regex("""\bFutachaWebViews\b"""),
        ),
        Place(
            "NotificationManager post",
            // A post (any .notify), or a removal through a manager (manager.cancel, NotificationManagerCompat.from(c).cancel).
            Regex("""\.notify\s*\(|(?i:manager)\w*(\([^()]*\))?\s*\.\s*cancel(All)?\s*\("""),
            setOf("AppNotifications.kt"),
            "a notification is posted and removed only through AppNotifications, which answers whether the system took it " +
                "and posts again only one still shown by the current run",
            Regex("""\bNotificationManager(Compat)?\b"""),
        ),
        Place(
            "free space",
            Regex("""\.usableSpace\b|\bStatFs\s*\(|\bgetAllocatableBytes\s*\(|\ballocateBytes\s*\("""),
            setOf("DiskSpace.kt", "DevicePerformance.kt", "ImageLoaderProvider.kt"),
            "a decision to write asks DiskSpace, which lets the system clear its cache for the write (the database move " +
                "and the voice download read the plain free space and waited on a phone full of clearable cache); the " +
                "device profile's measure and the cache size shown in the settings only read it",
            null,
        ),
        Place(
            "watch preferences",
            Regex("""\bgetSharedPreferences\s*\("""),
            setOf("WatchPreferences.kt"),
            "the watch opens a preferences file only through WatchPreferences, which never does it on the main thread " +
                "(the complication read the clock file there)",
            Regex("""^package com\.valoser\.futacha\.wear\b""", RegexOption.MULTILINE),
        ),
        Place(
            "package queries",
            Regex(
                """\b(getPackageInfo|getInstallSourceInfo|getInstallerPackageName|queryIntentActivities|queryIntentServices|""" +
                    """resolveActivity|resolveService|getApplicationInfo|getLaunchIntentForPackage|getInstalledPackages|""" +
                    """getInstalledApplications|loadLabel|loadIcon|getApplicationLabel|getApplicationIcon|getActivityInfo|""" +
                    """getServiceInfo|getComponentEnabledSetting|getPackagesForUid)\s*\("""
            ),
            setOf(
                "VersionChecker.kt", "FileManagerPickerDialog.kt", "FileManagerPicker.kt", "OnDeviceAiService.kt",
                "WatchDataLayerAvailability.kt", "ImagePickerButton.kt", "ToshiakiExternalWatcher.kt", "AimogeAuth.kt",
                "LauncherAliases.kt",
            ),
            "the system is asked about packages (a binder call) only off the main thread: the update check on the IO " +
                "threads, the file managers and their icons on Default, the AI worker service and the watch sync on their IO " +
                "scopes, the picker's apps and its remembered app, the patrol app's presence and the browsers for the " +
                "あいもげ approval on the IO threads, the launcher entries on the icon thread, the mode switch's IO work and the " +
                "benchmark receiver's thread; this app's own version is BuildConfig.VERSION_NAME and it opens itself with " +
                "appOpenIntent (the start, the screens, the read-aloud notification and the picker's 「毎回選ぶ」 asked " +
                "PackageManager on the main thread)",
            null,
        ),
        Place(
            "startForeground",
            Regex("""\bstartForeground\s*\("""),
            setOf("AndroidThreadSaveForegroundService.kt", "AndroidSpeechPlaybackService.kt"),
            "the two foreground services post their first notification themselves (a Service call) and handle its refusal",
            null,
        ),
    )

    /** Exception text put into a watch log message: its message, cause or stack, or the failure itself in a template. */
    private val exceptionText = Regex(
        """\.(message|localizedMessage|cause|stackTrace|stackTraceToString)\b|\$\{?(e|error|failure|throwable|t|cause|exception|it)\b(?!::)"""
    )

    private fun wearMessageFindings(name: String, text: String): List<String> =
        text.lines().withIndex()
            .filterNot { (_, line) -> line.trimStart().let { it.startsWith("//") || it.startsWith("*") || it.startsWith("/*") } }
            .filter { (_, line) -> Regex("""\bWearLog\.(w|i|d)\s*\(""").containsMatchIn(line) && exceptionText.containsMatchIn(line) }
            .map { (index, _) -> "$name:${index + 1}" }

    /** A watch message names what happened; what a failure says goes nowhere (WearLog.failure logs its kind only). */
    @Test fun noWatchMessageCarriesAFailuresText() {
        val found = ProductionCode.files.flatMap { wearMessageFindings(it.nameWithExtension, it.text) }
        assertEquals("watch log messages with a failure's text", emptyList<String>(), found)
    }

    @Test fun theWatchMessageRuleFindsAFailuresText() {
        val earlier = """
            fun f() = runCatching { decode() }.onFailure { WearLog.w(TAG, "Failed to decode: ${'$'}{it.message}") }
            fun g(error: Throwable) = WearLog.w(TAG, "Failed: ${'$'}error")
            fun h(error: Throwable) = WearLog.w(TAG, "Failed (${'$'}{error::class.simpleName})")
        """.trimIndent()
        assertEquals(listOf("Earlier.kt:1", "Earlier.kt:2"), wearMessageFindings("Earlier.kt", earlier))
    }

    @Test fun everyApiIsUsedOnlyInItsPart() {
        val found = ProductionCode.files.flatMap { file -> findings(file.nameWithExtension, file.text) }.toSortedSet()
        assertEquals("uses outside their part (move them into it): ${places.associate { it.api to it.why }}", "", found.joinToString("\n"))
    }

    /**
     * `CookieManager.flush()` blocks the calling thread on the disk, and its callers are on the UI thread: the WebView
     * writes its cookies out by itself. No file that uses the CookieManager calls a `flush()`.
     */
    @Test fun noCookieManagerFlush() {
        val found = ProductionCode.files.filter { cookieFlushes(it.text) }.map { it.nameWithExtension }
        assertEquals("CookieManager files that flush", emptyList<String>(), found)
    }

    private fun cookieFlushes(text: String): Boolean {
        val code = blankCommentsAndStrings(text)
        return places.first { it.api == "CookieManager" }.use.containsMatchIn(code) && Regex("""\.flush\(\)""").containsMatchIn(code)
    }

    @Test fun theFlushRuleFindsTheEarlierBridge() {
        val earlier = """
            import android.webkit.CookieManager
            fun put(url: String, value: String, whenSet: () -> Unit) {
                val manager = CookieManager.getInstance()
                manager.setCookie(url, value) { manager.flush(); whenSet() }
            }
        """.trimIndent()
        assertTrue(cookieFlushes(earlier))
    }

    /**
     * A receiver registered at run time is never exported: the system's own broadcasts (the audio becoming noisy, the
     * screen) reach one that is not, and no other app may send to it. The read-aloud's was exported.
     */
    @Test fun noReceiverIsExported() {
        val found = ProductionCode.files.filter { exported.containsMatchIn(blankCommentsAndStrings(it.text)) }.map { it.nameWithExtension }
        assertEquals(emptyList<String>(), found)
        assertTrue(exported.containsMatchIn("registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)"))
        assertTrue(!exported.containsMatchIn("registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)"))
    }

    private val exported = Regex("""\bRECEIVER_EXPORTED\b""")

    @Test fun everyPartIsThere() {
        val names = ProductionCode.files.map { it.nameWithExtension }.toSet()
        places.forEach { place ->
            assertTrue("${place.api}: its part ${place.allowed} is missing", place.allowed.all(names::contains))
            assertTrue(
                "${place.api}: its part does not use it, so the rule looks at nothing",
                ProductionCode.files.any { it.nameWithExtension in place.allowed && place.use.containsMatchIn(blankCommentsAndStrings(it.text)) },
            )
        }
    }

    @Test fun theRuleFindsTheEarlierCode() {
        val earlier = """
            package com.valoser.futacha.shared.ui.toshiaki
            import android.webkit.CookieManager
            fun f(view: WebView) {
                val cookieManager = CookieManager.getInstance().apply { setAcceptCookie(true) }
            }
        """.trimIndent()
        assertEquals(setOf("ToshiakiReverseImageSearchWebView.kt: CookieManager"), findings("ToshiakiReverseImageSearchWebView.kt", earlier).toSet())
        val earlierStart = """
            override fun onCreate() {
                val versionName = runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrNull().orEmpty()
            }
        """.trimIndent()
        assertEquals(setOf("FutachaApplication.kt: package queries"), findings("FutachaApplication.kt", earlierStart).toSet())
        val earlierNotification = """
            val launch = packageManager.getLaunchIntentForPackage(packageName)?.let { PendingIntent.getActivity(this, 0, it, 0) }
            val candidates = context.packageManager.queryIntentActivities(getContentIntent, 0)
        """.trimIndent()
        assertEquals(setOf("AndroidSpeechPlaybackService.kt: package queries"), findings("AndroidSpeechPlaybackService.kt", earlierNotification).toSet())
        val earlierWatch = """
            import android.util.Log
            fun f() = runCatching { decode() }.onFailure { Log.w(TAG, "Failed to decode watch alert", it) }
        """.trimIndent()
        assertEquals(setOf("WatchDataLayerListenerService.kt: logcat"), findings("WatchDataLayerListenerService.kt", earlierWatch).toSet())
        val earlierView = """
            val view = WebView(context)
            fun f(context: Context) = ToshiakiReverseImageSearchWebView(initialUrl = null)
            val client = object : WebViewClient() {}
            var held by remember { mutableStateOf<WebView?>(null) }
        """.trimIndent()
        assertEquals(setOf("AndroidPostingBrowser.kt: WebView"), findings("AndroidPostingBrowser.kt", earlierView).toSet())
        // Written with its package, the call went unseen (a deliberate defect survived); a reference makes one too.
        for (qualified in listOf("run { val view = android.webkit.WebView(context); view }", "val make: (Context) -> WebView = ::WebView")) {
            assertEquals(qualified, setOf("AndroidPostingBrowser.kt: WebView"), findings("AndroidPostingBrowser.kt", qualified).toSet())
        }
        val earlierDestroy = """
            fun evaluate(view: WebView) {
                try { run(view) } finally { view.stopLoading(); view.destroy() }
            }
        """.trimIndent()
        assertEquals(setOf("AndroidPostingBrowser.kt: WebView.destroy"), findings("AndroidPostingBrowser.kt", earlierDestroy).toSet())
        val earlierInsets = """
            ViewCompat.setOnApplyWindowInsetsListener(webView) { view, insets -> view.setPadding(0, 1, 0, 0); insets }
        """.trimIndent()
        assertEquals(setOf("SavedHtmlViewerActivity.kt: window insets listener"), findings("SavedHtmlViewerActivity.kt", earlierInsets).toSet())
        val earlierHold = """
            val running = FutachaWebViews.hold()
            val view = FutachaWebViews.create(context)
            try { run(view) } finally { FutachaWebViews.destroy(view); running?.release() }
        """.trimIndent()
        assertEquals(setOf("AndroidPostingBrowser.kt: FutachaWebViews.hold"), findings("AndroidPostingBrowser.kt", earlierHold).toSet())
        val earlierNotify = """
            import android.app.NotificationManager
            fun post(manager: NotificationManager, n: Notification) = runCatching { manager.notify(ID, n) }.isSuccess
            fun remove(context: Context) = NotificationManagerCompat.from(context).cancel(NOTIFICATION_ID)
        """.trimIndent()
        assertEquals(setOf("WatchAlertNotifier.kt: NotificationManager post"), findings("WatchAlertNotifier.kt", earlierNotify).toSet())
        val notANotification = """
            import android.app.NotificationManager
            fun f(job: Job, scope: CoroutineScope) { job.cancel(); scope.cancel(); tasks.notifyAll() }
        """.trimIndent()
        assertEquals(emptySet<String>(), findings("AndroidThreadSaveForegroundService.kt", notANotification).toSet())
        val throughThePart = """
            import android.app.NotificationManager
            fun f(context: Context, id: String) { AppNotifications.of(context).cancel(ID); Registry.cancel(id) }
        """.trimIndent()
        assertEquals(emptySet<String>(), findings("ReadAloudLiveUpdateNotifier.kt", throughThePart).toSet())
        assertEquals(setOf("Other.kt: startForeground"), findings("Other.kt", "fun f(s: Service) = s.startForeground(1, n)").toSet())
        val processDestroy = "fun stop(process: Process) = process.destroy()"
        assertEquals(emptySet<String>(), findings("Logger.kt", processDestroy).toSet())
    }

    private fun findings(name: String, text: String): List<String> {
        val code = blankCommentsAndStrings(text)
        return places.filter { place ->
            name !in place.allowed && place.use.containsMatchIn(code) && (place.inFilesUsing?.containsMatchIn(code) ?: true)
        }.map { "$name: ${it.api}" }
    }
}
