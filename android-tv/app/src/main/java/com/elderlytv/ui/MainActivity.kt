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
    private lateinit var tvDduanBadge: TextView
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
        tvDduanBadge = findViewById(R.id.tvDduanBadge)
        tvCustomCount = findViewById(R.id.tvCustomCount)
        ivQr = findViewById(R.id.ivQr)
        tvRemoteUrl = findViewById(R.id.tvRemoteUrl)
        appDock = findViewById(R.id.appDock)

        findViewById<android.view.View>(R.id.cardLive).setOnClickListener {
            startActivity(Intent(this, LiveActivity::class.java))
        }
        findViewById<android.view.View>(R.id.cardDduan).setOnClickListener {
            startActivity(Intent(this, DduanActivity::class.java))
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
        val pm = packageManager
        val addedPkgs = mutableSetOf<String>()

        // 1. Priority known media/TV apps first
        val knownApps = listOf(
            "com.ktcp.video" to "騰訊視頻",
            "com.cibn.tv" to "優酷視頻",
            "com.youku.tv" to "優酷視頻",
            "com.luna.music" to "汽水音樂",
            "com.ss.android.ugc.aweme.tv" to "抖音 TV",
            "com.dangbei.dbmusic" to "當貝音樂",
            "com.netease.cloudmusic.tv" to "網易雲音樂",
            "com.tencent.qqmusictv" to "QQ 音樂",
            "org.xbmc.kodi" to "Kodi",
            "com.dangbeimarket" to "當貝市場",
            "com.dangbei.zhushou" to "當貝助手"
        )
        for ((pkg, label) in knownApps) {
            val launch = pm.getLaunchIntentForPackage(pkg) ?: pm.getLeanbackLaunchIntentForPackage(pkg) ?: continue
            if (addedPkgs.add(pkg)) addDockButton(label, launch)
        }

        // 2. Auto-discover any other user-installed apps (e.g. newly installed music/video apps)
        val mainIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val leanbackIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER)
        val resolved = (pm.queryIntentActivities(mainIntent, 0) + pm.queryIntentActivities(leanbackIntent, 0))
            .distinctBy { it.activityInfo.packageName }

        for (ri in resolved) {
            val pkg = ri.activityInfo.packageName
            if (pkg == packageName || pkg in addedPkgs) continue
            if (pkg.startsWith("com.android.") || pkg.startsWith("com.coocaa.") ||
                pkg.startsWith("com.tianci.") || pkg.startsWith("com.skyworth.") ||
                pkg.startsWith("com.droidlogic") || pkg == "android"
            ) continue
            val launch = pm.getLaunchIntentForPackage(pkg) ?: pm.getLeanbackLaunchIntentForPackage(pkg) ?: continue
            val label = ri.loadLabel(pm)?.toString()?.takeIf { it.isNotBlank() } ?: pkg
            addedPkgs.add(pkg)
            addDockButton(label, launch)
        }
    }

    private fun addDockButton(label: String, launch: Intent) {
        val btn = TextView(this).apply {
            text = label
            textSize = 18f
            setTextColor(0xFFF7F8FA.toInt())
            setBackgroundResource(R.drawable.bg_button)
            isFocusable = true
            isFocusableInTouchMode = true
            isClickable = true
            setPadding(26, 12, 26, 12)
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

    override fun onResume() {
        super.onResume()
        populateAppDock()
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
        tvLiveBadge.text = if (chCount > 0) "🟢 $chCount 個可播頻道" else "● 點擊載入或用手機新增直播源"
        val dduanHost = App.instance.dduanApi.activeDomain.removePrefix("https://").removePrefix("http://")
        tvDduanBadge.text = "🟢 $dduanHost"
        val customCount = store.getCustomVideos().size
        tvCustomCount.text = "🔥 $customCount 部自定義影片"
    }

    private fun updateClock() {
        val cal = Calendar.getInstance()
        val hour = cal.get(Calendar.HOUR_OF_DAY)
        tvAmPm.text = when (hour) {
            in 0..5 -> "🦉 夜貓模式"
            in 6..11 -> "☀️ 早安"
            in 12..13 -> "🌤️ 午安"
            in 14..17 -> "✨ 下午好"
            else -> "🌙 晚上好"
        }
        val min = cal.get(Calendar.MINUTE)
        tvClock.text = "%02d:%02d".format(hour, min)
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
