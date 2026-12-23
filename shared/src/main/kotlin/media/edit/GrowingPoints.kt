package com.valoser.futacha.shared.media.edit

/**
 * The points of a stroke while it is drawn. Adding one costs the same however long the stroke is: [list] is a view of the
 * points so far that shares their storage. (Each point copied all before it, so a long stroke cost its length squared.)
 *
 * Storage grows by blocks that are never moved, and a stored point never changes: a view handed to the renderer's thread
 * keeps reading the same points while more are added here. [add] and [list] belong to one thread.
 */
internal class GrowingPoints(private val limit: Int) {
    private val blocks = arrayOfNulls<Array<EditPoint?>>((limit + BLOCK - 1) / BLOCK)
    private var count = 0

    /** False, adding nothing, when the stroke is full. */
    fun add(point: EditPoint): Boolean {
        if (count >= limit) return false
        val block = blocks[count / BLOCK] ?: arrayOfNulls<EditPoint>(BLOCK).also { blocks[count / BLOCK] = it }
        block[count % BLOCK] = point
        count++
        return true
    }

    fun list(): List<EditPoint> = View(this, count)

    private class View(private val from: GrowingPoints, override val size: Int) : AbstractList<EditPoint>(), RandomAccess {
        override fun get(index: Int): EditPoint {
            if (index !in 0 until size) throw IndexOutOfBoundsException("$index of $size")
            return checkNotNull(checkNotNull(from.blocks[index / BLOCK])[index % BLOCK])
        }
        // Told by the storage and the length: comparing two states of a stroke does not walk its points.
        override fun equals(other: Any?): Boolean =
            if (other is View && other.from === from) other.size == size else super.equals(other)
        override fun hashCode(): Int = super.hashCode()
    }

    private companion object { const val BLOCK = 512 }
}
