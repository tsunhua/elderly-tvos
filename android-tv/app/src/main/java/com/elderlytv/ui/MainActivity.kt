package com.elderlytv.ui

import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.elderlytv.App
import com.elderlytv.R
import com.elderlytv.server.QrGenerator
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

class MainActivity : BaseTvActivity() {

    override val screenName = "home"
    override val screenTitle = "主頁"

    private lateinit var tvAmPm: TextView
    private lateinit var tvClock: TextView
    private lateinit var tvDate: TextView
    private lateinit var tvLiveBadge: TextView
    private lateinit var tvCustomCount: TextView
    private lateinit var ivQr: ImageView
    private lateinit var tvRemoteUrl: TextView
    private lateinit var appDock: LinearLayout

    private val handler = Handler(Looper.getMainLooper())
    private var lastQrUrl = ""

    private val tickRunnable = object : Runnable {
        override fun run() {
            updateClock()
            updateQrIfNeeded()
            handler.postDelayed(this, 5000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        tvAmPm = findViewById(R.id.tvAmPm)
        tvClock = findViewById(R.id.tvClock)
        tvDate = findViewById(R.id.tvDate)
        tvLiveBadge = findViewById(R.id.tvLiveBadge)
        tvCustomCount = findViewById(R.id.tvCustomCount)
        ivQr = findViewById(R.id.ivQr)
        tvRemoteUrl = findViewById(R.id.tvRemoteUrl)
        appDock = findViewById(R.id.appDock)

        findViewById<android.view.View>(R.id.cardLive).setOnClickListener {
            startActivity(Intent(this, LiveActivity::class.java))
        }
        findViewById<android.view.View>(R.id.cardBili).setOnClickListener {
            startActivity(Intent(this, BiliActivity::class.java))
        }
        findViewById<android.view.View>(R.id.cardCustom).setOnClickListener {
            startActivity(Intent(this, BiliActivity::class.java).apply {
                putExtra("open_custom", true)
            })
        }
        findViewById<android.view.View>(R.id.btnSettings).setOnClickListener {
            try {
                startActivity(Intent(Settings.ACTION_SETTINGS))
            } catch (_: Exception) {
            }
        }

        populateAppDock()
        findViewById<android.view.View>(R.id.cardLive).requestFocus()
    }

    private fun populateAppDock() {
        appDock.removeAllViews()
        val knownApps = listOf(
            "com.ktcp.video" to "騰訊視頻",
            "com.cibn.tv" to "優酷視頻",
            "com.youku.tv" to "優酷視頻",
            "com.dangbei.dbmusic" to "當貝音樂",
            "org.xbmc.kodi" to "Kodi",
            "com.dangbeimarket" to "當貝市場",
            "com.dangbei.zhushou" to "當貝助手"
        )
        val pm = packageManager
        val addedLabels = mutableSetOf<String>()
        for ((pkg, label) in knownApps) {
            if (label in addedLabels) continue
            val launch = pm.getLaunchIntentForPackage(pkg) ?: pm.getLeanbackLaunchIntentForPackage(pkg) ?: continue
            addedLabels.add(label)
            val btn = TextView(this).apply {
                text = label
                textSize = 18f
                setTextColor(0xFFF7F8FA.toInt())
                setBackgroundResource(R.drawable.bg_button)
                isFocusable = true
                isClickable = true
                setPadding(28, 12, 28, 12)
                val lp = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
                lp.marginEnd = 12
                layoutParams = lp
                setOnClickListener {
                    try {
                        startActivity(launch)
                    } catch (_: Exception) {
                    }
                }
            }
            appDock.addView(btn)
        }
    }

    override fun onResume() {
        super.onResume()
        updateClock()
        updateCounts()
        updateQrIfNeeded()
        handler.postDelayed(tickRunnable, 5000)
    }

    override fun onPause() {
        handler.removeCallbacks(tickRunnable)
        super.onPause()
    }

    override fun onConfigUpdated() {
        updateCounts()
    }

    private fun updateCounts() {
        val store = App.instance.configStore
        val chCount = store.getAllChannels().size
        tvLiveBadge.text = if (chCount > 0) "● 已載入 $chCount 個頻道" else "● 點擊載入或用手機新增直播源"
        val customCount = store.getCustomVideos().size
        tvCustomCount.text = "⭐ $customCount 部自定義影片"
    }

    private fun updateClock() {
        val cal = Calendar.getInstance()
        val hour = cal.get(Calendar.HOUR_OF_DAY)
        tvAmPm.text = when (hour) {
            in 0..5 -> "凌晨"
            in 6..11 -> "上午"
            in 12..13 -> "中午"
            in 14..17 -> "下午"
            else -> "晚上"
        }
        val h12 = if (hour % 12 == 0) 12 else hour % 12
        val min = cal.get(Calendar.MINUTE)
        tvClock.text = "%d:%02d".format(h12, min)
        val df = SimpleDateFormat("M月d日 EEEE", Locale.TRADITIONAL_CHINESE)
        tvDate.text = df.format(Date())
    }

    private fun updateQrIfNeeded() {
        val url = App.instance.remoteServer.getRemoteUrl()
        if (url.isEmpty()) {
            tvRemoteUrl.text = "請先連接 Wi-Fi 或網路線"
            return
        }
        tvRemoteUrl.text = url
        if (url != lastQrUrl) {
            lastQrUrl = url
            QrGenerator.generate(url, 360)?.let { ivQr.setImageBitmap(it) }
        }
    }
}
