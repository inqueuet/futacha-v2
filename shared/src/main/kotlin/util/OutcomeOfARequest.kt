package com.valoser.futacha.shared.util

/**
 * The answer of what a person asked for (an erase, a send, a post, a change of the lock): whether it happened, failed or
 * is not known. It is told or acted on, never thrown away: the Lint check DroppedOutcomeOfARequest fails a `val _ =` of
 * it (also through runCatching, a lambda or `getOrNull()`) and a statement that leaves it unread, wherever the call is
 * (an alias, an extension, another module). A clean-up of the app's own leftovers is not one of these: it uses the plain
 * calls (FileSystem.delete and the like), whose answers may be given up with the reason written beside them.
 * OutcomeOfARequestArchitectureTest keeps the list of such operations whole.
 */
@Target(AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.BINARY)
annotation class OutcomeOfARequest
