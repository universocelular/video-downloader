package com.deniscerri.ytdl.postmusic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PostMusicTest {
    private val second = 100
    private fun sound(seconds: Int, level: Int = 5000) = ShortArray(seconds * second) { level.toShort() }

    private fun SongStretch.play(vararg parts: ShortArray): Int {
        var given = 0
        parts.forEach { part ->
            part.toList().chunked(20).forEach { if (state != SongStretch.State.Done) given += add(it.toShortArray(), it.size).count() }
        }
        return given
    }

    @Test
    fun theSilenceBeforeTheSongIsLeftOutAndTheSongStopsAtTheLimit() {
        val song = SongStretch(second, maxSeconds = 10)
        assertEquals(10 * second, song.play(sound(5, 0), sound(20)))
        assertEquals(SongStretch.State.Done, song.state)
        assertEquals(10 * second, song.kept)
        assertTrue(song.full)
    }

    @Test
    fun theSongStartsOnAWholeFrame() {
        val song = SongStretch(second)
        val samples = ShortArray(20).also { for (i in 7 until 20) it[i] = 5000 }
        assertEquals(6 until 20, song.add(samples, 20))
        assertEquals(30, song.secondsLeft)
    }

    @Test
    fun aLongSilenceEndsTheSongAndIsNotKept() {
        val song = SongStretch(second)
        song.play(sound(8), sound(4, 0))
        assertEquals(SongStretch.State.Done, song.state)
        assertEquals(8 * second, song.kept)
        assertFalse(song.full)
    }

    @Test
    fun aPauseInsideTheSongStays() {
        val song = SongStretch(second, maxSeconds = 10)
        song.play(sound(4), sound(2, 0), sound(8))
        assertEquals(10 * second, song.kept)
    }

    @Test
    fun aShortNoiseIsThrownAwayAndTheWaitGoesOn() {
        val song = SongStretch(second, maxSeconds = 10)
        song.play(sound(1), sound(4, 0))
        assertEquals(SongStretch.State.Waiting, song.state)
        assertEquals(0, song.kept)
        song.play(sound(12))
        assertEquals(10 * second, song.kept)
    }

    @Test
    fun aPostWithoutMusicEndsWithNoSound() {
        val song = SongStretch(second, waitSeconds = 5)
        song.play(sound(6, 0))
        assertEquals(SongStretch.State.NoSound, song.state)
    }

    @Test
    fun onlyPostsCanBePhotosWithMusic() {
        val post = "https://www.instagram.com/p/DhEoKNhOfN1/"
        assertEquals(post, PostMusic.postUrl("https://www.instagram.com/p/DhEoKNhOfN1/?lqvp=abc=="))
        assertEquals(post, PostMusic.postUrl("https://instagram.com/someone/p/DhEoKNhOfN1"))
        assertNull(PostMusic.postUrl("https://www.instagram.com/reel/DhEoKNhOfN1/"))
        assertNull(PostMusic.postUrl("https://www.facebook.com/share/p/1911Mm72DL/"))
    }

    @Test
    fun theWavHeaderCountsTheSound() {
        val header = PostMusic.wavHeader(samples = 1000, rate = 44100)
        assertEquals(44, header.size)
        assertEquals(2000, java.nio.ByteBuffer.wrap(header).order(java.nio.ByteOrder.LITTLE_ENDIAN).getInt(40))
    }
}
