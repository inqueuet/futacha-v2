package com.valoser.futacha.shared.ui.ftutter

import com.valoser.futacha.shared.util.WorkQueue
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/**
 * このモードの設定の書き込み口（監査M2）。保存は頼まれた順に1つずつ行い、[edit]はその時に**保存されている値**へ変更を当てる。
 *
 * 画面が持つ設定（`preferences`）は保存の後から遅れて届くので、それを元に「1件消す・1件足す・1足す」を作ると、続けて押した時に
 * 1回目の変更が2回目の古い値で上書きされて戻る（ふたばー風の`editPreference`と同じ直し方）。[edit]の変換が null を返したら書かない。
 */
internal class FtutterPreferenceWriter(
    /** Where each write runs: it ends even when the screen or the mode that asked for it goes. */
    private val lastingWork: com.valoser.futacha.shared.ui.LastingWork,
    private val load: suspend (String) -> String?,
    @com.valoser.futacha.shared.util.OutlivesTheScreen private val store: suspend (String, String) -> Unit,
    /**
     * Where the writes take their turn: one queue, no lock held while the store writes (it held a Mutex over every
     * write). Shared by every writer of this mode's settings, so a writer of a screen made again still writes after
     * the one before it.
     */
    private val queue: WorkQueue = ftutterPreferenceWrites,
    private val onFailure: (key: String, error: Throwable) -> Unit,
) {
    /**
     * Writes [value] in its turn; [onAnswer] hears whether it was written, on the caller's dispatcher, unless the caller's
     * scope ended meanwhile (the write itself still runs to its end). A write that failed is told through onFailure too.
     */
    fun save(key: String, value: String, onAnswer: (FtutterStoredWrite) -> Unit = {}) {
        run(key, onAnswer) { store(key, value); FtutterStoredWrite.Written }
    }

    /**
     * As [save], applying [transform] to the value stored at that moment ([FtutterStoredWrite.Unchanged] for null).
     * [transform] stays last, so a trailing lambda is never taken for [onAnswer].
     */
    fun edit(key: String, onAnswer: (FtutterStoredWrite) -> Unit = {}, transform: com.valoser.futacha.shared.classic.StoredEdit) {
        run(key, onAnswer) { apply(key, transform) }
    }

    /**
     * As [edit], in its turn with the other writes, and answers once the value is written or not. The write itself runs
     * to its end however the caller ends (the caller waits for it, holding no thread). [transform] returning null writes
     * nothing ([FtutterStoredWrite.Unchanged]); a store that throws, or a queue that is full, is
     * [FtutterStoredWrite.Failed] (told through onFailure too).
     */
    suspend fun editNow(key: String, transform: com.valoser.futacha.shared.classic.StoredEdit): FtutterStoredWrite =
        // On lasting work, taking its place in the queue at once (undispatched); the caller waits for it, not cancellable.
        withContext(NonCancellable) {
            lastingWork.async(start = CoroutineStart.UNDISPATCHED) {
                queue.run(WorkQueue.CallerCancel.WaitsForItsWork) { commit { apply(key, transform) } }
                    .getOrElse { error -> onFailure(key, error); FtutterStoredWrite.Failed }
            }.await()
        }

    /**
     * Several changes at once (an `.ftt` import), in their turn with the other writes: each applied to the value stored
     * at that moment and written together by [storeAll]. Returns once written; a failure is thrown to the caller (re-audit
     * L28: the import wrote beside this queue and could undo a read count written meanwhile).
     */
    suspend fun editAllNow(edits: Map<String, com.valoser.futacha.shared.classic.StoredEdit>, @com.valoser.futacha.shared.util.OutlivesTheScreen storeAll: suspend (Map<String, String>) -> Unit) {
        // As [editNow]: on lasting work, in the queue at once, the caller waiting for it.
        withContext(NonCancellable) {
            lastingWork.async(start = CoroutineStart.UNDISPATCHED) {
                queue.run(WorkQueue.CallerCancel.WaitsForItsWork) {
                    commit {
                        val asides = LinkedHashMap<String, String>()
                        val values = edits.mapNotNull { (key, transform) ->
                            val stored = load(key)
                            transform(stored)?.let { rewrite ->
                                unreadableAsideSlot(key, stored, rewrite)?.let { slot -> asides[slot] = stored!! }
                                key to rewrite.value
                            }
                        }.toMap()
                        // Written in the same go, so the value read whole or not is never lost between the two.
                        if (values.isNotEmpty()) storeAll(asides + values)
                    }
                }
            }.await().getOrThrow() // thrown here, on the caller: the lasting work itself never fails
        }
    }

    /** Applies [transform] to the value stored now and writes it: run on the queue only. */
    @com.valoser.futacha.shared.util.OutlivesTheScreen
    private suspend fun apply(key: String, transform: com.valoser.futacha.shared.classic.StoredEdit): FtutterStoredWrite {
        val stored = load(key)
        val rewrite = transform(stored) ?: return FtutterStoredWrite.Unchanged
        // A stored list that did not read whole, as its own read says, is kept aside before it is written over: what did
        // read goes on, the rest can be recovered. Each different such value has its own slot; with every slot taken the
        // change is refused (and told through onFailure).
        unreadableAsideSlot(key, stored, rewrite)?.let { slot -> store(slot, stored!!) }
        store(key, rewrite.value)
        return FtutterStoredWrite.Written
    }

    // 頼まれた書き込みは、画面やモードが閉じても最後まで行う（再監査M5：モードを切り替えると、離れる時の既読数の保存が
    // 同じ破棄で取り消される[scope]の中で始まり、書かれなかった）。すぐに列に入れ、取り消されない形で書く。
    // 書けたかどうかは[onAnswer]で答える（「追加しました」は書けた時だけ。以前は失敗がログに出るだけだった）。
    private fun run(key: String, onAnswer: (FtutterStoredWrite) -> Unit, @com.valoser.futacha.shared.util.OutlivesTheScreen block: suspend () -> FtutterStoredWrite) {
        lastingWork.launch(start = CoroutineStart.UNDISPATCHED) {
            val answer = withContext(NonCancellable) {
                queue.run(WorkQueue.CallerCancel.WaitsForItsWork) { commit { block() } }
                    .getOrElse { error -> onFailure(key, error); FtutterStoredWrite.Failed }
            }
            onAnswer(answer)
        }
    }

    /** Where [stored] is kept before [rewrite] writes over it, or null when it read whole or is kept already. */
    private suspend fun unreadableAsideSlot(key: String, stored: String?, rewrite: com.valoser.futacha.shared.classic.StoredRewrite): String? =
        if (stored == null || !rewrite.keepsOldAside) null
        else com.valoser.futacha.shared.classic.classicUnreadableAsideSlot(key, stored, load)
}

/** The writes of this mode's settings waiting and running together; one more is refused and told as a failure. */
private const val FTUTTER_PREFERENCE_WRITES_MAX = 512

/** The one queue of this mode's settings writes (as long as the app). */
internal val ftutterPreferenceWrites = WorkQueue("ftutter-preferences", FTUTTER_PREFERENCE_WRITES_MAX)
