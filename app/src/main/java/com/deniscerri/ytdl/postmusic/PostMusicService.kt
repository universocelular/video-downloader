package com.deniscerri.ytdl.postmusic

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.widget.Toast
import androidx.annotation.RequiresApi
import androidx.core.app.NotificationCompat
import androidx.core.content.IntentCompat
import com.deniscerri.ytdl.App
import com.deniscerri.ytdl.MainActivity
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.database.enums.DownloadType
import com.deniscerri.ytdl.database.viewmodel.DownloadViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Records the song Instagram plays over a photo post, then downloads the post with that song. */
@RequiresApi(Build.VERSION_CODES.Q)
class PostMusicService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var current: Recording? = null

    /** One post being recorded. Sharing another post replaces it: its song must never end up on this post's photo. */
    private class Recording(val post: String, val banner: RecordingBanner) {
        /** Ends the recording and keeps what is long enough */
        @Volatile var stopped = false
        /** Ends the recording and throws it away */
        @Volatile var replaced = false
        /** The song was still playing at the end, so the user is still in Instagram, which goes quiet when left */
        @Volatile var stillPlaying = false
        var job: Job? = null
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            // keeps what was recorded, if it is long enough
            current?.let { it.stopped = true } ?: stopSelf()
            return START_NOT_STICKY
        }
        show(R.string.vd_music_waiting)
        val post = intent?.getStringExtra(PostMusicActivity.EXTRA_POST)
        val permission = intent?.let { IntentCompat.getParcelableExtra(it, EXTRA_PERMISSION, Intent::class.java) }
        if (post == null || permission == null) {
            if (current == null) stopSelf()
            return START_NOT_STICKY
        }
        val previous = current
        previous?.let {
            it.replaced = true
            it.banner.close()
        }
        val projection = getSystemService(MediaProjectionManager::class.java)
            .getMediaProjection(intent.getIntExtra(EXTRA_RESULT, 0), permission)
        if (projection == null) {
            if (previous == null) stopSelf()
            return START_NOT_STICKY
        }
        val recording = Recording(post, RecordingBanner(this))
        current = recording
        projection.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() { recording.stopped = true }
        }, Handler(Looper.getMainLooper()))

        recording.job = scope.launch {
            var showApp = false
            val message = try {
                previous?.job?.join()
                val song = PostMusic.newSong(this@PostMusicService)
                val found = try { record(projection, song, recording) } finally { projection.stop() }
                if (found) download(recording.post, song).also { showApp = recording.stillPlaying } else {
                    song.delete()
                    if (recording.replaced) return@launch
                    getString(R.string.vd_music_no_sound)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "The song could not be recorded", e)
                getString(R.string.vd_music_failed)
            }
            withContext(Dispatchers.Main) {
                recording.banner.close()
                Toast.makeText(this@PostMusicService, message, Toast.LENGTH_LONG).show()
                if (current === recording) {
                    if (showApp) showDownloads()
                    stopSelf()
                }
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        current?.let {
            it.replaced = true
            it.banner.close()
        }
        scope.cancel()
        super.onDestroy()
    }

    /** Whether a song was heard and written to [file] */
    @SuppressLint("MissingPermission") // PostMusicActivity asks for it before starting the service
    private fun record(projection: MediaProjection, file: File, recording: Recording): Boolean {
        val format = AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(RATE)
            .setChannelMask(AudioFormat.CHANNEL_IN_STEREO).build()
        // only Instagram's sound: no calls, notifications or other apps
        val capture = AudioPlaybackCaptureConfiguration.Builder(projection)
            .addMatchingUid(packageManager.getApplicationInfo(PostMusic.INSTAGRAM, 0).uid).build()
        val recorder = AudioRecord.Builder().setAudioFormat(format).setBufferSizeInBytes(RATE * 4)
            .setAudioPlaybackCaptureConfig(capture).build()
        val song = SongStretch(RATE * SongStretch.CHANNELS)
        var reads = 0
        try {
            RandomAccessFile(file, "rw").use { out ->
                PostMusic.closeWav(out, 0, RATE)
                val samples = ShortArray(RATE * SongStretch.CHANNELS / READS_PER_SECOND)
                val bytes = ByteBuffer.allocate(samples.size * 2).order(ByteOrder.LITTLE_ENDIAN)
                recorder.startRecording()
                while (song.state == SongStretch.State.Waiting || song.state == SongStretch.State.Recording) {
                    val before = song.state
                    if (recording.replaced) return false
                    if (recording.stopped) {
                        song.finish()
                        break
                    }
                    // Instagram opens the post muted; the first two seconds are its screen opening
                    if (reads++ % READS_PER_SECOND == 0) {
                        val text = when {
                            song.state == SongStretch.State.Recording -> getString(R.string.vd_music_do_not_touch, song.secondsLeft)
                            reads > 2 * READS_PER_SECOND -> getString(R.string.vd_music_tap_speaker)
                            else -> null
                        }
                        if (text != null) scope.launch(Dispatchers.Main) { recording.banner.say(text) }
                    }
                    val read = recorder.read(samples, 0, samples.size)
                    check(read >= 0) { "AudioRecord error $read" }
                    val start = song.kept
                    val range = song.add(samples, read)
                    if (!range.isEmpty()) {
                        bytes.clear()
                        for (i in range) bytes.putShort(samples[i])
                        out.seek(44L + start * 2L)
                        out.write(bytes.array(), 0, bytes.position())
                    }
                    if (song.state != before) {
                        if (song.state == SongStretch.State.Recording) {
                            show(R.string.vd_music_recording)
                            reads = 0 // say it at once
                        }
                        if (song.state == SongStretch.State.Waiting) show(R.string.vd_music_waiting)
                    }
                }
                PostMusic.closeWav(out, song.kept, RATE)
            }
        } finally {
            recorder.release()
        }
        recording.stillPlaying = song.full
        return song.state == SongStretch.State.Done
    }

    private suspend fun download(post: String, song: File): String {
        val downloads = DownloadViewModel(App.instance)
        downloads.extraCommandsLoaded.join()
        val item = downloads.createDownloadItemFromResult(null, post, DownloadType.video)
        item.extraCommands = listOf(item.extraCommands, PostMusic.options(song)).filter { it.isNotBlank() }.joinToString(" ")
        // the same post may be recorded again on purpose
        return downloads.queueDownloads(listOf(item), ignoreDuplicates = true).message.ifBlank { getString(R.string.vd_music_done) }
    }

    /**
     * Puts the app in front of Instagram, which then stops playing: no app may close another one, and Android only
     * allows this with the permission to appear on top, which ShareSheet offers.
     */
    private fun showDownloads() {
        if (!Settings.canDrawOverlays(this)) return
        startActivity(
            Intent(this, MainActivity::class.java).setAction(Intent.ACTION_VIEW)
                .putExtra("destination", "Queue").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }

    private fun show(message: Int) {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.vd_music_record), NotificationManager.IMPORTANCE_LOW)
        )
        val stop = PendingIntent.getService(
            this, 0, Intent(this, PostMusicService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE
        )
        val notification: Notification = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_music)
            .setContentTitle(getString(message))
            .setOngoing(true)
            .addAction(0, getString(R.string.vd_music_stop), stop)
            .build()
        startForeground(NOTIFICATION, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
    }

    companion object {
        private const val TAG = "PostMusicService"
        private const val CHANNEL = "vd_post_music"
        private const val NOTIFICATION = 73501
        private const val ACTION_STOP = "stop"
        private const val EXTRA_RESULT = "result"
        private const val EXTRA_PERMISSION = "permission"
        private const val RATE = 44100
        private const val READS_PER_SECOND = 10

        fun start(context: Context, post: String, result: Int, permission: Intent): Intent =
            Intent(context, PostMusicService::class.java)
                .putExtra(PostMusicActivity.EXTRA_POST, post)
                .putExtra(EXTRA_RESULT, result)
                .putExtra(EXTRA_PERMISSION, permission)
    }
}
