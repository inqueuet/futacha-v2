package com.valoser.futacha.architecture

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/**
 * Every class of the app that the Baseline Profile names is still in the code. A class renamed or removed leaves its
 * lines in the profile, which then compiles ahead of time nothing for the code that replaced it (and the profile no
 * longer says what starts the app). Classes the build makes (Hilt's factories, Room's `_Impl`, Compose's singletons, R)
 * have no source and are not checked.
 */
class BaselineProfileArchitectureTest {
    private val profiles = listOf("startup-prof.txt", "baseline-prof.txt")
        .map { File("src/main/generated/baselineProfiles/$it") }

    private val classInProfile = Regex("""L(com/valoser/futacha/[\w/]+?)/(\w+?)(?:\$[\w$]*)?;""")
    private val madeByTheBuild = Regex("""^(Hilt_.*|.*_(\w+Factory|Impl|MembersInjector|HiltModules.*|GeneratedInjector)|.*Factory|ComposableSingletons|R|BuildConfig|Dagger.*)$""")

    /** Each package (as a path) with the classes its sources declare, file facades (`NameKt`, `Name_platformKt`) included. */
    private fun declared(): Set<Pair<String, String>> = ProductionCode.files.flatMap { file ->
        val text = file.text
        val pkg = Regex("""^package ([\w.]+)""", RegexOption.MULTILINE).find(text)?.groupValues?.get(1)?.replace('.', '/') ?: return@flatMap emptyList()
        val facade = file.nameWithExtension.removeSuffix(".kt").replace('.', '_') + "Kt"
        val types = Regex("""(?:class|object|interface)\s+([A-Z]\w*)""").findAll(text).map { it.groupValues[1] }
        (types + facade).map { pkg to it }.toList()
    }.toSet()

    private fun missing(profileLines: Sequence<String>, declared: Set<Pair<String, String>>): Set<String> = profileLines
        .flatMap { classInProfile.findAll(it) }
        .map { it.groupValues[1] to it.groupValues[2] }
        .filterNot { (_, name) -> madeByTheBuild.matches(name) }
        .filterNot { it in declared }
        .map { (pkg, name) -> "$pkg/$name" }
        .toSortedSet()

    @Test fun everyClassTheProfileNamesIsInTheCode() {
        val declared = declared()
        for (profile in profiles) {
            assertEquals(profile.name, emptySet<String>(), missing(profile.useLines { it.toList() }.asSequence(), declared))
        }
    }

    @Test fun theRuleFindsAClassThatIsGone() {
        val lines = sequenceOf(
            "Lcom/valoser/futacha/shared/state/GoneSupportKt;",
            "SPLcom/valoser/futacha/shared/state/GoneSupportKt\$run\$1;-><init>()V",
            "Lcom/valoser/futacha/di/StorageModule_FileSystemFactory;",
            "Lcom/valoser/futacha/shared/ui/ComposableSingletons\$AppKt;",
            "Lcom/valoser/futacha/shared/state/Kept;",
        )
        assertEquals(setOf("com/valoser/futacha/shared/state/GoneSupportKt"), missing(lines, setOf("com/valoser/futacha/shared/state" to "Kept")))
    }
}
