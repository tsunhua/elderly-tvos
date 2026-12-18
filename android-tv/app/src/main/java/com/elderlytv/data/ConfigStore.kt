package com.elderlytv.data

import android.content.Context
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

class ConfigStore(private val context: Context, private val http: OkHttpClient) {

    companion object {
        private const val GH_PROXY = "https://gh-proxy.com/https://raw.githubusercontent.com/"
        private const val IPTV_ORG = "https://iptv-org.github.io/iptv/"
        private const val REFRESH_INTERVAL_MS = 12L * 60 * 60 * 1000L // 12 hours

        private val BLOCK_REGEX = Regex(
            "cctv|cetv|央视|央視|中央电视|中央電視|中国教育电视台",
            RegexOption.IGNORE_CASE
        )
        private val SHOP_REGEX = Regex(
            "购物|購物|shop|qvc|gstv|tvsn|ショッピング|ショップ|ジャパネット|쇼핑|홈쇼핑|home\\s*mall|剁手",
            RegexOption.IGNORE_CASE
        )
        private val BRACKET_REGEX = Regex("""\s*[\(\[].*?[\)\]]""")
        private val NORM_REGEX = Regex("""[\s\-_]|高清|超清|标清|標清|HD|频道|頻道""", RegexOption.IGNORE_CASE)
        private val CJK_REGEX = Regex("""[\u4e00-\u9fff]""")
    }

    private val configFile = File(context.filesDir, "config.json")
    private val channelsFile = File(context.filesDir, "channels_cache.json")

    private val lock = Any()

    private var liveSources: MutableList<LiveSource> = mutableListOf()
    private var customChannelsText: String = ""
    private var biliCategories: MutableList<BiliCategory> = mutableListOf()
    private var customVideos: MutableList<CustomVideo> = mutableListOf()
    private var cachedRemoteChannels: MutableList<LiveChannel> = mutableListOf()
    private var lastRefreshTime: Long = 0L

    init {
        load()
    }

    private fun defaultBiliCategories(): MutableList<BiliCategory> = mutableListOf(
        BiliCategory("hot", "🔥 熱門精選", "热门 精选 高能 必看"),
        BiliCategory("movie", "🎬 電影解說", "电影解说 高分电影 完整版"),
        BiliCategory("anime", "⚡ 動漫番劇", "动漫 新番 鬼畜 高燃混剪"),
        BiliCategory("game", "🎮 遊戲電競", "游戏 实况 电竞 攻略 集锦"),
        BiliCategory("tech", "💻 科技數碼", "科技 数码 评测 AI 硬件"),
        BiliCategory("variety", "😂 綜藝搞笑", "综艺 搞笑 沙雕 脱口秀"),
        BiliCategory("music", "🎵 音樂現場", "音乐 MV Live 现场 华语"),
        BiliCategory("vlog", "🍜 探店Vlog", "Vlog 探店 美食 旅行 日常"),
        BiliCategory("doc", "🌍 紀錄探索", "纪录片 人文 历史 宇宙 探索"),
        BiliCategory("sport", "🏀 體育健身", "NBA 足球 健身 体育 集锦")
    )

    private fun defaultLiveSources(): MutableList<LiveSource> = mutableListOf(
        LiveSource("yang-gather", "中文精選 (YanG Gather)", "${GH_PROXY}YanG-1989/m3u/main/Gather.m3u", true),
        LiveSource("aptv-cn", "中文直播 (APTV)", "${GH_PROXY}Kimentanm/aptv/master/m3u/iptv.m3u", true),
        LiveSource("iptv-cn", "中國大陸 (iptv-org)", "${IPTV_ORG}countries/cn.m3u", true),
        LiveSource("iptv-hk", "香港頻道 (iptv-org)", "${IPTV_ORG}countries/hk.m3u", true),
        LiveSource("iptv-tw", "台灣頻道 (iptv-org)", "${IPTV_ORG}countries/tw.m3u", true)
    )

    private fun load() = synchronized(lock) {
        if (configFile.exists()) {
            try {
                val root = JSONObject(configFile.readText(Charsets.UTF_8))
                customChannelsText = root.optString("customChannelsText", "")
                lastRefreshTime = root.optLong("lastRefreshTime", 0L)

                liveSources.clear()
                val sArr = root.optJSONArray("liveSources")
                if (sArr != null) {
                    for (i in 0 until sArr.length()) {
                        val o = sArr.getJSONObject(i)
                        liveSources.add(
                            LiveSource(
                                id = o.optString("id", UUID.randomUUID().toString()),
                                name = o.optString("name", "未命名訂閱"),
                                url = o.optString("url", ""),
                                enabled = o.optBoolean("enabled", true)
                            )
                        )
                    }
                }
                // Upgrade legacy single default source to the curated multi-source list
                if (liveSources.size == 1 && liveSources[0].id == "iptv-cn" &&
                    liveSources[0].url.contains("languages/zho.m3u")
                ) {
                    liveSources = defaultLiveSources()
                    saveLocked()
                }

                biliCategories.clear()
                val cArr = root.optJSONArray("biliCategories")
                if (cArr != null && cArr.length() > 0) {
                    for (i in 0 until cArr.length()) {
                        val o = cArr.getJSONObject(i)
                        biliCategories.add(
                            BiliCategory(
                                id = o.optString("id", UUID.randomUUID().toString()),
                                name = o.optString("name", ""),
                                keyword = o.optString("keyword", "")
                            )
                        )
                    }
                } else {
                    biliCategories = defaultBiliCategories()
                }

                // Upgrade old elderly default categories to youth categories automatically
                if (biliCategories.any { it.id == "opera" && it.name == "戲曲潮劇" } &&
                    biliCategories.any { it.id == "health" && it.name == "養生太極" }
                ) {
                    biliCategories = defaultBiliCategories()
                    saveLocked()
                }

                customVideos.clear()
                val vArr = root.optJSONArray("customVideos")
                if (vArr != null) {
                    for (i in 0 until vArr.length()) {
                        val o = vArr.getJSONObject(i)
                        customVideos.add(
                            CustomVideo(
                                id = o.optString("id", UUID.randomUUID().toString()),
                                title = o.optString("title", "自定義影片"),
                                type = o.optString("type", "bili"),
                                target = o.optString("target", ""),
                                cover = o.optString("cover", ""),
                                author = o.optString("author", "")
                            )
                        )
                    }
                }
            } catch (_: Exception) {
                liveSources = defaultLiveSources()
                biliCategories = defaultBiliCategories()
            }
        } else {
            liveSources = defaultLiveSources()
            biliCategories = defaultBiliCategories()
            saveLocked()
        }

        if (channelsFile.exists()) {
            try {
                val arr = JSONArray(channelsFile.readText(Charsets.UTF_8))
                cachedRemoteChannels.clear()
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    val backups = mutableListOf<String>()
                    val bArr = o.optJSONArray("backupUrls")
                    if (bArr != null) {
                        for (j in 0 until bArr.length()) {
                            bArr.optString(j).takeIf { it.isNotBlank() }?.let { backups.add(it) }
                        }
                    }
                    cachedRemoteChannels.add(
                        LiveChannel(
                            name = o.optString("name"),
                            group = o.optString("group", "綜合頻道"),
                            url = o.optString("url"),
                            referer = o.optString("referer", ""),
                            custom = false,
                            backupUrls = backups
                        )
                    )
                }
            } catch (_: Exception) {
            }
        }
    }

    private fun saveLocked() {
        val root = JSONObject()
        root.put("customChannelsText", customChannelsText)
        root.put("lastRefreshTime", lastRefreshTime)

        val sArr = JSONArray()
        for (s in liveSources) {
            sArr.put(JSONObject().apply {
                put("id", s.id)
                put("name", s.name)
                put("url", s.url)
                put("enabled", s.enabled)
            })
        }
        root.put("liveSources", sArr)

        val cArr = JSONArray()
        for (c in biliCategories) {
            cArr.put(JSONObject().apply {
                put("id", c.id)
                put("name", c.name)
                put("keyword", c.keyword)
            })
        }
        root.put("biliCategories", cArr)

        val vArr = JSONArray()
        for (v in customVideos) {
            vArr.put(JSONObject().apply {
                put("id", v.id)
                put("title", v.title)
                put("type", v.type)
                put("target", v.target)
                put("cover", v.cover)
                put("author", v.author)
            })
        }
        root.put("customVideos", vArr)

        configFile.writeText(root.toString(2), Charsets.UTF_8)
    }

    private fun saveChannelsCacheLocked() {
        val arr = JSONArray()
        for (ch in cachedRemoteChannels) {
            arr.put(JSONObject().apply {
                put("name", ch.name)
                put("group", ch.group)
                put("url", ch.url)
                put("referer", ch.referer)
                if (ch.backupUrls.isNotEmpty()) {
                    put("backupUrls", JSONArray(ch.backupUrls))
                }
            })
        }
        channelsFile.writeText(arr.toString(), Charsets.UTF_8)
    }

    fun getLiveSources(): List<LiveSource> = synchronized(lock) { liveSources.toList() }

    fun addLiveSource(name: String, url: String): LiveSource = synchronized(lock) {
        val src = LiveSource(UUID.randomUUID().toString(), name.ifBlank { "自定義訂閱" }, url.trim(), true)
        liveSources.add(0, src)
        saveLocked()
        src
    }

    fun deleteLiveSource(id: String) = synchronized(lock) {
        liveSources.removeAll { it.id == id }
        saveLocked()
    }

    fun toggleLiveSource(id: String) = synchronized(lock) {
        val idx = liveSources.indexOfFirst { it.id == id }
        if (idx >= 0) {
            val s = liveSources[idx]
            liveSources[idx] = s.copy(enabled = !s.enabled)
            saveLocked()
        }
    }

    fun getCustomChannelsText(): String = synchronized(lock) { customChannelsText }

    fun setCustomChannelsText(text: String) = synchronized(lock) {
        customChannelsText = text
        saveLocked()
    }

    fun getAllChannels(): List<LiveChannel> = synchronized(lock) {
        val custom = PlaylistParser.parse(customChannelsText, defaultGroup = "我的自定義", isCustom = true)
        custom + cachedRemoteChannels
    }

    fun isRefreshStale(): Boolean = synchronized(lock) {
        cachedRemoteChannels.isEmpty() || (System.currentTimeMillis() - lastRefreshTime) >= REFRESH_INTERVAL_MS
    }

    private fun classifyGroup(rawGroup: String, name: String): String {
        val s = "$rawGroup $name".lowercase()
        return when {
            listOf("广东", "廣東", "珠江", "南方", "广州", "廣州", "深圳", "汕头", "汕頭", "潮州", "guangdong", "guangzhou", "shenzhen").any { it in s } -> "廣東頻道"
            "卫视" in s || "衛視" in s -> "衛視頻道"
            listOf("港", "澳", "台", "凤凰", "鳳凰", "翡翠", "明珠", "中天", "东森", "東森", "tvb", "hk", "tw").any { it in s } -> "港澳台"
            listOf("电影", "電影", "影院", "剧场", "劇場", "movie", "cinema").any { it in s } -> "電影頻道"
            listOf("少儿", "少兒", "卡通", "动画", "動畫", "动漫", "動漫", "kids", "anim").any { it in s } -> "少兒頻道"
            listOf("体育", "體育", "sport").any { it in s } -> "體育頻道"
            else -> "綜合頻道"
        }
    }

    private fun groupRank(group: String): Int = when (group) {
        "廣東頻道" -> 0
        "衛視頻道" -> 1
        "港澳台" -> 2
        "電影頻道" -> 3
        "少兒頻道" -> 4
        "體育頻道" -> 5
        "綜合頻道" -> 6
        else -> 7
    }

    private val probeClient: OkHttpClient by lazy {
        TlsCompat.apply(
            OkHttpClient.Builder()
                .connectTimeout(4, java.util.concurrent.TimeUnit.SECONDS)
                .readTimeout(4, java.util.concurrent.TimeUnit.SECONDS)
                .followRedirects(true)
        ).build()
    }

    private fun isStreamAlive(url: String, referer: String): Boolean {
        return try {
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", "Mozilla/5.0 (Linux; Android TV) ElderlyTV/1.0")
                .apply { if (referer.isNotBlank()) header("Referer", referer) }
                .build()
            probeClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return false
                val ct = resp.header("Content-Type").orEmpty().lowercase()
                if (ct.contains("mpegurl") || ct.contains("video/") || ct.contains("octet-stream") || url.contains(".m3u8", true)) {
                    val buf = ByteArray(1024)
                    val n = resp.body?.byteStream()?.read(buf) ?: 0
                    if (n <= 0) return false
                    if (url.contains(".m3u8", true) || ct.contains("mpegurl") || ct.contains("text/")) {
                        val head = String(buf, 0, n, Charsets.UTF_8).trimStart()
                        return head.startsWith("#EXTM3U")
                    }
                    return true
                }
                false
            }
        } catch (_: Exception) {
            false
        }
    }

    fun refreshRemoteChannels(): Pair<Int, String> {
        val sources = getLiveSources().filter { it.enabled && it.url.isNotBlank() }
        val candidates = LinkedHashMap<String, MutableList<LiveChannel>>()
        val errors = mutableListOf<String>()

        for (src in sources) {
            try {
                val req = Request.Builder()
                    .url(src.url)
                    .header("User-Agent", "Mozilla/5.0 (Linux; Android TV) ElderlyTV/1.0")
                    .build()
                http.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        errors.add("${src.name}: HTTP ${resp.code}")
                    } else {
                        val body = resp.body?.string().orEmpty()
                        val list = PlaylistParser.parse(body, defaultGroup = src.name, isCustom = false)
                        for (ch in list) {
                            if (ch.url.contains("[")) continue
                            if (ch.group.contains("付费") || ch.group.contains("付費") || ch.group.contains("更新")) continue
                            if (SHOP_REGEX.containsMatchIn(ch.name) || SHOP_REGEX.containsMatchIn(ch.group)) continue
                            if (BLOCK_REGEX.containsMatchIn(ch.name) || BLOCK_REGEX.containsMatchIn(ch.group)) continue

                            val cleanName = BRACKET_REGEX.replace(ch.name, "").trim()
                            if (cleanName.isEmpty()) continue
                            val key = NORM_REGEX.replace(cleanName, "").uppercase().ifEmpty { cleanName }
                            val grp = classifyGroup(ch.group, cleanName)
                            val bucket = candidates.getOrPut(key) { mutableListOf() }
                            if (bucket.size < 3 && bucket.none { it.url == ch.url }) {
                                bucket.add(ch.copy(name = cleanName, group = grp))
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                errors.add("${src.name}: ${e.message ?: "連線失敗"}")
            }
        }

        // Probe candidates in parallel so dead/403/404 streams are filtered out (just like update_live.py)
        val pool = java.util.concurrent.Executors.newFixedThreadPool(12)
        val futures = candidates.values.map { bucket ->
            pool.submit(java.util.concurrent.Callable {
                val working = mutableListOf<LiveChannel>()
                for (c in bucket) {
                    if (isStreamAlive(c.url, c.referer)) {
                        working.add(c)
                        if (working.size >= 2) break
                    }
                }
                if (working.isEmpty()) null
                else working[0].copy(backupUrls = working.drop(1).map { it.url })
            })
        }
        val aliveList = mutableListOf<LiveChannel>()
        for (f in futures) {
            try {
                f.get()?.let { aliveList.add(it) }
            } catch (_: Exception) {
            }
        }
        pool.shutdown()

        val sorted = aliveList.sortedWith(
            compareBy<LiveChannel>(
                { groupRank(it.group) },
                { if (CJK_REGEX.containsMatchIn(it.name)) 0 else 1 },
                { it.name }
            )
        )

        synchronized(lock) {
            if (sorted.size >= 5 || sources.isEmpty() || cachedRemoteChannels.isEmpty()) {
                cachedRemoteChannels.clear()
                cachedRemoteChannels.addAll(sorted)
                lastRefreshTime = System.currentTimeMillis()
                saveChannelsCacheLocked()
                saveLocked()
            }
        }

        val total = getAllChannels().size
        val msg = if (errors.isEmpty()) {
            "已測速過濾並載入 $total 個可播頻道"
        } else {
            "已載入 $total 個可播頻道（部分來源失敗：${errors.joinToString("; ")}）"
        }
        return total to msg
    }

    fun getBiliCategories(): List<BiliCategory> = synchronized(lock) { biliCategories.toList() }

    fun addBiliCategory(name: String, keyword: String): BiliCategory = synchronized(lock) {
        val cat = BiliCategory(UUID.randomUUID().toString(), name.trim(), keyword.trim().ifEmpty { name.trim() })
        biliCategories.add(0, cat)
        saveLocked()
        cat
    }

    fun deleteBiliCategory(id: String) = synchronized(lock) {
        biliCategories.removeAll { it.id == id }
        if (biliCategories.isEmpty()) biliCategories = defaultBiliCategories()
        saveLocked()
    }

    fun getCustomVideos(): List<CustomVideo> = synchronized(lock) { customVideos.toList() }

    fun addCustomVideo(video: CustomVideo): CustomVideo = synchronized(lock) {
        customVideos.removeAll { it.target == video.target }
        customVideos.add(0, video)
        saveLocked()
        video
    }

    fun deleteCustomVideo(id: String) = synchronized(lock) {
        customVideos.removeAll { it.id == id }
        saveLocked()
    }

    fun exportConfigJson(): JSONObject = synchronized(lock) {
        JSONObject().apply {
            put("customChannelsText", customChannelsText)
            put("lastRefreshTime", lastRefreshTime)
            put("liveSources", JSONArray().apply {
                liveSources.forEach { s ->
                    put(JSONObject().apply {
                        put("id", s.id); put("name", s.name); put("url", s.url); put("enabled", s.enabled)
                    })
                }
            })
            put("biliCategories", JSONArray().apply {
                biliCategories.forEach { c ->
                    put(JSONObject().apply {
                        put("id", c.id); put("name", c.name); put("keyword", c.keyword)
                    })
                }
            })
            put("customVideos", JSONArray().apply {
                customVideos.forEach { v ->
                    put(JSONObject().apply {
                        put("id", v.id); put("title", v.title); put("type", v.type)
                        put("target", v.target); put("cover", v.cover); put("author", v.author)
                    })
                }
            })
        }
    }
}
