@file:OptIn(ExperimentalSerializationApi::class)

package com.valoser.futacha.shared.model

import com.valoser.futacha.shared.site.isAimogeNewsBoard
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.Serializable
import kotlinx.serialization.ExperimentalSerializationApi

/**
 * 保存済みスレッド情報
 */
@Serializable
data class SavedThread(
    val threadId: String,
    val boardId: String,
    val boardName: String,
    val title: String,
    val storageId: String? = null,      // 保存ディレクトリ名（board/thread衝突回避）
    val thumbnailPath: String?,        // OPのサムネイル（相対パス）
    val savedAt: Long,                 // 保存日時（Epoch millis）
    val postCount: Int,                // 投稿数
    val imageCount: Int,               // 画像数
    val videoCount: Int,               // 動画数
    val totalSize: Long,               // 合計ファイルサイズ（bytes）
    val status: SaveStatus,            // 保存状態
    val incompleteMediaCount: Int = 0, // 取得失敗または上限で省略したメディア数
    val isHtmlMissing: Boolean = false, // HTMLを指定した保存で取得／書込に失敗した
    /**
     * 履歴の自動保存で、欠けたメディアの続きの保存が進まなくなった時刻（Epoch millis、0は未判定）。
     * 索引に残るのでWorker／BGTaskの新しいプロセスでも同じ世代を繰り返し保存しない。
     */
    val autoSaveContinuationStalledAtMillis: Long = 0L,
    /**
     * R-2b: bytes of the pictures and videos (`src/`, `videos/`) in [totalSize], the part the auto-save size limit may
     * remove alone. Null in rows written before it (the whole save is the only thing that can be removed).
     */
    val mediaSize: Long? = null,
    /** R-2b: the size limit removed the pictures and videos of this thread in the history; the text is kept. */
    val mediaEvicted: Boolean = false
)

/**
 * 保存状態
 */
@Serializable
enum class SaveStatus {
    DOWNLOADING,    // ダウンロード中
    COMPLETED,      // 完了
    FAILED,         // 失敗
    PARTIAL         // 一部失敗（HTMLと一部メディアのみ）
}

/**
 * 保存済みスレッドのメタデータ（metadata.json）
 */
@Serializable
data class SavedThreadMetadata(
    val threadId: String,
    val boardId: String,
    val boardName: String,
    val boardUrl: String,
    val title: String,
    val storageId: String? = null,
    val savedAt: Long,
    val expiresAtLabel: String?,
    val posts: List<SavedPost>,
    val totalSize: Long,
    val rawHtmlPath: String? = null,   // 取得した元HTMLのローカルパス
    val strippedExternalResources: Boolean = false, // 外部JS/広告を除去したかどうか
    val isTruncated: Boolean = false,  // パーサ上限などで本文が一部のみかどうか
    val truncationReason: String? = null,
    val version: Int = 1,             // メタデータバージョン（将来の互換性）
    val isHtmlMissing: Boolean = false,
    /**
     * What the save got of the pictures and videos it wanted, as the save itself reported it. The index rebuilt from
     * this file gives the same status and counts as the save did. Null in a save written before it was kept, and in the
     * first write of a save still under way: the rebuild then counts from the posts.
     */
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val mediaOutcome: SavedMediaOutcome? = null,
    /**
     * The fingerprint of the posts this save holds (`threadContentFingerprint`): the history refresh saves again when
     * the page no longer matches it, a reply count alone missing a deletion or a replaced body. Null before it was kept
     * and in the first write of a save under way: the next refresh with the same count then saves once more.
     */
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val contentFingerprint: String? = null
)

/** What one save got of the files it wanted (distinct by address and kind, as the save plans them). */
@Serializable
data class SavedMediaOutcome(
    val imageCount: Int,
    val videoCount: Int,
    val downloadFailureCount: Int,
    val skippedMediaCount: Int,
    val totalMediaCount: Int,
    val goneFailureCount: Int
) {
    val incompleteMediaCount: Int get() = downloadFailureCount + skippedMediaCount

    /**
     * The save's status from what it got: the one rule for the save's own answer and for the index rebuilt from its
     * metadata (the rebuild used to count only the posts whose first file failed).
     */
    fun status(isContentTruncated: Boolean, isHtmlMissing: Boolean): SaveStatus {
        if (isHtmlMissing) return SaveStatus.PARTIAL
        val media = when {
            incompleteMediaCount <= 0 -> if (isContentTruncated) SaveStatus.PARTIAL else SaveStatus.COMPLETED
            incompleteMediaCount < totalMediaCount -> SaveStatus.PARTIAL
            else -> SaveStatus.FAILED
        }
        // A fallen thread's posts are saved even when none of its pictures could be fetched any more.
        // Only when every failed picture is gone from the server (404/410): other failures (a write error) stay FAILED.
        // This does not need the raw HTML, so it is the same with that setting on or off.
        return if (media == SaveStatus.FAILED && downloadFailureCount > 0 && goneFailureCount == downloadFailureCount) SaveStatus.PARTIAL else media
    }
}

/**
 * 保存済み投稿
 *
 * Every field of [Post] the screen reads is kept (the poster's ID, the 削除 and 隔離 marks, the mail field, あいもげ's
 * number and id, the first file's details); `SavedPostRoundTripTest` fails when [Post] gains a field this leaves out.
 * The new fields are never written when empty, so an older save reads as before.
 */
@Serializable
data class SavedPost(
    val id: String,
    val order: Int?,
    val author: String?,
    val subject: String?,
    val timestamp: String,
    val messageHtml: String,           // ローカルパス変換済み
    val originalImageUrl: String?,     // 元のURL（参照用）
    val localImagePath: String?,       // ローカルパス（相対）
    val originalVideoUrl: String?,     // 動画の元URL（参照用）
    val localVideoPath: String?,       // 動画のローカルパス（相対）
    val originalThumbnailUrl: String?, // 元のURL（参照用）
    val localThumbnailPath: String?,   // ローカルパス（相対）
    val downloadSuccess: Boolean = true, // ダウンロード成功フラグ
    /** あいもげ: the 2nd and 3rd files (the first stays in the fields above). Never written when empty. */
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val extraAttachments: List<SavedAttachment> = emptyList(),
    @EncodeDefault(EncodeDefault.Mode.NEVER) val posterId: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val isDeleted: Boolean = false,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val isIsolated: Boolean = false,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val mail: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val saidaneLabel: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val thumbnailWidth: Int? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val thumbnailHeight: Int? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val imageFileSizeBytes: Long? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val siteUuid: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val displayNumber: Int? = null,
    /** あいもげ: the first file's own details (its size, type, dimensions); its addresses are the fields above. */
    @EncodeDefault(EncodeDefault.Mode.NEVER) val firstAttachmentDetails: SavedAttachmentDetails? = null
)

internal fun SavedPost.localHistoryThumbnailPath(boardUrl: String): String? =
    localThumbnailPath?.takeIf { it.isNotBlank() } ?: localNewsPreviewOriginalPath(boardUrl)

internal fun SavedPost.localNewsPreviewOriginalPath(boardUrl: String): String? =
    localImagePath?.takeIf {
        it.isNotBlank() && isAimogeNewsBoard(boardUrl) &&
            originalImageUrl != null && originalImageUrl == originalThumbnailUrl
    }

/** One extra saved file of an あいもげ post. */
@Serializable
data class SavedAttachment(
    val originalUrl: String,
    val localPath: String? = null,
    val originalThumbnailUrl: String? = null,
    val localThumbnailPath: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val details: SavedAttachmentDetails? = null
)

/** What a post's file said of itself besides its addresses ([PostAttachment]'s other fields). */
@Serializable
data class SavedAttachmentDetails(
    @EncodeDefault(EncodeDefault.Mode.NEVER) val width: Int? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val height: Int? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val thumbnailWidth: Int? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val thumbnailHeight: Int? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val sizeBytes: Long? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val mimeType: String? = null
)

internal fun PostAttachment.savedDetails(): SavedAttachmentDetails? =
    SavedAttachmentDetails(width, height, thumbnailWidth, thumbnailHeight, sizeBytes, mimeType)
        .takeUnless { it == SavedAttachmentDetails() }

internal fun SavedAttachmentDetails?.onto(attachment: PostAttachment): PostAttachment = if (this == null) attachment else
    attachment.copy(width = width, height = height, thumbnailWidth = thumbnailWidth, thumbnailHeight = thumbnailHeight,
        sizeBytes = sizeBytes, mimeType = mimeType)

/**
 * 保存済みスレッドのインデックス（index.json）
 */
@Serializable
data class SavedThreadIndex(
    val threads: List<SavedThread>,
    val totalSize: Long,               // 全体の合計サイズ
    val lastUpdated: Long
)

/**
 * 保存進捗情報
 */
data class SaveProgress(
    val phase: SavePhase,
    val current: Int,
    val total: Int,
    val currentItem: String,
    val currentItemBytes: Long = 0L,
    val currentItemTotalBytes: Long = 0L
) {
    companion object {
        // フェーズごとの重み（合計100%）
        private const val WEIGHT_PREPARING = 1.0    // 1%
        private const val WEIGHT_DOWNLOADING = 97.0 // 97%
        private const val WEIGHT_CONVERTING = 1.0   // 1%
        private const val WEIGHT_FINALIZING = 1.0   // 1%
    }

    /**
     * 全体進捗をパーセンテージで取得（0-100）
     */
    fun getOverallProgressPercentage(): Int {
        val phaseProgress = if (total > 0) {
            current.toFloat() / total.toFloat()
        } else {
            0f
        }

        val overallProgress = when (phase) {
            SavePhase.PREPARING -> {
                WEIGHT_PREPARING * phaseProgress
            }
            SavePhase.DOWNLOADING -> {
                WEIGHT_PREPARING + (WEIGHT_DOWNLOADING * phaseProgress)
            }
            SavePhase.CONVERTING -> {
                WEIGHT_PREPARING + WEIGHT_DOWNLOADING + (WEIGHT_CONVERTING * phaseProgress)
            }
            SavePhase.FINALIZING -> {
                WEIGHT_PREPARING + WEIGHT_DOWNLOADING + WEIGHT_CONVERTING + (WEIGHT_FINALIZING * phaseProgress)
            }
        }

        return overallProgress.toInt().coerceIn(0, 100)
    }
}

/**
 * 保存フェーズ
 */
enum class SavePhase {
    PREPARING,       // 準備中
    DOWNLOADING,     // ダウンロード中
    CONVERTING,      // HTML変換中
    FINALIZING       // 完了処理中
}

/**
 * ファイルタイプ
 */
enum class FileType {
    THUMBNAIL,
    FULL_IMAGE,
    VIDEO
}
