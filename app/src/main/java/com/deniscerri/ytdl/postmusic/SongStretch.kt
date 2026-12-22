package com.deniscerri.ytdl.postmusic

import kotlin.math.abs

/**
 * Finds the song in the sound of a post: it waits for the sound to start (Instagram opens posts muted), keeps up to
 * [maxSeconds] of it and stops earlier when the song goes quiet for good. Works on 16-bit samples, channels interleaved.
 */
class SongStretch(
    private val samplesPerSecond: Int,
    private val maxSeconds: Int = 30,
    private val waitSeconds: Int = 60,
) {
    enum class State { Waiting, Recording, Done, NoSound }

    var state = State.Waiting
        private set
    /** Samples kept so far, quiet ending included until [State.Done] */
    var kept = 0
        private set
    /** The song reached the limit instead of going quiet */
    val full get() = kept >= maxSeconds * samplesPerSecond
    /** Seconds until the limit, rounded up */
    val secondsLeft get() = maxSeconds - kept / samplesPerSecond
    private var waited = 0L
    private var quiet = 0

    /** Takes the next [count] samples and returns how many of them, from [from], belong to the song. */
    fun add(samples: ShortArray, count: Int): IntRange {
        var from = 0
        if (state == State.Waiting) {
            from = (0 until count).firstOrNull { samples[it].isLoud() } ?: run {
                waited += count
                if (waited >= waitSeconds.toLong() * samplesPerSecond) state = State.NoSound
                return IntRange.EMPTY
            }
            // left and right stay in their places
            from -= from % CHANNELS
            state = State.Recording
        }
        if (state != State.Recording) return IntRange.EMPTY

        val until = minOf(count, from + maxSeconds * samplesPerSecond - kept)
        val lastLoud = (until - 1 downTo from).firstOrNull { samples[it].isLoud() }
        quiet = if (lastLoud == null) quiet + (until - from) else until - 1 - lastLoud
        kept += until - from
        when {
            full -> state = State.Done
            quiet >= QUIET_END_SECONDS * samplesPerSecond -> finish()
        }
        return from until until
    }

    /** Ends the song here; what was too short to be the song (a tap, another post passing by) is thrown away. */
    fun finish() {
        if (state != State.Recording) return
        kept -= quiet - quiet % CHANNELS
        quiet = 0
        if (kept >= MIN_SECONDS * samplesPerSecond) {
            state = State.Done
        } else {
            kept = 0
            state = State.Waiting
        }
    }

    private fun Short.isLoud() = abs(toInt()) > LOUD

    companion object {
        const val CHANNELS = 2
        const val MIN_SECONDS = 3
        const val QUIET_END_SECONDS = 3
        /** About -46 dB: above the noise of a silent player, below the quietest start of a song */
        const val LOUD = 160
    }
}
