package com.valoser.futacha.shared.classic

/**
 * Stored lists of this device whose value, when it does not read whole, is kept aside before it is written over (the
 * drafts and the pasteboard: unsent text and names of this device's files). The values kept aside are this device's
 * like the lists themselves: never written into a settings backup, never taken from one.
 */
internal val CLASSIC_UNREADABLE_ASIDE_SOURCE_KEYS = setOf(
    "compat.futaber.drafts",
    "compat.futaber.pasteboard",
    "compat.ftutter.drafts",
)

/** How many different unreadable values of one list are kept; one more is refused rather than lost. */
internal const val CLASSIC_UNREADABLE_ASIDE_SLOTS = 4

/** The keys [key]'s unreadable values are kept under, the first one first. */
internal fun classicUnreadableAsideKeys(key: String): List<String> =
    listOf("$key.unreadable") + (2..CLASSIC_UNREADABLE_ASIDE_SLOTS).map { "$key.unreadable.$it" }

/** Whether [key] holds a value kept aside (see [CLASSIC_UNREADABLE_ASIDE_SOURCE_KEYS]). */
internal fun isClassicUnreadableAsideKey(key: String): Boolean =
    CLASSIC_UNREADABLE_ASIDE_SOURCE_KEYS.any { source -> key.startsWith("$source.unreadable") }

/** Every slot of a list holds another unreadable value: the change is not saved, so the new one is not lost. */
internal class ClassicUnreadableAsideFullException :
    IllegalStateException("読めない保存値が多すぎるため保存できませんでした")

/**
 * The key to keep [stored] (which does not read whole) under before it is written over, or null when it is kept
 * already. Throws [ClassicUnreadableAsideFullException] when every slot holds another value.
 */
internal suspend fun classicUnreadableAsideSlot(key: String, stored: String, load: suspend (String) -> String?): String? {
    var free: String? = null
    for (slot in classicUnreadableAsideKeys(key)) {
        val kept = load(slot)
        if (kept == stored) return null
        if (kept == null && free == null) free = slot
    }
    return free ?: throw ClassicUnreadableAsideFullException()
}

/** Whether any unreadable value of [key] is kept (while one is, files it may name are not cleaned up). */
internal suspend fun classicHasUnreadableAside(key: String, load: suspend (String) -> String?): Boolean =
    classicUnreadableAsideKeys(key).any { load(it) != null }

/** One value kept aside: the key it is kept under and the value as it was stored. */
internal data class ClassicUnreadableAsideValue(val key: String, val value: String)

/** Every value kept aside, of every list (shown in the settings, so they can be copied out and then let go). */
internal suspend fun classicUnreadableAsideValues(load: suspend (String) -> String?): List<ClassicUnreadableAsideValue> =
    CLASSIC_UNREADABLE_ASIDE_SOURCE_KEYS.flatMap { classicUnreadableAsideKeys(it) }
        .mapNotNull { key -> load(key)?.let { ClassicUnreadableAsideValue(key, it) } }

/** The values as one text to copy: each under the key it was kept under. */
internal fun classicUnreadableAsideText(values: List<ClassicUnreadableAsideValue>): String =
    values.joinToString("\n\n") { "[${it.key}]\n${it.value}" }

/**
 * Lets the kept values go: only those shown, and only when the user asked for it (they are never removed otherwise).
 * A slot that holds another value by now (taken again after it was shown) is left: gives whether every value shown was
 * removed, false telling the caller to show the list again. After this, a list whose slots were all taken can be saved.
 */
internal suspend fun classicForgetUnreadableAside(store: ClassicStore, shown: List<ClassicUnreadableAsideValue>): Boolean {
    val kept = shown.filter { isClassicUnreadableAsideKey(it.key) }.associate { it.key to it.value }
    if (kept.isEmpty()) return true
    return store.removePreferencesIfUnchanged(kept).size == kept.size
}
