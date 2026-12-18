package com.elderlytv.ui

import android.os.Bundle
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil.load
import com.elderlytv.App
import com.elderlytv.R
import com.elderlytv.data.DduanApi
import com.elderlytv.data.DduanEpisode
import com.elderlytv.data.DduanItem
import com.elderlytv.data.DduanSource

class DduanActivity : BaseTvActivity() {

    override val screenName = "dduan"
    override val screenTitle = "低端影視"

    private lateinit var catBar: LinearLayout
    private lateinit var rvDduan: RecyclerView
    private lateinit var tvStatus: TextView
    private lateinit var tvDomainStatus: TextView
    private lateinit var etSearch: EditText

    private lateinit var epOverlay: View
    private lateinit var tvEpTitle: TextView
    private lateinit var sourceBar: LinearLayout
    private lateinit var rvEpisodes: RecyclerView

    private val categories = listOf(
        "/" to "🔥 最新推薦",
        "/movie" to "🎬 電影",
        "/series" to "📺 劇集",
        "/variety" to "😂 綜藝",
        "/anime" to "⚡ 動漫"
    )
    private var selectedCatPath = "/movie"
    private var loadSeq = 0
    private var currentPage = 1
    private var isLoadingMore = false
    private var hasMore = true
    private var isSearchMode = false

    private var activeMovieTitle = ""
    private var activeSources: List<DduanSource> = emptyList()
    private var activeSourceIdx = 0

    private val movieAdapter = MovieAdapter { item -> openMovie(item) }
    private val epAdapter = EpisodeAdapter { ep ->
        epOverlay.visibility = View.GONE
        val ref = "${App.instance.dduanApi.activeDomain}/"
        openUrlPlayer(ep.url, "$activeMovieTitle · ${ep.label}", ref)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_dduan)

        catBar = findViewById(R.id.dduanCatBar)
        rvDduan = findViewById(R.id.rvDduan)
        tvStatus = findViewById(R.id.tvDduanStatus)
        tvDomainStatus = findViewById(R.id.tvDomainStatus)
        etSearch = findViewById(R.id.etDduanSearch)
        epOverlay = findViewById(R.id.epOverlay)
        tvEpTitle = findViewById(R.id.tvEpTitle)
        sourceBar = findViewById(R.id.sourceBar)
        rvEpisodes = findViewById(R.id.rvEpisodes)

        val gridLm = GridLayoutManager(this, 4)
        rvDduan.layoutManager = gridLm
        rvDduan.adapter = movieAdapter
        rvDduan.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(rv: RecyclerView, dx: Int, dy: Int) {
                if (dy <= 0 || isLoadingMore || !hasMore || isSearchMode) return
                val total = gridLm.itemCount
                val last = gridLm.findLastVisibleItemPosition()
                if (total > 0 && last >= total - 8) {
                    loadNextPage()
                }
            }
        })

        rvEpisodes.layoutManager = GridLayoutManager(this, 4)
        rvEpisodes.adapter = epAdapter

        findViewById<View>(R.id.btnBackDduan).setOnClickListener { finish() }
        findViewById<View>(R.id.btnCloseEp).setOnClickListener { epOverlay.visibility = View.GONE }
        findViewById<View>(R.id.btnDduanSearch).setOnClickListener { runSearch(etSearch.text.toString()) }
        findViewById<View>(R.id.btnCheckDomain).setOnClickListener { checkDomainsNow() }
        etSearch.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                runSearch(etSearch.text.toString()); true
            } else false
        }

        updateDomainBadge()
        renderCategories()
        loadCategory(selectedCatPath)
    }

    private fun updateDomainBadge() {
        val api = App.instance.dduanApi
        val host = api.activeDomain.removePrefix("https://").removePrefix("http://")
        val ms = if (api.activeLatencyMs > 0) " · ${api.activeLatencyMs}ms" else ""
        tvDomainStatus.text = "🟢 $host$ms"
    }

    private fun checkDomainsNow() {
        tvDomainStatus.text = "⏳ 正在檢測備用域名…"
        Thread {
            App.instance.dduanApi.clearCache()
            val statuses = App.instance.dduanApi.refreshDomains()
            val okCount = statuses.count { it.ok }
            runOnUiThread {
                val api = App.instance.dduanApi
                val host = api.activeDomain.removePrefix("https://").removePrefix("http://")
                tvDomainStatus.text = if (okCount > 0) "🟢 $host (${okCount}個可用)" else "🔴 暫無可用域名"
                loadCategory(selectedCatPath)
            }
        }.start()
    }

    private fun renderCategories() {
        catBar.removeAllViews()
        var selectedChip: View? = null
        for ((path, label) in categories) {
            val tv = TextView(this).apply {
                text = label
                textSize = 17f
                setTextColor(0xFFFFFFFF.toInt())
                setBackgroundResource(R.drawable.bg_button)
                isFocusable = true
                isFocusableInTouchMode = true
                isClickable = true
                isSelected = path == selectedCatPath
                nextFocusDownId = R.id.rvDduan
                setPadding(26, 11, 26, 11)
                val lp = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
                lp.marginEnd = 10
                layoutParams = lp
                setOnClickListener {
                    selectedCatPath = path
                    renderCategories()
                    loadCategory(path)
                }
            }
            if (path == selectedCatPath) selectedChip = tv
            catBar.addView(tv)
        }
        selectedChip?.requestFocus()
    }

    private fun loadCategory(path: String) {
        val seq = ++loadSeq
        isSearchMode = false
        currentPage = 1
        hasMore = true
        isLoadingMore = true
        tvStatus.text = "正在從低端影視載入…"
        tvStatus.visibility = View.VISIBLE
        movieAdapter.submit(emptyList())
        Thread {
            val items = App.instance.dduanApi.fetchList(path, 1)
            runOnUiThread {
                if (seq != loadSeq) return@runOnUiThread
                isLoadingMore = false
                updateDomainBadge()
                if (items.isEmpty()) {
                    hasMore = false
                    tvStatus.text = "載入失敗，請按「測域名」切換備用域名"
                    tvStatus.visibility = View.VISIBLE
                } else {
                    tvStatus.visibility = View.GONE
                    movieAdapter.submit(items)
                }
            }
        }.start()
    }

    private fun loadNextPage() {
        if (isLoadingMore || !hasMore || isSearchMode || selectedCatPath.isEmpty()) return
        isLoadingMore = true
        val seq = loadSeq
        val nextPage = currentPage + 1
        Thread {
            val more = App.instance.dduanApi.fetchList(selectedCatPath, nextPage)
            runOnUiThread {
                if (seq != loadSeq) return@runOnUiThread
                isLoadingMore = false
                if (more.isEmpty()) {
                    hasMore = false
                } else {
                    currentPage = nextPage
                    movieAdapter.append(more)
                }
            }
        }.start()
    }

    private fun runSearch(query: String) {
        val q = query.trim()
        if (q.isEmpty()) return
        val seq = ++loadSeq
        isSearchMode = true
        hasMore = false
        selectedCatPath = ""
        renderCategories()
        tvStatus.text = "搜尋「$q」中…"
        tvStatus.visibility = View.VISIBLE
        movieAdapter.submit(emptyList())
        Thread {
            val items = App.instance.dduanApi.search(q)
            runOnUiThread {
                if (seq != loadSeq) return@runOnUiThread
                if (items.isEmpty()) {
                    tvStatus.text = "沒有找到「$q」相關影片"
                    tvStatus.visibility = View.VISIBLE
                } else {
                    tvStatus.visibility = View.GONE
                    movieAdapter.submit(items)
                }
            }
        }.start()
    }

    private fun openMovie(item: DduanItem) {
        activeMovieTitle = item.title
        tvEpTitle.text = "${item.title}（載入播放源…）"
        sourceBar.removeAllViews()
        epAdapter.submit(emptyList())
        epOverlay.visibility = View.VISIBLE

        Thread {
            val sources = App.instance.dduanApi.fetchSources(item.path)
            // Pick the first playable source automatically
            var bestIdx = 0
            for ((i, s) in sources.withIndex()) {
                val firstUrl = s.episodes.firstOrNull()?.url ?: continue
                if (App.instance.dduanApi.isStreamPlayable(firstUrl)) {
                    bestIdx = i
                    break
                }
            }
            runOnUiThread {
                if (sources.isEmpty()) {
                    tvEpTitle.text = "${item.title}（暫無可用播放源）"
                    return@runOnUiThread
                }
                activeSources = sources
                activeSourceIdx = bestIdx
                // If single movie with 1 source and 1 episode, play immediately!
                if (sources.size == 1 && sources[0].episodes.size == 1) {
                    epOverlay.visibility = View.GONE
                    val ref = "${App.instance.dduanApi.activeDomain}/"
                    openUrlPlayer(sources[0].episodes[0].url, item.title, ref)
                } else {
                    tvEpTitle.text = item.title
                    renderSourcePicker()
                }
            }
        }.start()
    }

    private fun renderSourcePicker() {
        sourceBar.removeAllViews()
        for ((idx, src) in activeSources.withIndex()) {
            val chip = TextView(this).apply {
                text = "${src.name} (${src.episodes.size}集)"
                textSize = 16f
                setTextColor(0xFFFFFFFF.toInt())
                setBackgroundResource(R.drawable.bg_button)
                isFocusable = true
                isFocusableInTouchMode = true
                isClickable = true
                isSelected = idx == activeSourceIdx
                nextFocusDownId = R.id.rvEpisodes
                setPadding(22, 10, 22, 10)
                val lp = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
                lp.marginEnd = 10
                layoutParams = lp
                setOnClickListener {
                    activeSourceIdx = idx
                    renderSourcePicker()
                }
            }
            sourceBar.addView(chip)
        }
        val eps = activeSources.getOrNull(activeSourceIdx)?.episodes.orEmpty()
        epAdapter.submit(eps)
        rvEpisodes.post { rvEpisodes.getChildAt(0)?.requestFocus() }
    }

    override fun onCustomCommand(cmd: String): Boolean {
        if (cmd == "back" && epOverlay.visibility == View.VISIBLE) {
            epOverlay.visibility = View.GONE
            return true
        }
        return super.onCustomCommand(cmd)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BACK && epOverlay.visibility == View.VISIBLE) {
            epOverlay.visibility = View.GONE
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    private class MovieAdapter(
        private val onClick: (DduanItem) -> Unit
    ) : RecyclerView.Adapter<MovieAdapter.VH>() {

        private var items: MutableList<DduanItem> = mutableListOf()

        fun submit(list: List<DduanItem>) {
            items = list.toMutableList()
            notifyDataSetChanged()
        }

        fun append(more: List<DduanItem>) {
            val existing = items.map { it.path }.toHashSet()
            val fresh = more.filter { it.path !in existing }
            if (fresh.isEmpty()) return
            val start = items.size
            items.addAll(fresh)
            notifyItemRangeInserted(start, fresh.size)
        }

        class VH(v: View) : RecyclerView.ViewHolder(v) {
            val ivCover: ImageView = v.findViewById(R.id.ivCover)
            val tvDur: TextView = v.findViewById(R.id.tvDur)
            val tvTitle: TextView = v.findViewById(R.id.tvTitle)
            val tvAuthor: TextView = v.findViewById(R.id.tvAuthor)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val v = LayoutInflater.from(parent.context).inflate(R.layout.item_video, parent, false)
            return VH(v)
        }

        override fun getItemCount(): Int = items.size

        override fun onBindViewHolder(holder: VH, position: Int) {
            val item = items[position]
            holder.tvTitle.text = item.title
            holder.tvAuthor.text = "低端影視"
            holder.tvDur.visibility = View.GONE
            holder.ivCover.load(item.cover) {
                crossfade(true)
                addHeader("User-Agent", DduanApi.USER_AGENT)
            }
            holder.itemView.setOnClickListener { onClick(item) }
        }
    }

    private class EpisodeAdapter(
        private val onClick: (DduanEpisode) -> Unit
    ) : RecyclerView.Adapter<EpisodeAdapter.VH>() {

        private var items: List<DduanEpisode> = emptyList()

        fun submit(list: List<DduanEpisode>) {
            items = list
            notifyDataSetChanged()
        }

        class VH(val btn: TextView) : RecyclerView.ViewHolder(btn)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val tv = TextView(parent.context).apply {
                textSize = 17f
                setTextColor(0xFFFFFFFF.toInt())
                setBackgroundResource(R.drawable.bg_button)
                isFocusable = true
                isFocusableInTouchMode = true
                isClickable = true
                gravity = android.view.Gravity.CENTER
                setPadding(14, 16, 14, 16)
                val lp = RecyclerView.LayoutParams(
                    RecyclerView.LayoutParams.MATCH_PARENT,
                    RecyclerView.LayoutParams.WRAP_CONTENT
                )
                lp.setMargins(8, 8, 8, 8)
                layoutParams = lp
            }
            return VH(tv)
        }

        override fun getItemCount(): Int = items.size

        override fun onBindViewHolder(holder: VH, position: Int) {
            val ep = items[position]
            holder.btn.text = ep.label
            holder.btn.setOnClickListener { onClick(ep) }
        }
    }
}
