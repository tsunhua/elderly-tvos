package com.elderlytv.ui

import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.LinearLayout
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
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.elderlytv.App
import com.elderlytv.R
import com.elderlytv.data.LiveChannel
import com.elderlytv.server.RemoteBus

class LiveActivity : BaseTvActivity() {

    override val screenName = "live"
    override val screenTitle: String get() = currentChannel?.name ?: "電視直播"

    private lateinit var playerView: PlayerView
    private lateinit var tvStatus: TextView
    private lateinit var sidebar: View
    private lateinit var groupBar: LinearLayout
    private lateinit var rvChannels: RecyclerView
    private lateinit var tvOsd: TextView

    private var player: ExoPlayer? = null
    private var allChannels: List<LiveChannel> = emptyList()
    private var groups: List<String> = emptyList()
    private var currentGroupIdx = 0
    private var currentList: List<LiveChannel> = emptyList()
    private var currentChannel: LiveChannel? = null

    private val handler = Handler(Looper.getMainLooper())
    private val hideSidebarRunnable = Runnable {
        if (currentChannel != null) sidebar.visibility = View.GONE
    }
    private val hideOsdRunnable = Runnable { tvOsd.visibility = View.GONE }

    private val adapter = ChannelAdapter { ch ->
        playChannel(ch)
        scheduleHideSidebar()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(R.layout.activity_live)

        playerView = findViewById(R.id.playerView)
        tvStatus = findViewById(R.id.tvLiveStatus)
        sidebar = findViewById(R.id.sidebar)
        groupBar = findViewById(R.id.groupBar)
        rvChannels = findViewById(R.id.rvChannels)
        tvOsd = findViewById(R.id.tvOsd)

        rvChannels.layoutManager = LinearLayoutManager(this)
        rvChannels.adapter = adapter

        findViewById<View>(R.id.btnBackLive).setOnClickListener { finish() }
        findViewById<View>(R.id.btnRefreshLive).setOnClickListener { refreshSources() }
        playerView.setOnClickListener { toggleSidebar() }

        loadChannelsFromStore(autoPlay = true)
        handleIncomingIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    private fun handleIncomingIntent(intent: Intent?) {
        val url = intent?.getStringExtra("play_url") ?: return
        val name = intent.getStringExtra("play_name") ?: "直播頻道"
        val group = intent.getStringExtra("play_group") ?: "直播"
        val ref = intent.getStringExtra("play_ref") ?: ""
        playChannel(LiveChannel(name, group, url, ref))
        sidebar.visibility = View.GONE
    }

    override fun onConfigUpdated() {
        loadChannelsFromStore(autoPlay = currentChannel == null)
    }

    private fun refreshSources() {
        tvStatus.text = "正在更新直播源…"
        tvStatus.visibility = View.VISIBLE
        Thread {
            val (_, msg) = App.instance.configStore.refreshRemoteChannels()
            runOnUiThread {
                showOsd(msg)
                loadChannelsFromStore(autoPlay = currentChannel == null)
            }
        }.start()
    }

    private fun loadChannelsFromStore(autoPlay: Boolean) {
        allChannels = App.instance.configStore.getAllChannels()
        if (allChannels.isEmpty()) {
            tvStatus.text = "尚無頻道，請用手機掃碼新增直播源或點「刷新」"
            tvStatus.visibility = View.VISIBLE
            groups = emptyList()
            currentList = emptyList()
            renderGroups()
            adapter.submit(emptyList(), null)
            return
        }

        groups = allChannels.map { it.group }.distinct()
        if (currentGroupIdx >= groups.size) currentGroupIdx = 0
        selectGroup(currentGroupIdx)

        if (autoPlay && currentList.isNotEmpty() && currentChannel == null) {
            playChannel(currentList[0])
            scheduleHideSidebar()
        }
    }

    private fun renderGroups() {
        groupBar.removeAllViews()
        var selectedView: View? = null
        for ((idx, g) in groups.withIndex()) {
            val count = allChannels.count { it.group == g }
            val chip = TextView(this).apply {
                text = "$g ($count)"
                textSize = 15f
                setTextColor(0xFFF7F8FA.toInt())
                setBackgroundResource(R.drawable.bg_button)
                isFocusable = true
                isFocusableInTouchMode = true
                isClickable = true
                isSelected = idx == currentGroupIdx
                nextFocusRightId = R.id.rvChannels
                setPadding(18, 12, 18, 12)
                val lp = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
                lp.bottomMargin = 8
                layoutParams = lp
                setOnClickListener {
                    selectGroup(idx)
                    rvChannels.post { rvChannels.getChildAt(0)?.requestFocus() }
                }
            }
            if (idx == currentGroupIdx) selectedView = chip
            groupBar.addView(chip)
        }
        if (currentFocus == null) selectedView?.requestFocus()
    }

    private fun selectGroup(idx: Int) {
        if (groups.isEmpty()) return
        currentGroupIdx = idx.coerceIn(0, groups.lastIndex)
        val g = groups[currentGroupIdx]
        currentList = allChannels.filter { it.group == g }
        renderGroups()
        adapter.submit(currentList, currentChannel?.url)
    }

    @OptIn(UnstableApi::class)
    private fun playChannel(ch: LiveChannel, urlIndex: Int = 0) {
        val urls = listOf(ch.url) + ch.backupUrls
        val activeUrl = urls.getOrNull(urlIndex) ?: ch.url
        currentChannel = ch
        RemoteBus.currentTitle = ch.name
        adapter.submit(currentList, ch.url)
        showOsd("${ch.group} · ${ch.name}")
        tvStatus.text = if (urlIndex == 0) "正在載入 ${ch.name}…" else "切換備用源 ${ch.name}…"
        tvStatus.visibility = View.VISIBLE

        releasePlayer()

        val dsFactory = OkHttpDataSource.Factory(App.instance.httpClient).apply {
            setUserAgent("Mozilla/5.0 (Linux; Android TV) ElderlyTV/1.0")
            if (ch.referer.isNotBlank()) {
                setDefaultRequestProperties(mapOf("Referer" to ch.referer))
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
                    else -> Unit
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                if (urlIndex + 1 < urls.size) {
                    playChannel(ch, urlIndex + 1)
                } else {
                    tvStatus.text = "無法播放 ${ch.name}（${error.errorCodeName}）\n按上下鍵切換其他頻道"
                    tvStatus.visibility = View.VISIBLE
                }
            }
        })

        player = exo
        playerView.player = exo
        exo.setMediaItem(MediaItem.fromUri(activeUrl))
        exo.prepare()
        exo.playWhenReady = true
    }

    private fun stepChannel(delta: Int) {
        if (allChannels.isEmpty()) return
        val curIdx = allChannels.indexOfFirst { it.url == currentChannel?.url }
        val nextIdx = if (curIdx < 0) 0 else (curIdx + delta + allChannels.size) % allChannels.size
        val next = allChannels[nextIdx]
        val gIdx = groups.indexOf(next.group)
        if (gIdx >= 0 && gIdx != currentGroupIdx) selectGroup(gIdx)
        playChannel(next)
    }

    private fun toggleSidebar() {
        if (sidebar.visibility == View.VISIBLE) {
            sidebar.visibility = View.GONE
            handler.removeCallbacks(hideSidebarRunnable)
        } else {
            sidebar.visibility = View.VISIBLE
            rvChannels.requestFocus()
            scheduleHideSidebar()
        }
    }

    private fun scheduleHideSidebar() {
        handler.removeCallbacks(hideSidebarRunnable)
        handler.postDelayed(hideSidebarRunnable, 8000)
    }

    private fun showOsd(text: String) {
        tvOsd.text = text
        tvOsd.visibility = View.VISIBLE
        handler.removeCallbacks(hideOsdRunnable)
        handler.postDelayed(hideOsdRunnable, 3500)
    }

    override fun onCustomCommand(cmd: String): Boolean {
        return when (cmd) {
            "ch_prev" -> { stepChannel(-1); true }
            "ch_next" -> { stepChannel(1); true }
            "full" -> { toggleSidebar(); true }
            "play_pause" -> {
                player?.let { it.playWhenReady = !it.playWhenReady }
                true
            }
            "up" -> {
                if (sidebar.visibility != View.VISIBLE) {
                    stepChannel(-1); true
                } else {
                    scheduleHideSidebar(); false
                }
            }
            "down" -> {
                if (sidebar.visibility != View.VISIBLE) {
                    stepChannel(1); true
                } else {
                    scheduleHideSidebar(); false
                }
            }
            "enter" -> {
                if (sidebar.visibility != View.VISIBLE) {
                    toggleSidebar(); true
                } else false
            }
            "back" -> {
                if (sidebar.visibility == View.VISIBLE && currentChannel != null) {
                    sidebar.visibility = View.GONE; true
                } else false
            }
            else -> false
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (sidebar.visibility != View.VISIBLE) {
            when (keyCode) {
                KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_CHANNEL_UP -> {
                    stepChannel(-1); return true
                }
                KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_CHANNEL_DOWN -> {
                    stepChannel(1); return true
                }
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_DPAD_LEFT -> {
                    toggleSidebar(); return true
                }
            }
        } else {
            scheduleHideSidebar()
            if (keyCode == KeyEvent.KEYCODE_BACK && currentChannel != null) {
                sidebar.visibility = View.GONE
                return true
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    private fun releasePlayer() {
        player?.release()
        player = null
        playerView.player = null
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        releasePlayer()
        super.onDestroy()
    }

    private class ChannelAdapter(
        private val onClick: (LiveChannel) -> Unit
    ) : RecyclerView.Adapter<ChannelAdapter.VH>() {

        private var items: List<LiveChannel> = emptyList()
        private var playingUrl: String? = null

        fun submit(list: List<LiveChannel>, activeUrl: String?) {
            items = list
            playingUrl = activeUrl
            notifyDataSetChanged()
        }

        class VH(v: View) : RecyclerView.ViewHolder(v) {
            val tvName: TextView = v.findViewById(R.id.tvChannelName)
            val tvTag: TextView = v.findViewById(R.id.tvChannelTag)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val v = LayoutInflater.from(parent.context).inflate(R.layout.item_channel, parent, false)
            return VH(v)
        }

        override fun getItemCount(): Int = items.size

        override fun onBindViewHolder(holder: VH, position: Int) {
            val ch = items[position]
            holder.tvName.text = ch.name
            val isPlaying = ch.url == playingUrl
            holder.itemView.isSelected = isPlaying
            holder.tvTag.text = when {
                isPlaying -> "▶ 播放中"
                ch.custom -> "自定義"
                else -> ""
            }
            holder.itemView.setOnClickListener { onClick(ch) }
        }
    }
}
