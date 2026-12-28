package com.surya.videodownloader

import android.content.Context
import android.content.Intent
import android.annotation.SuppressLint
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.annotation.OptIn
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView

/** Something the in-app player can open: a stream on the CDN or a file that was already downloaded. */
data class PlayRequest(val uri: String, val referer: String?, val title: String)

/** Full-screen in-app player (Media3 ExoPlayer). Streams with the Referer the CDN requires. */
@OptIn(UnstableApi::class)
class PlayerActivity : ComponentActivity() {

    private var player: ExoPlayer? = null
    private lateinit var playerView: PlayerView
    private lateinit var badge: TextView
    private val handler = Handler(Looper.getMainLooper())
    private val hideBadge = Runnable { if (!speeding) badge.visibility = View.GONE }

    // Tahan layar = putar lebih cepat; lepas = kembali ke kecepatan sebelumnya.
    private var speeding = false
    private var speedBefore = 1f

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }

        playerView = PlayerView(this).apply {
            setBackgroundColor(Color.BLACK)
            setShowNextButton(false)
            setShowPreviousButton(false)
            setShowSubtitleButton(false)
            controllerAutoShow = true
        }
        setContentView(playerView)

        val uri = intent.getStringExtra(EXTRA_URI)
        if (uri == null) {
            finish()
            return
        }
        val referer = intent.getStringExtra(EXTRA_REFERER)
        val title = intent.getStringExtra(EXTRA_TITLE) ?: ""

        val http = DefaultHttpDataSource.Factory()
            .setUserAgent(Resolver.USER_AGENT)
            .setAllowCrossProtocolRedirects(true)
            .setDefaultRequestProperties(if (referer != null) mapOf("Referer" to referer) else emptyMap())
        val dataSource = DefaultDataSource.Factory(this, http)

        val p = ExoPlayer.Builder(this)
            .setMediaSourceFactory(DefaultMediaSourceFactory(dataSource))
            .setSeekBackIncrementMs(SEEK_MS)
            .setSeekForwardIncrementMs(SEEK_MS)
            .build()
        p.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                Toast.makeText(this@PlayerActivity, "Gagal memutar: ${error.errorCodeName}", Toast.LENGTH_LONG).show()
            }
        })
        val item = MediaItem.Builder()
            .setUri(uri)
            .setMediaMetadata(MediaMetadata.Builder().setTitle(title).build())
            .build()
        p.setMediaItem(item)
        p.prepare()
        p.playWhenReady = true
        playerView.player = p
        player = p
        setupGestures()
    }

    /**
     * Gestur di atas video (di bawah tombol kontrol, jadi tombolnya tetap bisa ditekan):
     * - ketuk sekali: tampilkan/sembunyikan kontrol
     * - ketuk dua kali kiri/kanan: mundur/maju 10 detik
     * - tahan: putar 2x lebih cepat selama ditahan
     */
    @SuppressLint("ClickableViewAccessibility")
    private fun setupGestures() {
        val overlay = playerView.overlayFrameLayout ?: return
        val dp = resources.displayMetrics.density

        val touch = View(this)
        overlay.addView(touch, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        badge = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 15f
            setTypeface(typeface, Typeface.BOLD)
            setPadding((16 * dp).toInt(), (8 * dp).toInt(), (16 * dp).toInt(), (8 * dp).toInt())
            background = GradientDrawable().apply {
                cornerRadius = 100 * dp
                setColor(0x99000000.toInt())
            }
            visibility = View.GONE
        }
        overlay.addView(badge, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.TOP or Gravity.CENTER_HORIZONTAL,
        ).apply { topMargin = (32 * dp).toInt() })

        val detector = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent) = true

            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                if (playerView.isControllerFullyVisible) playerView.hideController() else playerView.showController()
                return true
            }

            override fun onDoubleTap(e: MotionEvent): Boolean {
                val p = player ?: return true
                if (e.x < touch.width / 2f) {
                    p.seekBack()
                    flash("⏪  10 detik")
                } else {
                    p.seekForward()
                    flash("10 detik  ⏩")
                }
                return true
            }

            override fun onLongPress(e: MotionEvent) {
                val p = player ?: return
                speeding = true
                speedBefore = p.playbackParameters.speed
                p.setPlaybackSpeed(FAST_SPEED)
                if (!p.isPlaying) p.play()
                playerView.hideController()
                handler.removeCallbacks(hideBadge)
                badge.text = "2×  ⏩"
                badge.visibility = View.VISIBLE
            }
        })

        touch.setOnTouchListener { _, ev ->
            detector.onTouchEvent(ev)
            if (speeding && (ev.actionMasked == MotionEvent.ACTION_UP || ev.actionMasked == MotionEvent.ACTION_CANCEL)) {
                speeding = false
                player?.setPlaybackSpeed(speedBefore)
                badge.visibility = View.GONE
            }
            true
        }
    }

    private fun flash(text: String) {
        badge.text = text
        badge.visibility = View.VISIBLE
        handler.removeCallbacks(hideBadge)
        handler.postDelayed(hideBadge, 700)
    }

    override fun onStop() {
        super.onStop()
        if (speeding) {
            speeding = false
            player?.setPlaybackSpeed(speedBefore)
        }
        player?.pause()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        playerView.player = null
        player?.release()
        player = null
        super.onDestroy()
    }

    companion object {
        private const val SEEK_MS = 10_000L
        private const val FAST_SPEED = 2f
        private const val EXTRA_URI = "uri"
        private const val EXTRA_REFERER = "referer"
        private const val EXTRA_TITLE = "title"

        fun start(context: Context, req: PlayRequest) {
            context.startActivity(
                Intent(context, PlayerActivity::class.java)
                    .putExtra(EXTRA_URI, req.uri)
                    .putExtra(EXTRA_REFERER, req.referer)
                    .putExtra(EXTRA_TITLE, req.title)
            )
        }
    }
}
