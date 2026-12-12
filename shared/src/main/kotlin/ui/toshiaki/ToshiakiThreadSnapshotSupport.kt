package com.valoser.futacha.shared.ui.toshiaki

import com.valoser.futacha.shared.classic.ClassicThreadSnapshot
import com.valoser.futacha.shared.model.Post

/** Converts the displayed thread posts for the page saver, keeping only the requested media URLs. */
internal fun toshiakiPostsForSave(
    snapshot: ClassicThreadSnapshot?,
    includeFullImages: Boolean,
    includeThumbnails: Boolean
): List<Post> =
    snapshot?.posts.orEmpty().map { post ->
        Post(
            id = post.postNo,
            order = post.position,
            author = post.author,
            subject = post.subject,
            timestamp = post.timestamp,
            posterId = post.posterId,
            messageHtml = post.messageHtml,
            imageUrl = post.imageUrl.takeIf { includeFullImages },
            thumbnailUrl = post.thumbnailUrl.takeIf { includeThumbnails },
            saidaneLabel = post.saidaneLabel,
            isDeleted = post.isDeleted,
            isIsolated = post.isIsolated,
            referencedCount = post.referencedCount,
            mail = post.mail,
            attachments = post.attachments.takeIf { includeFullImages || includeThumbnails }.orEmpty()
        )
    }

/** The OP's thumbnail, or its image when the OP has no thumbnail. */
internal fun toshiakiSnapshotThumbnail(snapshot: ClassicThreadSnapshot?, threadNo: String): String? = snapshot
    ?.posts
    ?.firstOrNull { it.position == 0 || it.postNo == threadNo }
    ?.let { post -> post.thumbnailUrl ?: post.imageUrl }
