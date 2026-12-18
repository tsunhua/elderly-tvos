package com.elderlytv.ui

import android.content.Intent
import android.os.Bundle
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
import com.elderlytv.data.BiliApi
import com.elderlytv.data.BiliCategory
import com.elderlytv.data.BiliVideo
import com.elderlytv.data.CustomVideo

class BiliActivity : BaseTvActivity() {

    override val screenName = "bili"
    override val screenTitle = "哔哩哔哩"

    private lateinit var catBar: LinearLayout
    private lateinit var rvVideos: RecyclerView
    private lateinit var tvStatus: TextView
    private lateinit var etSearch: EditText

    private var categories: List<BiliCategory> = emptyList()
    private var selectedCatId: String = "" // "__custom__" for custom videos
    private var loadSeq = 0

    private data class DisplayItem(
        val title: String,
        val author: String,
        val dur: String,
        val cover: String,
        val type: String, // "bili" or "url"
        val target: String, // bvid or url
        val cid: Long = 0L
    )

    private val adapter = VideoAdapter { item ->
        if (item.type == "bili") {
            openBiliPlayer(item.target, item.title, item.cid)
        } else {
            openUrlPlayer(item.target, item.title)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_bili)

        catBar = findViewById(R.id.catBar)
        rvVideos = findViewById(R.id.rvVideos)
        tvStatus = findViewById(R.id.tvBiliStatus)
        etSearch = findViewById(R.id.etSearch)

        rvVideos.layoutManager = GridLayoutManager(this, 3)
        rvVideos.adapter = adapter

        findViewById<View>(R.id.btnBackBili).setOnClickListener { finish() }
        findViewById<View>(R.id.btnSearch).setOnClickListener { runSearch(etSearch.text.toString()) }
        etSearch.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                runSearch(etSearch.text.toString())
                true
            } else false
        }

        val openCustom = intent.getBooleanExtra("open_custom", false)
        val searchQ = intent.getStringExtra("search_query")

        reloadCategories()
        when {
            !searchQ.isNullOrBlank() -> {
                etSearch.setText(searchQ)
                runSearch(searchQ)
            }
            openCustom -> selectCustomTab()
            categories.isNotEmpty() -> selectCategory(categories[0])
            else -> selectCustomTab()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        val q = intent.getStringExtra("search_query")
        if (!q.isNullOrBlank()) {
            etSearch.setText(q)
            runSearch(q)
        }
    }

    override fun onConfigUpdated() {
        reloadCategories()
        if (selectedCatId == "__custom__") {
            selectCustomTab()
        }
    }

    private fun reloadCategories() {
        categories = App.instance.configStore.getBiliCategories()
        renderCatBar()
    }

    private fun renderCatBar() {
        catBar.removeAllViews()
        var selectedChip: View? = null
        val c0 = addChip("⭐ 我的收藏", "__custom__") { selectCustomTab() }
        if (selectedCatId == "__custom__") selectedChip = c0
        for (cat in categories) {
            val c = addChip(cat.name, cat.id) { selectCategory(cat) }
            if (selectedCatId == cat.id) selectedChip = c
        }
        selectedChip?.requestFocus()
    }

    private fun addChip(label: String, id: String, onClick: () -> Unit): TextView {
        val tv = TextView(this).apply {
            text = label
            textSize = 18f
            setTextColor(0xFFF7F8FA.toInt())
            setBackgroundResource(R.drawable.bg_button)
            isFocusable = true
            isFocusableInTouchMode = true
            isClickable = true
            isSelected = id == selectedCatId
            nextFocusDownId = R.id.rvVideos
            setPadding(28, 12, 28, 12)
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            lp.marginEnd = 12
            layoutParams = lp
            setOnClickListener { onClick() }
        }
        catBar.addView(tv)
        return tv
    }

    private fun selectCustomTab() {
        selectedCatId = "__custom__"
        renderCatBar()
        val saved: List<CustomVideo> = App.instance.configStore.getCustomVideos()
        if (saved.isEmpty()) {
            adapter.submit(emptyList())
            tvStatus.text = "尚無自定義收藏影片\n用手機掃碼主頁 QR Code →「B站 / 影片」貼入 BV 號或連結即可加入"
            tvStatus.visibility = View.VISIBLE
        } else {
            tvStatus.visibility = View.GONE
            adapter.submit(saved.map { v ->
                DisplayItem(
                    title = v.title,
                    author = v.author.ifBlank { if (v.type == "bili") "B站自定義" else "自定義直鏈" },
                    dur = if (v.type == "bili") "B站" else "直鏈",
                    cover = v.cover,
                    type = v.type,
                    target = v.target
                )
            })
        }
    }

    private fun selectCategory(cat: BiliCategory) {
        selectedCatId = cat.id
        renderCatBar()
        fetchBili(cat.keyword)
    }

    private fun runSearch(query: String) {
        val q = query.trim()
        if (q.isEmpty()) return
        selectedCatId = ""
        renderCatBar()
        fetchBili(q)
    }

    private fun fetchBili(keyword: String) {
        val seq = ++loadSeq
        tvStatus.text = "正在載入「$keyword」…"
        tvStatus.visibility = View.VISIBLE
        adapter.submit(emptyList())

        Thread {
            val list: List<BiliVideo> = try {
                App.instance.biliApi.search(keyword, 1)
            } catch (_: Exception) {
                emptyList()
            }
            runOnUiThread {
                if (seq != loadSeq) return@runOnUiThread
                if (list.isEmpty()) {
                    tvStatus.text = "暫時載入不到影片，請檢查網路或換一個分類"
                    tvStatus.visibility = View.VISIBLE
                } else {
                    tvStatus.visibility = View.GONE
                    adapter.submit(list.map { v ->
                        DisplayItem(v.title, v.author, v.dur, v.pic, "bili", v.bvid, v.cid)
                    })
                }
            }
        }.start()
    }

    private class VideoAdapter(
        private val onClick: (DisplayItem) -> Unit
    ) : RecyclerView.Adapter<VideoAdapter.VH>() {

        private var items: List<DisplayItem> = emptyList()

        fun submit(list: List<DisplayItem>) {
            items = list
            notifyDataSetChanged()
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
            holder.tvAuthor.text = item.author
            holder.tvDur.text = item.dur
            holder.tvDur.visibility = if (item.dur.isBlank()) View.GONE else View.VISIBLE
            if (item.cover.isNotBlank()) {
                holder.ivCover.load(item.cover) {
                    crossfade(true)
                    addHeader("Referer", BiliApi.REFERER)
                    addHeader("User-Agent", BiliApi.USER_AGENT)
                }
            } else {
                holder.ivCover.setImageDrawable(null)
            }
            holder.itemView.setOnClickListener { onClick(item) }
        }
    }
}
