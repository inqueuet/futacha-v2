package com.valoser.futacha.architecture

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Every place that puts text where the system shows it outside the app (a notification, a media session's item, a
 * launcher shortcut) is listed with how it keeps a thread's title and board out while the app lock is set: when it is
 * made, and when the lock is set after it was shown (a later setting, or a start with the lock set). The read-aloud
 * controls showed the title although the save's notification and the shortcut hid it; then the watch-word alerts
 * posted before the lock kept their titles, because this table looked only at how a place is made. Then an alert built
 * just before the lock was set was posted just after the lock's pass had looked, and kept its titles: the table looked
 * at the moment it is made and at what is shown, not at the lock set while it is made. A new place fails here until it
 * is listed with all three.
 */
class OutsideTitlesArchitectureTest {
    private val shows = Regex("""MediaMetadata\.Builder\(|\.setContentTitle\(|\.setShortLabel\(|\.setLongLabel\(""")

    /**
     * How a place keeps titles out. [made]: the word its own file holds for that when it makes the text. [shown]: the end
     * of a file's path and the word it holds for what is shown already when the lock is set. [meanwhile]: the same for the
     * lock set while the text is made or posted (after the flag was read): the change handled after the post, in order.
     * Null with [why] when there is nothing to keep out.
     */
    private data class Place(val made: String?, val shown: Pair<String, String>?, val meanwhile: Pair<String, String>?, val why: String)

    private val places = mapOf(
        "service/AndroidThreadSaveForegroundService.kt" to Place(
            "TitlesOutsideTheApp", "service/AndroidThreadSaveForegroundService.kt" to "hidden = TitlesOutsideTheApp.hidden",
            "service/AndroidThreadSaveForegroundService.kt" to "hidden.distinctUntilChanged().collectLatest",
            "the save's progress: posted again when the flag changes, by one collector that ends the post being made first",
        ),
        "audio/ReadAloudPlayer.kt" to Place(
            "TitlesOutsideTheApp", "audio/ReadAloudPlayer.kt" to "TitlesOutsideTheApp.addListener",
            "audio/ReadAloudPlayer.kt" to "TitlesOutsideTheApp.addListener { post { invalidateState() } }",
            "the read-aloud media controls: the item is made again when the flag changes, on the player's own thread",
        ),
        "futacha/ReadAloudContinueShortcuts.kt" to Place(
            "TitlesOutsideTheApp", "futacha/FutachaApplication.kt" to "ReadAloudContinueShortcuts.titlesChanged(",
            "futacha/ReadAloudContinueShortcuts.kt" to "worker.execute",
            "the continue-reading shortcut: set again at each start and each change of the lock, on one worker in order",
        ),
        "futacha/WatchAlertNotifier.kt" to Place(
            "detailsHidden", "futacha/FutachaApplication.kt" to ".hideShownDetails()",
            "futacha/WatchAlertNotifier.kt" to "fun afterPost(",
            "the phone's watch-word alerts: count only; those shown already, or posted after the lock was set, lose their titles",
        ),
        "audio/AndroidSpeechPlaybackService.kt" to Place(null, null, null, "its notification says only ふたちゃ 読み上げ and the state"),
        "live/ReadAloudLiveUpdateNotifier.kt" to Place(
            "setPublicVersion", null, null, "the watch's own reading: the watch's lock screen shows the public version, applied by the system as it shows it",
        ),
        "live/WatchAlertNotifier.kt" to Place(
            "WatchTitlesHiddenUpTo.hidden(", "live/WatchAlertNotifier.kt" to "fun hideShownTitles(",
            "live/WatchAlertNotifier.kt" to "titles(appContext).posted(",
            "the watch's alert: the phone sends none under the app lock, and tells the watch when it is set; the shown " +
                "alerts become count-only, as does one detected before and arriving later, also in a later process (the cutoff on disk)",
        ),
    )

    private fun placeOf(path: String) = places.keys.singleOrNull { path.replace('\\', '/').endsWith("/$it") }

    private fun fileEndingWith(end: String) = ProductionCode.files.single { it.path.replace('\\', '/').endsWith("/$end") }

    @Test fun everyPlaceThatShowsTextOutsideIsListedAndHidesTitles() {
        val found = ProductionCode.files.filter { shows.containsMatchIn(it.text) }
        val unlisted = found.filter { placeOf(it.path) == null }.map { it.path }
        assertEquals("places that show text outside the app, not listed", emptyList<String>(), unlisted)
        assertEquals("listed places that show nothing any more", places.keys, found.mapNotNull { placeOf(it.path) }.toSet())
        val missing = found.mapNotNull { file ->
            val word = places.getValue(placeOf(file.path)!!).made ?: return@mapNotNull null
            file.path.takeUnless { file.text.contains(word) }
        }
        assertEquals("listed places that no longer hide titles when made", emptyList<String>(), missing)
    }

    @Test fun whatIsShownAlreadyLosesItsTitlesWhenTheLockIsSet() {
        val missing = places.mapNotNull { (place, how) ->
            val (end, word) = how.shown ?: return@mapNotNull null
            place.takeUnless { fileEndingWith(end).text.contains(word) }
        }
        assertEquals("places whose shown text keeps its titles after the lock is set", emptyList<String>(), missing)
        // A place that keeps titles out when made must say how it treats what is shown already, or why nothing is needed.
        places.forEach { (place, how) ->
            if (how.made != null && how.shown == null) {
                org.junit.Assert.assertTrue("$place: what is shown already is not handled", how.why.contains("applied by the system"))
            }
        }
    }

    @Test fun theLockSetWhileTheTextIsMadeIsHandledAfterThePost() {
        val missing = places.mapNotNull { (place, how) ->
            if (how.made == null) return@mapNotNull null
            val (end, word) = how.meanwhile ?: return@mapNotNull place.takeUnless { how.why.contains("applied by the system") }
            place.takeUnless { fileEndingWith(end).text.contains(word) }
        }
        assertEquals("places whose text made before the lock may be posted after it with titles", emptyList<String>(), missing)
    }

    /**
     * Every post of a phone watch-word alert is followed by [com.valoser.futacha.WatchAlertNotifier.afterPost]: one post
     * without it was posted after the lock's pass and kept its titles. notifyAlongsideWatchSend needs it as a parameter.
     */
    @Test fun everyPostOfAPhoneWatchAlertIsFollowedByTheLockCheck() {
        val file = fileEndingWith("futacha/WatchAlertNotifier.kt")
        val lines = file.text.lines()
        val posts = lines.indices.filter { i ->
            val line = lines[i]
            (line.contains("notifications.post(") || line.contains(".postAgainWhileShown(")) && !line.trimStart().startsWith("*")
        }
        assertEquals("posts of an alert found", 3, posts.size)
        val unchecked = posts.filter { i -> lines.subList(i, minOf(lines.size, i + 3)).none { it.contains("afterPost(") } }
        assertEquals("posts not followed by afterPost", emptyList<Int>(), unchecked.map { it + 1 })
        org.junit.Assert.assertTrue(file.text.contains("    afterPost: (answer: NotificationPost, posted: N) -> Unit,"))
    }

    /**
     * The watch shows its own alerts, which the phone cannot change: it is told when the lock is set, and again when it
     * comes back in reach (a watch out of reach when the lock was set kept the titles).
     */
    @Test fun theWatchIsToldWhenTheLockIsSetAndWhenItComesBack() {
        val app = fileEndingWith("futacha/FutachaApplication.kt").text
        // Once the network services are built: the lock is often set before they are on a cold start.
        org.junit.Assert.assertTrue(app.contains("awaitWatchSyncManagerOrNull()\n                        ?.tellWatchesTitlesHiddenInBackground {"))
        val listener = fileEndingWith("futacha/PhoneWatchDataLayerListenerService.kt").text
        val start = listener.substringAfter("PhoneWatchCapabilityAction.Start -> {").substringBefore("PhoneWatchCapabilityAction.Stop")
        // Told whenever the app read that the lock is set, and only then (not merely hidden until known).
        val told = start.indexOf(".tellWatchesTitlesHiddenInBackground {")
        val guard = start.lastIndexOf("if (com.valoser.futacha.shared.service.TitlesOutsideTheApp.lockKnownSet) {", told)
        org.junit.Assert.assertTrue("told under the known lock", told > 0 && guard >= 0 && !start.substring(guard, told).contains("}"))
    }

    /**
     * Whether titles are hidden comes from one answer, hidden until known (TitlesOutsideTheApp): no place outside keeps a
     * flag of its own that starts shown. The continue-reading shortcut kept one starting false, so a start whose read of
     * the lock failed showed the title under the lock.
     */
    private val ownFlagStartingShown = Regex("""\bvar\s+\w*(?:[tT]itles?|[dD]etails)Hidden\w*\s*(?::\s*Boolean)?\s*=\s*false\b""")

    @Test fun noPlaceKeepsAFlagOfItsOwnThatStartsShown() {
        val found = ProductionCode.files.filter { ownFlagStartingShown.containsMatchIn(it.text) }.map { it.nameWithExtension }
        assertEquals("own title flags starting shown", emptyList<String>(), found)
        assertEquals(true, ownFlagStartingShown.containsMatchIn("    private var titleHidden = false"))
        assertEquals(false, ownFlagStartingShown.containsMatchIn("    var barsHidden by remember { mutableStateOf(false) }"))
    }

    /**
     * The app lock setting reaches TitlesOutsideTheApp only through its follower, which keeps trying through failed
     * reads: the app collected it once, and a read that failed at the start ended it for good.
     */
    @Test fun onlyTheFollowerTellsTheLockSetting() {
        val found = ProductionCode.files
            .filter { it.text.contains("setLockSet(") && it.nameWithExtension != "TitlesOutsideTheApp.kt" }
            .map { it.nameWithExtension }
        assertEquals("told outside the follower", emptyList<String>(), found)
        assertEquals(1, ProductionCode.files.count { it.text.contains("TitlesOutsideTheApp.followLockSetting(") })
    }
}
