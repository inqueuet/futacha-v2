package com.valoser.futacha.shared.text

/*
 * The character classes the app's regular expressions use, spelled out. The shorthand (`\s`, `\w`) means ASCII on the JVM
 * the unit tests run on and Unicode on the device, so it is not used; and the Unicode properties written `\p{Is…}`, which
 * mean the same on both, cannot be read by Android 8 and 9 at all: the pattern throws, and the app ended at its start there.
 * What is written here is read by every Android the app runs on (checked on Android 8, 9 and later) and by the JVM.
 *
 * REGEX_SPACE and REGEX_WORD go inside brackets: `[${REGEX_SPACE}]`, `[^${REGEX_SPACE}"]`.
 */

/** Unicode White_Space, what the device's `\s` matches. */
const val REGEX_SPACE = "\\t\\n\\x0B\\f\\r\\x20\\x85\\xA0\\u1680\\u2000-\\u200A\\u2028\\u2029\\u202F\\u205F\\u3000"

/** What the device's `\w` matches: letters and marks, numbers of letters, digits, connectors, the joiners, circled letters. */
const val REGEX_WORD =
    "\\p{L}\\p{Nl}\\p{M}\\p{Nd}\\p{Pc}\\u200C\\u200D\\u24B6-\\u24E9\\x{1F130}-\\x{1F149}\\x{1F150}-\\x{1F169}\\x{1F170}-\\x{1F189}"

/** Any character, line breaks included, whatever the options. */
const val REGEX_ANY = "[\\x{0}-\\x{10FFFF}]"
