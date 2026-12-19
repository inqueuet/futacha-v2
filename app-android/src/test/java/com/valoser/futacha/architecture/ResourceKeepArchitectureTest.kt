package com.valoser.futacha.architecture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * A resource read only by name survives resource shrinking only when a keep file under res/raw names it. A tools:keep in
 * a values file was not read: the 15.0 release builds of both apps had no android_wear_capabilities, so neither found the
 * other over the Data Layer, while every debug build (not shrunk) had it.
 *
 * - tools:keep, tools:discard and tools:shrinkMode appear only in res/raw files.
 * - Every use by name is kept by its app's res/raw keep file: the capability array Play services reads, each
 *   android.resource:// address, and each name given to getIdentifier as a literal.
 *
 * verifyReleaseKeptResources then checks the release APK and AAB have each kept resource.
 */
class ResourceKeepArchitectureTest {
    private fun file(path: String) = listOf(File(path), File("../$path")).first { it.exists() }
    private val root by lazy { file("CLAUDE.md").absoluteFile.parentFile }
    private val modules by lazy { ProductionCode.modules.map { File(root, it) } }

    private val keepAttribute = Regex("""\btools:(keep|discard|shrinkMode)\s*=""")

    private fun resourceXml(module: File): List<File> = File(module, "src").walk()
        .filter { it.extension == "xml" && it.path.contains("${File.separator}res${File.separator}") && "/build/" !in it.path }
        .toList()

    private fun keepAttributesOutsideRaw(files: List<Pair<String, String>>): List<String> = files
        .filter { (path, _) -> !path.contains("/res/raw/") }
        .filter { (_, text) -> keepAttribute.containsMatchIn(text.replace(Regex("""<!--.*?-->""", RegexOption.DOT_MATCHES_ALL), "")) }
        .map { it.first }

    @Test fun keepAttributesAreOnlyInRawFiles() {
        val files = modules.flatMap { module -> resourceXml(module).map { it.relativeTo(root).invariantSeparatorsPath to it.readText() } }
        assertTrue("read no resource files", files.size > 20)
        assertEquals("tools:keep outside res/raw is not read", emptyList<String>(), keepAttributesOutsideRaw(files))
    }

    /** The `type/name` pairs a module's res/raw keep files keep. */
    private fun keptBy(module: File): Set<String> = File(module, "src").walk()
        .filter { it.extension == "xml" && it.parentFile.name == "raw" }
        .flatMap { Regex("""tools:keep\s*=\s*"([^"]*)"""").findAll(it.readText()).map { m -> m.groupValues[1] } }
        .flatMap { it.split(',') }.map { it.trim().removePrefix("@") }.toSet()

    private val resourceAddress = Regex("""android\.resource://[\w.]+/(\w+)/(\w+)""")
    private val identifierCall = Regex("""getIdentifier\s*\(([^()]*(\([^()]*\))*[^()]*)\)""", RegexOption.DOT_MATCHES_ALL)
    private val literal = Regex(""""(\w+)"""")

    /** The resources the code reads by name: android.resource:// addresses, and getIdentifier's literal names. */
    private fun usesByName(code: String): Set<String> {
        val addresses = resourceAddress.findAll(code).map { "${it.groupValues[1]}/${it.groupValues[2]}" }
        val identifiers = identifierCall.findAll(code).flatMap { call ->
            val words = literal.findAll(call.groupValues[1]).map { it.groupValues[1] }.toList()
            val type = words.lastOrNull { it in RESOURCE_TYPES } ?: return@flatMap emptySequence()
            words.filter { it != type }.map { "$type/$it" }.asSequence()
        }
        return (addresses + identifiers).toSet()
    }

    @Test fun everyUseByNameIsKeptByItsApp() {
        val app = File(root, "app-android")
        val wear = File(root, "app-wear")
        // shared and ai-ort are libraries merged into the phone app; the wearable core into both apps.
        val phoneCode = ProductionCode.files.filter { !it.path.contains("/app-wear/") }.joinToString("\n") { it.text }
        val watchCode = ProductionCode.files.filter { it.path.contains("/app-wear/") || it.path.contains("/core-wearable/") }
            .joinToString("\n") { it.text }
        val phoneNeeds = usesByName(phoneCode) + capabilityArrayOf(app)
        val watchNeeds = usesByName(watchCode) + capabilityArrayOf(wear)
        assertTrue("found no use by name in the phone app", phoneNeeds.size >= 4)
        assertEquals("phone resources read by name and not kept", emptySet<String>(), phoneNeeds - keptBy(app))
        assertEquals("watch resources read by name and not kept", emptySet<String>(), watchNeeds - keptBy(wear))
    }

    /** Play services reads the Data Layer capabilities by name. */
    private fun capabilityArrayOf(module: File): Set<String> =
        if (resourceXml(module).any { "name=\"android_wear_capabilities\"" in it.readText() }) setOf("array/android_wear_capabilities")
        else emptySet()

    @Test fun theRulesFindTheEarlierCode() {
        val earlierWearXml = """<resources xmlns:tools="http://schemas.android.com/tools" tools:keep="@array/android_wear_capabilities">"""
        assertEquals(listOf("app-wear/src/main/res/values/wear.xml"),
            keepAttributesOutsideRaw(listOf("app-wear/src/main/res/values/wear.xml" to earlierWearXml,
                "app-android/src/main/res/raw/keep.xml" to """<resources tools:keep="@drawable/x" />""")))
        val earlierCode = """
            add("android.resource://com.valoser.futacha/drawable/compat_fixture_catalog_thumb")
            resources.getIdentifier(
                when (variant) { AppIconVariant.Current -> "ic_launcher_current"; else -> "ic_launcher_classic" },
                "mipmap",
                context.packageName
            )
        """
        assertEquals(setOf("drawable/compat_fixture_catalog_thumb", "mipmap/ic_launcher_current", "mipmap/ic_launcher_classic"),
            usesByName(earlierCode))
        // The earlier phone keep file kept the thumbnail only: the capability array was missing from it.
        val earlierKept = setOf("drawable/compat_fixture_catalog_thumb")
        assertTrue("array/android_wear_capabilities" in setOf("array/android_wear_capabilities") - earlierKept)
    }

    private companion object {
        val RESOURCE_TYPES = setOf("drawable", "mipmap", "string", "array", "raw", "xml", "layout", "color", "dimen", "font", "id")
    }
}
