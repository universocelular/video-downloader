package com.deniscerri.ytdl.postmusic

import android.Manifest
import android.content.Intent
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import com.deniscerri.ytdl.R

/**
 * Asks for the two permissions the recording needs, starts it and opens the post in Instagram. It shows nothing itself.
 */
@RequiresApi(Build.VERSION_CODES.Q)
class PostMusicActivity : ComponentActivity() {
    private val microphone = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) askToRecord() else stop(R.string.vd_music_no_permission)
    }

    private val projection = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val permission = result.data
        val post = intent.getStringExtra(EXTRA_POST)
        if (result.resultCode != RESULT_OK || permission == null || post == null) {
            stop(R.string.vd_music_no_permission)
            return@registerForActivityResult
        }
        ContextCompat.startForegroundService(this, PostMusicService.start(this, post, result.resultCode, permission))
        runCatching {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(post)).setPackage(PostMusic.INSTAGRAM).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.onFailure { stopService(Intent(this, PostMusicService::class.java)) }
        finish()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Android asks for the microphone permission to record any sound, although only Instagram's is recorded
        if (savedInstanceState == null) microphone.launch(Manifest.permission.RECORD_AUDIO)
    }

    private fun askToRecord() {
        val manager = getSystemService(MediaProjectionManager::class.java)
        projection.launch(
            // without this Android 14 offers to share a single app, and picking another one would record nothing
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                manager.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
            } else {
                manager.createScreenCaptureIntent()
            }
        )
    }

    private fun stop(message: Int) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
        finish()
    }

    companion object {
        const val EXTRA_POST = "post"
    }
}
