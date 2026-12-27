package io.github.wuttttta.fastlearn

import kotlin.math.max
import kotlin.math.sqrt

/**
 * Decides from loudness alone when someone starts and stops talking, so that the speech recogniser
 * runs only then. It keeps track of the background noise, and speech has to stand out from it.
 */
class SpeechGate {
    enum class Change { NONE, STARTED, ENDED }

    var isOpen = false
        private set

    /** Milliseconds since the last loud moment. */
    val quietMs get() = quiet * FRAME_MS

    private var floor = 60f
    private val recent = BooleanArray(START_WINDOW)
    private var at = 0
    private var quiet = 0
    private var openFor = 0
    private var average = 0f

    fun feed(frame: ShortArray): Change {
        val loudness = loudness(frame)
        val loud = loudness > max(QUIETEST_SPEECH, floor * ABOVE_NOISE)
        if (!isOpen) {
            floor += (loudness - floor) * if (loudness < floor) 0.2f else 0.01f
            recent[at] = loud
            at = (at + 1) % recent.size
            if (recent.count { it } < START_LOUD) return Change.NONE
            recent.fill(false)
            isOpen = true
            quiet = 0
            openFor = 0
            average = loudness
            return Change.STARTED
        }
        openFor++
        average += (loudness - average) * 0.02f
        quiet = if (loud) 0 else quiet + 1
        val endless = openFor >= LONGEST
        if (quiet < END_QUIET && !endless) return Change.NONE
        // Something that never pauses is noise, such as a fan or music: get used to it.
        if (endless) floor = average
        isOpen = false
        return Change.ENDED
    }

    companion object {
        const val SAMPLE_RATE = 16000
        const val FRAME_MS = 20
        const val FRAME = SAMPLE_RATE / 1000 * FRAME_MS

        /** Speech has gone on for about this long when the gate opens. */
        const val NOTICED_AFTER_MS = 160L

        private const val QUIETEST_SPEECH = 180f
        private const val ABOVE_NOISE = 3f
        private const val START_WINDOW = 12
        private const val START_LOUD = 7
        private const val END_QUIET = 800 / FRAME_MS
        private const val LONGEST = 30_000 / FRAME_MS

        fun loudness(frame: ShortArray): Float {
            var sum = 0.0
            for (s in frame) sum += s.toDouble() * s
            return sqrt(sum / frame.size).toFloat()
        }
    }
}
