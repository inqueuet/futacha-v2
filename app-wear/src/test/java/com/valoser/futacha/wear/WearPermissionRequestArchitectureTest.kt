package com.valoser.futacha.wear

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The watch asks for a permission in one place only, and only from the button beside the reason: never at start and
 * never before the person knows what it is for.
 */
class WearPermissionRequestArchitectureTest {
    private val main = listOf("src/main/java", "app-wear/src/main/java").map(::File).first { it.isDirectory }
    private val requests = Regex("""requestPermissions\(|RequestPermission\(\)|RequestMultiplePermissions\(\)|\.launch\(Manifest\.permission""")

    @Test fun aPermissionIsAskedOnlyByTheNotificationAskPart() {
        val found = main.walkTopDown().filter { it.isFile && it.extension == "kt" }
            .filter { requests.containsMatchIn(it.readText()) }
            .map { it.name }.toSortedSet()
        assertEquals(sortedSetOf("NotificationPermission.kt"), found)
    }

    @Test fun theRequestRunsOnlyFromTheAskAction() {
        val part = main.walkTopDown().first { it.name == "NotificationPermission.kt" }.readText()
        val launches = Regex("""launcher\.launch\(""").findAll(part).toList()
        assertEquals(1, launches.size)
        assertTrue(part.contains("ask = { launcher.launch(Manifest.permission.POST_NOTIFICATIONS) }"))
        // The answer is stored after it came, inside the result callback, not before the request.
        assertTrue(part.indexOf("NotificationAskStore.save(") > part.indexOf("rememberLauncherForActivityResult("))
    }
}
