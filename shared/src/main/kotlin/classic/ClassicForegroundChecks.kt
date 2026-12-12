package com.valoser.futacha.shared.classic

import com.valoser.futacha.shared.model.ThreadPage
import com.valoser.futacha.shared.model.sitePostCount
import com.valoser.futacha.shared.model.Post
import com.valoser.futacha.shared.util.hasEpochIntervalElapsed

const val CLASSIC_FOREGROUND_TICK_MILLIS = 60_000L
const val CLASSIC_THREAD_UPDATE_INTERVAL_MILLIS = 5L * 60_000L
const val CLASSIC_THREAD_EXISTENCE_INTERVAL_MILLIS = 15L * 60_000L
const val CLASSIC_BACKGROUND_UPDATE_TIME_PREFERENCE =
    "compat.background.backgroundThreadUpdateCheckTime"
const val CLASSIC_BACKGROUND_EXISTENCE_TIME_PREFERENCE =
    "compat.background.backgroundThreadExistCheckTime"
/** Keyword watching fetches two catalogs per board; run it at most this often. */
const val CLASSIC_WATCH_INTERVAL_MILLIS = CLASSIC_THREAD_UPDATE_INTERVAL_MILLIS
const val CLASSIC_BACKGROUND_WATCH_TIME_PREFERENCE = "compat.background.watcherCheckTime"
/**
 * The target's BackgroundThreadExistCheckAsyncTask skips tabs whose last
 * successful thread-body update is newer than 1,800 seconds.
 */
const val CLASSIC_THREAD_EXISTENCE_STALE_MILLIS = 30L * 60_000L

enum class ClassicForegroundNetworkPolicy {
    ALWAYS,
    WIFI_ONLY,
    NONE
}

data class ClassicForegroundCheckPlan(
    val checkUpdates: Boolean,
    val checkExistence: Boolean
) {
    val hasWork: Boolean get() = checkUpdates || checkExistence
}

fun parseCompatForegroundNetworkPolicy(value: String?): ClassicForegroundNetworkPolicy =
    when (value?.trim()?.lowercase()) {
        // `usually`/`wifi`/`none` are the values written by both reference app.
        // Keep accepting values written by older compatibility builds so the
        // migration does not silently disable an existing user's checks.
        "usually", "always", "常に確認する" -> ClassicForegroundNetworkPolicy.ALWAYS
        "wifi", "wi-fi回線のみ" -> ClassicForegroundNetworkPolicy.WIFI_ONLY
        else -> ClassicForegroundNetworkPolicy.NONE
    }

fun classicForegroundPolicyEnabled(value: String?): Boolean =
    parseCompatForegroundNetworkPolicy(value) != ClassicForegroundNetworkPolicy.NONE

/** The reference stores these hidden timestamps as epoch seconds in an Int. */
fun parseCompatForegroundLastCheckEpochMillis(value: String?): Long {
    val parsed = value?.trim()?.toLongOrNull()?.coerceAtLeast(0L) ?: return 0L
    return if (parsed >= 100_000_000_000L) parsed else parsed * 1_000L
}

fun classicForegroundLastCheckStoredValue(epochMillis: Long): String =
    (epochMillis.coerceAtLeast(0L) / 1_000L).toString()

fun planCompatForegroundChecks(
    nowEpochMillis: Long,
    lastUpdateCheckEpochMillis: Long,
    lastExistenceCheckEpochMillis: Long,
    updatePolicy: ClassicForegroundNetworkPolicy,
    existencePolicy: ClassicForegroundNetworkPolicy,
    isWifiConnected: Boolean
): ClassicForegroundCheckPlan {
    fun allowed(policy: ClassicForegroundNetworkPolicy): Boolean = when (policy) {
        ClassicForegroundNetworkPolicy.ALWAYS -> true
        ClassicForegroundNetworkPolicy.WIFI_ONLY -> isWifiConnected
        ClassicForegroundNetworkPolicy.NONE -> false
    }
    return ClassicForegroundCheckPlan(
        checkUpdates = allowed(updatePolicy) &&
            hasEpochIntervalElapsed(
                nowEpochMillis,
                lastUpdateCheckEpochMillis,
                CLASSIC_THREAD_UPDATE_INTERVAL_MILLIS
            ),
        checkExistence = allowed(existencePolicy) &&
            hasEpochIntervalElapsed(
                nowEpochMillis,
                lastExistenceCheckEpochMillis,
                CLASSIC_THREAD_EXISTENCE_INTERVAL_MILLIS
            )
    )
}

fun ThreadPage.toCompatThreadSnapshot(tabKey: String, revision: Long): ClassicThreadSnapshot =
    ClassicThreadSnapshot(
        tabKey = tabKey,
        revision = revision,
        fetchedAtEpochMillis = revision,
        boardTitle = boardTitle,
        expiresAtLabel = expiresAtLabel,
        deletedNotice = deletedNotice,
        isTruncated = isTruncated,
        truncationReason = truncationReason,
        quoteReferencesComplete = quoteReferencesComplete,
        posts = posts.mapIndexed { index, post -> post.toCompatPostSnapshot(index) }
    )

/** Convert one modern post into the shared compatibility snapshot (same normalization as a thread). */
fun Post.toCompatPostSnapshot(position: Int): ClassicPostSnapshot =
    normalizeCompatPostMedia(ClassicPostSnapshot(
        position = position,
        postNo = id,
        author = author,
        subject = subject,
        mail = mail,
        timestamp = timestamp,
        posterId = posterId,
        messageHtml = messageHtml,
        imageUrl = imageUrl,
        thumbnailUrl = thumbnailUrl,
        saidaneLabel = saidaneLabel,
        isDeleted = isDeleted,
        isIsolated = isIsolated,
        referencedCount = referencedCount,
        thumbnailWidth = thumbnailWidth,
        thumbnailHeight = thumbnailHeight,
        imageFileSizeBytes = imageFileSizeBytes,
        quoteReferences = quoteReferences,
        quoteReferencesParsed = quoteReferencesParsed,
        attachments = attachments,
        displayNumber = displayNumber
    ))

/** Futaba catalog reply counts do not include the opening post. */
fun ThreadPage.classicReplyCount(): Int = (sitePostCount() - 1).coerceAtLeast(0)

/** Convert the shared compatibility cache back into the modern thread model. */
fun ClassicThreadSnapshot.toThreadPage(threadId: String): ThreadPage = ThreadPage(
    threadId = threadId,
    boardTitle = boardTitle,
    expiresAtLabel = expiresAtLabel,
    deletedNotice = deletedNotice,
    isTruncated = isTruncated,
    truncationReason = truncationReason,
        quoteReferencesComplete = quoteReferencesComplete,
    posts = posts.map { rawCached ->
        val cached = normalizeCompatPostMedia(rawCached)
        Post(
            id = cached.postNo,
            order = cached.position,
            author = cached.author,
            subject = cached.subject,
            timestamp = cached.timestamp,
            posterId = cached.posterId,
            messageHtml = cached.messageHtml,
            imageUrl = cached.imageUrl,
            thumbnailUrl = cached.thumbnailUrl,
            saidaneLabel = cached.saidaneLabel,
            isDeleted = cached.isDeleted,
            isIsolated = cached.isIsolated,
            referencedCount = cached.referencedCount,
            quoteReferences = cached.quoteReferences,
            quoteReferencesParsed = cached.quoteReferencesParsed,
            mail = cached.mail,
            thumbnailWidth = cached.thumbnailWidth,
            thumbnailHeight = cached.thumbnailHeight,
            imageFileSizeBytes = cached.imageFileSizeBytes,
            attachments = cached.attachments,
            displayNumber = cached.displayNumber
        )
    }
)
