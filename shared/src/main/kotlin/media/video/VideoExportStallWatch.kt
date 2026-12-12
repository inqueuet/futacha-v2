package com.valoser.futacha.shared.media.video

/**
 * Tells when an export has stopped moving: for [limitMillis] neither its progress rose above the highest it showed
 * (in percent; null while the encoder does not tell) nor its output file grew. Only a lack of movement counts, never
 * the total time, so a long video that keeps going is never cut short; an encoder that does not tell its progress
 * still moves by writing its file. A progress that comes and goes, or falls back, is not movement.
 */
internal class VideoExportStallWatch(
    private val limitMillis: Long = VIDEO_EXPORT_STALL_MILLIS,
    private val now: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    private var highestProgress = -1
    private var largestOutput = -1L
    private var movedAt = now()

    /** Notes [progress] and [outputBytes]; true once neither has moved for longer than the limit. */
    fun stalled(progress: Int?, outputBytes: Long): Boolean {
        val at = now()
        var moved = false
        if (progress != null && progress > highestProgress) { highestProgress = progress; moved = true }
        if (outputBytes > largestOutput) { largestOutput = outputBytes; moved = true }
        if (moved) {
            movedAt = at
            return false
        }
        return at - movedAt > limitMillis
    }
}

/** Five minutes with no new percent and no new byte written: far longer than a healthy encoder pauses. */
internal const val VIDEO_EXPORT_STALL_MILLIS = 5 * 60 * 1000L
