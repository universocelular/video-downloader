package com.deniscerri.ytdl.postmusic

import android.content.Context
import android.os.Build
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID

/**
 * Instagram photo posts with music. Without an account Instagram gives the photos but not the song, so the app records
 * the song while Instagram plays the post, and instagrammusic.py joins the two into a video.
 */
object PostMusic {
    const val INSTAGRAM = "com.instagram.android"
    private const val KEEP_MILLIS = 7L * 24 * 60 * 60 * 1000
    private val photoPost = Regex("""^https?://(?:www\.)?instagram\.com/(?:[^/?#]+/)?p/([\w-]+)""", RegexOption.IGNORE_CASE)

    /** The post's own address, or null when [url] can't be a photo post (reels and stories are always videos or need an account) */
    fun postUrl(url: String): String? = photoPost.find(url)?.let { "https://www.instagram.com/p/${it.groupValues[1]}/" }

    /** Android lets apps record each other's sound since version 10. */
    fun canRecord(context: Context): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
        context.packageManager.getLaunchIntentForPackage(INSTAGRAM) != null

    /** yt-dlp options that make the plugin use [song] for the post */
    fun options(song: File) = "--enable-file-urls --extractor-args \"instagram:recorded_song=${song.absolutePath}\""

    /** A new file for a song. Recordings stay a week, so a failed download can still be retried. */
    fun newSong(context: Context): File {
        val folder = File(context.filesDir, "post_music").apply { mkdirs() }
        val old = System.currentTimeMillis() - KEEP_MILLIS
        folder.listFiles()?.filter { it.lastModified() < old }?.forEach { it.delete() }
        return File(folder, "${UUID.randomUUID()}.wav")
    }

    /** The 44 bytes before the samples of a 16-bit stereo WAV with [samples] samples */
    fun wavHeader(samples: Int, rate: Int): ByteArray {
        val data = samples * 2
        val frame = SongStretch.CHANNELS * 2
        return ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
            .put("RIFF".toByteArray()).putInt(36 + data).put("WAVEfmt ".toByteArray()).putInt(16)
            .putShort(1).putShort(SongStretch.CHANNELS.toShort()).putInt(rate).putInt(rate * frame)
            .putShort(frame.toShort()).putShort(16).put("data".toByteArray()).putInt(data)
            .array()
    }

    /** Writes [samples] over the file's sound, or starts it again when a false start was thrown away */
    fun closeWav(file: RandomAccessFile, samples: Int, rate: Int) {
        file.setLength(44L + samples * 2L)
        file.seek(0)
        file.write(wavHeader(samples, rate))
    }
}
