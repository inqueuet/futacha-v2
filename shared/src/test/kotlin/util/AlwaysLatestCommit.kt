package com.valoser.futacha.shared.util

/** A commit that is always the newest, for a test that calls a change's steps without other changes of its data. */
object AlwaysLatestCommit : ChangeCommit {
    override suspend fun <T> ifLatest(block: suspend () -> T): T = block()
}
