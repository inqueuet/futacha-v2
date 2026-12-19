package com.valoser.futacha.shared.service

import com.valoser.futacha.shared.model.Post

/**
 * What a saved copy of a thread has to match to need no new save: every post's id, body, 削除 and 隔離 marks, poster's ID,
 * mail field and every file's address (the 2nd and 3rd too). A reply count alone missed a post deleted, a picture
 * removed or a body replaced with the count unchanged (あいもげ keeps its highest number after a deletion), and the
 * screen's own fingerprint missed the 2nd and 3rd files. The そうだね count is left out: it changes all the time and is
 * not what a save is for.
 *
 * The one fingerprint the history refresh (against the saved generation's metadata) and the thread screen use.
 */
internal fun threadContentFingerprint(posts: List<Post>): String {
    var hash = FNV_OFFSET
    fun add(value: String?) {
        if (value == null) {
            hash = (hash xor 0x1L) * FNV_PRIME
        } else {
            for (char in value) hash = (hash xor char.code.toLong()) * FNV_PRIME
            hash = (hash xor 0x2L) * FNV_PRIME
        }
    }
    add(posts.size.toString())
    for (post in posts) {
        add(post.id)
        add(post.messageHtml)
        add(if (post.isDeleted) "d" else null)
        add(if (post.isIsolated) "i" else null)
        add(post.posterId)
        add(post.mail)
        add(post.imageUrl)
        add(post.thumbnailUrl)
        add(post.attachments.size.toString())
        for (attachment in post.attachments) {
            add(attachment.url)
            add(attachment.thumbnailUrl)
        }
    }
    return hash.toULong().toString(16).padStart(16, '0')
}

private const val FNV_OFFSET = -0x340d631b7bdddcdbL
private const val FNV_PRIME = 0x100000001b3L
