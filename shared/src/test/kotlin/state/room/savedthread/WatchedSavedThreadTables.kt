package com.valoser.futacha.shared.state.room.savedthread

import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Proxy

/** Told of every call a sweep can disturb; [call] makes it (or fails, or dies, instead of or after making it). */
internal interface WatchedCalls {
    fun <T> call(name: String, make: () -> T): T
}

/**
 * [real] with every call of it told to [calls], so a sweep of a repository's faults reaches the steps an index on the
 * tables takes: the start of a transaction, each statement, the moment before its commit, and the moment after it (the
 * rows are written and the answer is not back yet). What a call throws goes on as SQLite's own failure would: inside
 * the transaction it rolls back, as a process killed there does.
 */
internal class WatchedSavedThreadTables(
    private val real: SavedThreadTablesAccess,
    private val calls: WatchedCalls,
) : SavedThreadTablesAccess by real {
    override val dao: SavedThreadDao = Proxy.newProxyInstance(
        SavedThreadDao::class.java.classLoader, arrayOf(SavedThreadDao::class.java)
    ) { _, method, args ->
        calls.call("$TABLES ${method.name}") {
            try {
                method.invoke(real.dao, *args.orEmpty())
            } catch (thrown: InvocationTargetException) {
                throw thrown.targetException
            }
        }
    } as SavedThreadDao

    override fun <T> inTransaction(block: () -> T): T {
        calls.call("$TABLES begin") {}
        val value = real.inTransaction { block().also { calls.call(COMMIT) {} } }
        calls.call(COMMITTED) {}
        return value
    }

    companion object {
        const val TABLES = "saved_thread"
        const val COMMIT = "$TABLES commit"
        const val COMMITTED = "$TABLES committed"
    }
}
