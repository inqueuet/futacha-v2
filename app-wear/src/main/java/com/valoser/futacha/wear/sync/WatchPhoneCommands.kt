package com.valoser.futacha.wear.sync

import com.valoser.futacha.shared.watch.WatchListKind
import com.valoser.futacha.shared.watch.WatchThreadSummary

/** Why a request did not leave the watch (audit 07: a command over the size limit was dropped without a word). */
/**
 * Why a request was not confirmed sent: no phone took it ([NotConnected]), it was too large ([TooLarge]), or a phone was
 * handed it and gave no answer in time ([Unconfirmed]: it may still arrive).
 */
enum class WatchCommandNotSent { NotConnected, TooLarge, Unconfirmed }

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

    /**
     * Asks the phone to remove [key] from its [kind] list; returns the command's id, under which the phone answers in a
     * later snapshot ([com.valoser.futacha.shared.watch.WatchList.removeAnswers]). Sent only for an item of a list a
     * phone sent: a phone that sends none cannot read it.
     */
    fun removeFromWatchList(kind: WatchListKind, key: String, foundAtMillis: Long, onNotSent: OnWatchCommandNotSent = {}): String
}
