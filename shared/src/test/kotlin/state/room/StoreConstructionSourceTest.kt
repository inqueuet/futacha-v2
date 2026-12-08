package com.valoser.futacha.shared.state.room

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * 12-S0 (design 8-4): the three stores are constructed only in StoreFactory. The sites that still construct one
 * directly are listed with their counts (2026-12-04, before part 2 moves them). A new site fails; a site moved to
 * the factory must also leave this list, so the list only shrinks.
 */
class StoreConstructionSourceTest {
    private val notYetMoved = mapOf(
        // 12-S1: the compatibility store goes through StoreFactory (design part 2, 2-3). 12-S2: every SavedThreadRepository
        // too (4-1). Left: createAppStateStore itself, which the factory's appStateStore calls (the app-state store is
        // made there, as the assertion below on the factory counts it).
        "shared/src/main/kotlin/state/AppStateStore.kt" to 1,
    )
    private val factory = "shared/src/main/kotlin/state/room/StoreFactory.kt"

    @Test fun storesAreConstructedOnlyInTheFactoryOrAtTheListedSites() {
        val root = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "settings.gradle.kts").exists() }
        val call = Regex("""(^|[^A-Za-z0-9_])(SavedThreadRepository|AndroidCompatibilityStore|AppStateStore)\(""")
        val declaration = Regex("""\bclass (SavedThreadRepository|AndroidCompatibilityStore|AppStateStore)\b""")
        val testSourceSet = Regex("""(?i)^(test|androidTest|.*Test.*|.*Fixtures)$""")
        val found = root.listFiles().orEmpty()
            .filter { it.isDirectory && File(it, "src").isDirectory && !it.name.startsWith(".") }
            .flatMap { module -> File(module, "src").listFiles().orEmpty().filter { it.isDirectory && !testSourceSet.matches(it.name) } }
            .flatMap { dir -> dir.walkTopDown().filter { it.isFile && it.extension in setOf("kt", "java") }.toList() }
            .associate { file ->
                file.relativeTo(root).path to file.readLines().filterNot { declaration.containsMatchIn(it) }.sumOf { call.findAll(it).count() }
            }
            .filterValues { it > 0 }
        // SavedThreadRepository and AndroidCompatibilityStore; the app-state store through createAppStateStore.
        assertEquals(2, found[factory], "the factory constructs each store once")
        assertEquals(notYetMoved, found - factory, "store construction outside StoreFactory changed; new sites must use the factory")
    }
}
