package com.valoser.futacha

/** What a request's commandId is when it arrives. */
internal enum class AppFunctionCommandIdState { New, Pending, Accepted }

/**
 * The commandIds of AppFunction requests. An id is pending while its request waits (up to 5 s) for the activity, and
 * becomes accepted only once the command was queued. A retry of a pending id is told to try again instead of being
 * answered "already accepted": the first request can still fail and run nothing (audit 77).
 */
internal class AppFunctionCommandIds(private val maxAccepted: Int) {
    private val lock = Any()
    private val pending = HashSet<String>()
    private val accepted = LinkedHashSet<String>()

    /** Returns the id's state; a [AppFunctionCommandIdState.New] id is pending from now on. */
    fun begin(commandId: String): AppFunctionCommandIdState = synchronized(lock) {
        when {
            commandId in accepted -> AppFunctionCommandIdState.Accepted
            !pending.add(commandId) -> AppFunctionCommandIdState.Pending
            else -> AppFunctionCommandIdState.New
        }
    }

    /** The command was queued: a later request with the same id is a duplicate. */
    fun accept(commandId: String) = synchronized(lock) {
        pending.remove(commandId)
        accepted.add(commandId)
        while (accepted.size > maxAccepted) {
            val oldest = accepted.firstOrNull() ?: break
            accepted.remove(oldest)
        }
    }

    /** The request failed: the id can be sent again. */
    fun forget(commandId: String) = synchronized(lock) {
        pending.remove(commandId)
        accepted.remove(commandId)
    }
}

/**
 * The key a request's commandId is remembered under: the calling package, the action and the id (audit 78). Neither a
 * package name nor an action id can hold a NUL, so different triples never make the same key.
 */
internal fun appFunctionCommandIdKey(callingPackage: String, actionId: String, commandId: String): String =
    "$callingPackage\u0000$actionId\u0000$commandId"
