package com.elderlytv.ui

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.widget.TextView
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import com.elderlytv.App
import com.elderlytv.R
import com.elderlytv.data.BiliApi

class PlayerActivity : BaseTvActivity() {

    override val screenName = "player"
    override val screenTitle: String get() = videoTitle

    private lateinit var playerView: PlayerView
    private lateinit var tvStatus: TextView
    private lateinit var topBar: View
    private lateinit var bottomBar: View
    private lateinit var tvTitle: TextView
    private lateinit var btnPlayPause: TextView
    private lateinit var tvTime: TextView

    private var player: ExoPlayer? = null
    private var videoTitle = "播放影片"

    private val handler = Handler(Looper.getMainLooper())
    private val hideControlsRunnable = Runnable {
        topBar.visibility = View.GONE
        bottomBar.visibility = View.GONE
    }
    private val progressRunnable = object : Runnable {
        override fun run() {
            player?.let { p ->
                val pos = p.currentPosition.coerceAtLeast(0L)
                val dur = p.duration.coerceAtLeast(0L)
                tvTime.text = "${fmtMs(pos)} / ${fmtMs(dur)}"
                btnPlayPause.text = if (p.isPlaying) "暫停" else "播放"
            }
            handler.postDelayed(this, 1000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(R.layout.activity_player)

        playerView = findViewById(R.id.playerView)
        tvStatus = findViewById(R.id.tvPlayerStatus)
        topBar = findViewById(R.id.topBar)
        bottomBar = findViewById(R.id.bottomBar)
        tvTitle = findViewById(R.id.tvPlayerTitle)
        btnPlayPause = findViewById(R.id.btnPlayPause)
        tvTime = findViewById(R.id.tvTime)

        videoTitle = intent.getStringExtra("title") ?: "播放影片"
        tvTitle.text = videoTitle

        findViewById<View>(R.id.btnPlayerBack).setOnClickListener { finish() }
        btnPlayPause.setOnClickListener { togglePlayPause() }
        playerView.setOnClickListener { showControls() }

        val mode = intent.getStringExtra("mode") ?: "url"
        if (mode == "bili") {
            val bvid = intent.getStringExtra("bvid").orEmpty()
            val cid = intent.getLongExtra("cid", 0L)
            resolveAndPlayBili(bvid, cid)
        } else {
            val url = intent.getStringExtra("url").orEmpty()
            val ref = intent.getStringExtra("referer").orEmpty()
            startExo(url, ref, "Mozilla/5.0 (Linux; Android TV) ElderlyTV/1.0")
        }

        showControls()
        handler.post(progressRunnable)
    }

    private fun resolveAndPlayBili(bvid: String, cid: Long) {
        tvStatus.text = "正在解析 B 站影片…"
        tvStatus.visibility = View.VISIBLE
        Thread {
            val playUrl = try {
                App.instance.biliApi.getPlayUrl(bvid, cid)
            } catch (_: Exception) {
                null
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (playUrl.isNullOrBlank()) {
                    tvStatus.text = "無法解析播放地址（可能需要大會員或網路異常）"
                    tvStatus.visibility = View.VISIBLE
                } else {
                    startExo(playUrl, BiliApi.REFERER, BiliApi.USER_AGENT)
                }
            }
        }.start()
    }

    @OptIn(UnstableApi::class)
    private fun startExo(url: String, referer: String, ua: String) {
        tvStatus.text = "載入中…"
        tvStatus.visibility = View.VISIBLE

        val dsFactory = OkHttpDataSource.Factory(App.instance.httpClient).apply {
            setUserAgent(ua)
            if (referer.isNotBlank()) {
                setDefaultRequestProperties(mapOf("Referer" to referer))
            }
        }

        val renderersFactory = DefaultRenderersFactory(this)
            .setEnableDecoderFallback(true)

        val exo = ExoPlayer.Builder(this, renderersFactory)
            .setMediaSourceFactory(DefaultMediaSourceFactory(dsFactory))
            .build()

        exo.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                when (state) {
                    Player.STATE_READY -> tvStatus.visibility = View.GONE
                    Player.STATE_BUFFERING -> {
                        tvStatus.text = "緩衝中…"
                        tvStatus.visibility = View.VISIBLE
                    }
                    Player.STATE_ENDED -> {
                        showControls()
                        tvStatus.text = "播放完畢，按返回鍵退出"
                        tvStatus.visibility = View.VISIBLE
                    }
                    else -> Unit
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                tvStatus.text = "播放失敗（${error.errorCodeName}）"
                tvStatus.visibility = View.VISIBLE
            }
        })

        player = exo
        playerView.player = exo
        exo.setMediaItem(MediaItem.fromUri(url))
        exo.prepare()
        exo.playWhenReady = true
    }

    private fun togglePlayPause() {
        player?.let { it.playWhenReady = !it.playWhenReady }
        showControls()
    }

    private fun seekBy(deltaMs: Long) {
        player?.let {
            val target = (it.currentPosition + deltaMs).coerceAtLeast(0L)
            it.seekTo(target)
        }
        showControls()
    }

    private fun showControls() {
        topBar.visibility = View.VISIBLE
        bottomBar.visibility = View.VISIBLE
        handler.removeCallbacks(hideControlsRunnable)
        handler.postDelayed(hideControlsRunnable, 4500)
    }

    override fun onCustomCommand(cmd: String): Boolean {
        return when (cmd) {
            "play_pause", "enter" -> { togglePlayPause(); true }
            "seek_back", "left" -> { seekBy(-15_000L); true }
            "seek_fwd", "right" -> { seekBy(15_000L); true }
            "full" -> {
                if (topBar.visibility == View.VISIBLE) {
                    topBar.visibility = View.GONE
                    bottomBar.visibility = View.GONE
                } else {
                    showControls()
                }
                true
            }
            else -> false
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_SPACE -> {
                togglePlayPause(); return true
            }
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_MEDIA_REWIND -> {
                seekBy(-15_000L); return true
            }
            KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> {
                seekBy(15_000L); return true
            }
        }
        showControls()
        return super.onKeyDown(keyCode, event)
    }

    private fun fmtMs(ms: Long): String {
        val sec = (ms / 1000).toInt()
        val m = sec / 60
        val s = sec % 60
        val h = m / 60
        val rm = m % 60
        return if (h > 0) "%d:%02d:%02d".format(h, rm, s) else "%02d:%02d".format(rm, s)
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        player?.release()
        player = null
        super.onDestroy()
    }
}
