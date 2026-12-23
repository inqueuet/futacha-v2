package com.valoser.futacha.shared.network

internal class PersistentCookieTransactionCoordinator<K, V>(
    @Suppress("UNUSED_PARAMETER") private val logTag: String
) {
    private data class Transaction<K, V>(
        val id: Long,
        val baseSnapshot: MutableMap<K, V>,
        val stagedSnapshot: MutableMap<K, V>,
        /** Per key, the number of the last change this transaction received from a server ([received]). */
        val received: MutableMap<K, Long> = HashMap(),
    )

    private val transactions = linkedMapOf<Long, Transaction<K, V>>()
    private var transactionSequence = 0L

    /** Numbers every change received from a server, in the order received (inside a transaction or not). */
    private var receipts = 0L

    /**
     * Per key, the number of the last received change that reached the jar, kept while a transaction is open (one begun
     * later can only receive later numbers, so with none open there is nothing to compare).
     */
    private val jarReceived = HashMap<K, Long>()

    /**
     * Records that a server's change of [key] was received now: into the open transaction [transactionId], or straight
     * into the jar. At a commit, the change received last wins, not the one committed last: a long request's older
     * Set-Cookie no longer replaces a value a shorter request received after it and committed first.
     */
    fun received(transactionId: Long?, key: K) {
        receipts += 1
        val open = transactions[transactionId]
        if (open != null) open.received[key] = receipts
        else if (transactions.isNotEmpty()) jarReceived[key] = receipts
    }

    fun begin(currentSnapshot: Map<K, V>): Long {
        transactionSequence += 1
        transactions[transactionSequence] = Transaction(
            id = transactionSequence,
            baseSnapshot = HashMap(currentSnapshot),
            stagedSnapshot = HashMap(currentSnapshot)
        )
        return transactionSequence
    }

    fun mutableSnapshotFor(transactionId: Long?): MutableMap<K, V>? {
        return transactions[transactionId]?.stagedSnapshot
    }

    fun snapshotFor(transactionId: Long?): Map<K, V>? {
        return mutableSnapshotFor(transactionId)
    }

    fun shouldPersistImmediately(coroutineTransactionId: Long?): Boolean {
        return coroutineTransactionId == null || coroutineTransactionId !in transactions
    }

    /**
     * Applies the transaction's changes. [applyChanges] is told, for each key the transaction received a change of from a
     * server, how that change stands against what the jar received meanwhile ([ReceivedOrder]); a key not in it is
     * [ReceivedOrder.NotReceived]. A received change counts even when it left the transaction's copy as it began (a
     * deletion of a cookie the copy did not hold, the same value again): the jar may hold another since. [applyChanges]
     * answers whether it changed the jar; with nothing staged and the jar unchanged, the file is not written again.
     */
    fun <S> commit(
        transactionId: Long?,
        applyChanges: (baseSnapshot: Map<K, V>, stagedSnapshot: Map<K, V>, received: Map<K, ReceivedOrder>) -> Boolean,
        createSnapshot: () -> S
    ): S? {
        val activeTransaction = transactions[transactionId] ?: return null
        if (activeTransaction.baseSnapshot == activeTransaction.stagedSnapshot && activeTransaction.received.isEmpty()) {
            // Nothing staged: committing would only rewrite the unchanged file.
            end(transactionId)
            return null
        }
        val received = activeTransaction.received.mapValues { (key, mine) ->
            if ((jarReceived[key] ?: Long.MIN_VALUE) > mine) ReceivedOrder.Earlier else ReceivedOrder.Latest
        }
        val changed = applyChanges(activeTransaction.baseSnapshot, activeTransaction.stagedSnapshot, received)
        activeTransaction.received.forEach { (key, number) ->
            if (received[key] == ReceivedOrder.Latest) jarReceived[key] = number
        }
        if (!changed && activeTransaction.baseSnapshot == activeTransaction.stagedSnapshot) {
            // Only the same values received again: the jar and its file are as they were.
            end(transactionId)
            return null
        }
        val savePayload = createSnapshot()
        end(transactionId)
        return savePayload
    }

    private fun end(transactionId: Long?) {
        transactions.remove(transactionId)
        if (transactions.isEmpty()) jarReceived.clear()
    }

    /**
     * A reset (the person clears or deletes cookies): every open transaction forgets the [matches] keys, both what it
     * began with and what it staged, so its commit cannot bring back a cookie set before the reset. What a server sends
     * after the reset is staged and committed as usual, as it is outside a transaction.
     */
    fun erase(matches: (K) -> Boolean) {
        transactions.values.forEach { transaction ->
            transaction.baseSnapshot.keys.removeAll(matches)
            transaction.stagedSnapshot.keys.removeAll(matches)
            transaction.received.keys.removeAll(matches)
        }
        jarReceived.keys.removeAll(matches)
    }

    fun rollback(transactionId: Long?) {
        end(transactionId)
    }
}

/** How a transaction's change of a key stands against the changes of it the jar received while the transaction ran. */
internal enum class ReceivedOrder {
    /** Not a change received from a server (an expiry purge of its copy, a WebView's value): decided as before. */
    NotReceived,
    /** The jar holds a change received after this one: it stays. */
    Earlier,
    /** Received after every change the jar holds: it is applied, whatever the jar holds now. */
    Latest,
}
