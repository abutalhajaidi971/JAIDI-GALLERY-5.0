package com.jaidigallery.app

import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.view.WindowManager
import android.widget.ImageButton
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import java.io.File

/**
 * 100% Offline Media3 ExoPlayer video activity supporting all 7 declared video containers:
 * mp4, mkv, webm, mov, 3gp, m4v, ts.
 * Anti-crash & lifecycle hardened with graceful external-player fallback on unsupported codecs.
 */
class NativeVideoActivity : AppCompatActivity() {

    private var player: ExoPlayer? = null
    private var playerView: PlayerView? = null
    private var activeFile: File? = null
    private var errorHandled = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        try {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            window.statusBarColor = Color.BLACK
            window.navigationBarColor = Color.BLACK
            WindowInsetsControllerCompat(window, window.decorView).apply {
                isAppearanceLightStatusBars = false
                isAppearanceLightNavigationBars = false
            }
        } catch (_: Throwable) {
        }

        setContentView(R.layout.activity_native_video)
        playerView = findViewById(R.id.playerView)
        findViewById<ImageButton?>(R.id.btnCloseVideo)?.setOnClickListener { finish() }

        val filePath = intent?.getStringExtra(EXTRA_FILE_PATH)
        if (filePath.isNullOrBlank()) {
            Toast.makeText(this, "Video path missing", Toast.LENGTH_SHORT).show()
            finish()
            return
        }

        val file = File(filePath)
        if (!file.exists() || !file.canRead()) {
            Toast.makeText(this, "Cannot read video file", Toast.LENGTH_SHORT).show()
            finish()
            return
        }

        activeFile = file
        initPlayer(Uri.fromFile(file))
    }

    private fun isAlive(): Boolean = !isFinishing && !isDestroyed

    private fun initPlayer(uri: Uri) {
        try {
            val exo = ExoPlayer.Builder(this).build()
            exo.addListener(object : Player.Listener {
                override fun onPlayerError(error: PlaybackException) {
                    if (!isAlive() || errorHandled) return
                    errorHandled = true
                    Toast.makeText(
                        this@NativeVideoActivity,
                        "Unsupported video codec — trying external player",
                        Toast.LENGTH_SHORT
                    ).show()
                    tryOpenExternalPlayer()
                }
            })
            playerView?.player = exo
            exo.setMediaItem(MediaItem.fromUri(uri))
            exo.prepare()
            exo.playWhenReady = true
            player = exo
        } catch (_: Throwable) {
            if (isAlive()) {
                Toast.makeText(this, "Unable to initialize video player", Toast.LENGTH_SHORT).show()
                tryOpenExternalPlayer()
            }
        }
    }

    private fun tryOpenExternalPlayer() {
        val file = activeFile
        if (file != null && file.exists()) {
            try {
                val contentUri = FileProvider.getUriForFile(
                    this,
                    "$packageName.fileprovider",
                    file
                )
                val extIntent = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(contentUri, "video/*")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                startActivity(Intent.createChooser(extIntent, "Open video with"))
            } catch (_: Throwable) {
            }
        }
        if (isAlive()) finish()
    }

    override fun onPause() {
        try { player?.pause() } catch (_: Throwable) {}
        super.onPause()
    }

    override fun onStop() {
        try { player?.pause() } catch (_: Throwable) {}
        super.onStop()
    }

    override fun onDestroy() {
        try {
            playerView?.player = null
            player?.release()
        } catch (_: Throwable) {
        }
        player = null
        playerView = null
        super.onDestroy()
    }

    companion object {
        const val EXTRA_FILE_PATH = "extra_file_path"
    }
}
