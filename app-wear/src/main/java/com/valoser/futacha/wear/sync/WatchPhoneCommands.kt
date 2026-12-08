package com.valoser.futacha.wear.sync

import com.valoser.futacha.shared.watch.WatchThreadSummary

/** Why a request did not leave the watch (audit 07: a command over the size limit was dropped without a word). */
enum class WatchCommandNotSent { NotConnected, TooLarge }

/** Runs on the main thread when the request was not sent. */
typealias OnWatchCommandNotSent = (WatchCommandNotSent) -> Unit

/** What the watch screens ask of the phone; a fake stands in for it in tests. */
interface WatchPhoneCommands {
    fun requestSnapshot(onNotSent: OnWatchCommandNotSent = {})
    fun requestRefresh(onNotSent: OnWatchCommandNotSent = {})
    fun openBoardOnPhone(boardId: String, boardUrl: String, onNotSent: OnWatchCommandNotSent = {})
    fun openThreadOnPhone(boardId: String, boardUrl: String, threadId: String, onNotSent: OnWatchCommandNotSent = {})
    fun startReadAloudOnPhone(thread: WatchThreadSummary, onNotSent: OnWatchCommandNotSent = {})
    fun pauseReadAloudOnPhone(thread: WatchThreadSummary, onNotSent: OnWatchCommandNotSent = {})
    fun stopReadAloudOnPhone(thread: WatchThreadSummary, onNotSent: OnWatchCommandNotSent = {})
    fun nextReadAloudOnPhone(thread: WatchThreadSummary, onNotSent: OnWatchCommandNotSent = {})
    fun previousReadAloudOnPhone(thread: WatchThreadSummary, onNotSent: OnWatchCommandNotSent = {})
}
