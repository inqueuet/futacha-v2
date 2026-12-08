package com.valoser.futacha.wear

import java.io.File
import kotlinx.serialization.KSerializer
import kotlinx.serialization.descriptors.PolymorphicKind
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.SerialKind
import kotlinx.serialization.descriptors.StructureKind
import kotlinx.serialization.json.JsonElement
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Phase 12, 12-11 (watch app): the names saved data and the phone link are written with. For every class in `quality/identifiers/serializers-wear.txt`
 * the generated serializer is asked for its descriptor, and every field name, class-level @SerialName, enum value
 * and sealed subclass name is written out, as kotlinx.serialization itself sees them (`@Transient` fields are not
 * there). `tools/verify-identifiers.py` compares the output with `quality/identifiers/fields-wear.txt`.
 */
class WearSerialFieldNamesTest {
    @Test
    fun everyRecordedSerializerResolvesAndItsFieldNamesAreWrittenOut() {
        val root = findProjectRoot()
        val classes = File(root, "quality/identifiers/serializers-wear.txt").readLines().filter { it.isNotBlank() }
        val lines = serialFieldLines(classes)
        assertTrue("expected field lines for ${classes.size} classes, got ${lines.size}", lines.size > classes.size)
        System.getProperty("futacha.serialFieldsOut")?.let { path ->
            File(path).apply { parentFile?.mkdirs() }.writeText(lines.joinToString("\n", postfix = "\n"))
        }
    }

    private fun findProjectRoot(): File {
        var current = File(checkNotNull(System.getProperty("user.dir"))).absoluteFile
        while (!File(current, "settings.gradle.kts").isFile) current = current.parentFile ?: error("no project root")
        return current
    }
}

/** Sorted, unique lines: `<serialName>.<field>`, `<class> @SerialName <name>`, `enum <name>.<value>`, `sealed <base> <sub>`. */
internal fun serialFieldLines(classNames: List<String>): List<String> {
    val out = sortedSetOf<String>()
    val seen = mutableSetOf<String>()
    classNames.forEach { name ->
        val descriptor = generatedSerializer(name).descriptor
        // A nested class is `Outer$Inner` in the record and `Outer.Inner` as its default serial name.
        if (descriptor.serialName.removeSuffix("?") != name.replace('$', '.')) out +="$name @SerialName ${descriptor.serialName}"
        walk(descriptor, out, seen)
    }
    return out.toList()
}

private fun generatedSerializer(name: String): KSerializer<*> {
    val type = Class.forName("$name\$\$serializer")
    runCatching { type.getDeclaredField("INSTANCE").apply { isAccessible = true }.get(null) }.getOrNull()
        ?.let { return it as KSerializer<*> }
    // A generic class: its serializer takes one serializer per type parameter. The names do not depend on them.
    val constructor = type.declaredConstructors.first { candidate ->
        candidate.parameterCount > 0 && candidate.parameterTypes.all { KSerializer::class.java.isAssignableFrom(it) }
    }
    constructor.isAccessible = true
    return constructor.newInstance(*Array(constructor.parameterCount) { JsonElement.serializer() }) as KSerializer<*>
}

private fun walk(descriptor: SerialDescriptor, out: MutableSet<String>, seen: MutableSet<String>) {
    val name = descriptor.serialName.removeSuffix("?")
    if (name.startsWith("kotlin.") || name.startsWith("kotlinx.")) {
        // A list, map or nullable wrapper of the library: look through it, record nothing of its own.
        if (descriptor.kind == StructureKind.LIST || descriptor.kind == StructureKind.MAP) {
            (0 until descriptor.elementsCount).forEach { walk(descriptor.getElementDescriptor(it), out, seen) }
        }
        return
    }
    if (!seen.add("$name|${descriptor.kind}")) return
    when (descriptor.kind) {
        SerialKind.ENUM -> (0 until descriptor.elementsCount).forEach { out += "enum $name.${descriptor.getElementName(it)}" }
        StructureKind.CLASS, StructureKind.OBJECT -> (0 until descriptor.elementsCount).forEach { index ->
            out += "$name.${descriptor.getElementName(index)}"
            walk(descriptor.getElementDescriptor(index), out, seen)
        }
        PolymorphicKind.SEALED -> {
            val subclasses = descriptor.getElementDescriptor(1)
            (0 until subclasses.elementsCount).forEach { index ->
                out += "sealed $name ${subclasses.getElementName(index)}"
                walk(subclasses.getElementDescriptor(index), out, seen)
            }
        }
        StructureKind.LIST, StructureKind.MAP -> (0 until descriptor.elementsCount).forEach { walk(descriptor.getElementDescriptor(it), out, seen) }
        else -> Unit
    }
}
