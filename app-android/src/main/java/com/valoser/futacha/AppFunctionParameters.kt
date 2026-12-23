package com.valoser.futacha

import com.valoser.futacha.shared.util.cutTextMarked

/** What an App Function request's parameters came to, before the command's own check. */
internal sealed interface AppFunctionParameters {
    data class Read(val parameters: Map<String, String>) : AppFunctionParameters
    data class Refused(val reason: String) : AppFunctionParameters
}

/**
 * Every parameter of a request as the caller gave it, whole, or the request refused when a parameter holds more than
 * one value. The request is already in memory, so nothing is cut before it is checked: a value cut to 12,001 characters
 * first lost a trailing emoji and passed the length check, and a value after 12,001 spaces became empty (an id then read
 * as none, and a new one made). Taking the first of several values dropped the rest, so two command ids never reached
 * the check that refuses two. [valuesOf] gives a property's values that are not blank.
 */
internal fun appFunctionParametersOf(names: List<String>, valuesOf: (String) -> List<String>): AppFunctionParameters {
    val read = LinkedHashMap<String, String>()
    for (key in names.sorted()) {
        val values = valuesOf(key)
        if (values.size > 1) return AppFunctionParameters.Refused("The parameter ${key.cutTextMarked(64)} holds more than one value")
        values.singleOrNull()?.let { read[key] = it }
    }
    return AppFunctionParameters.Read(read)
}
