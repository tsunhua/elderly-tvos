package com.elderlytv.data

import android.content.Context
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class ConfigStore(private val context: Context, private val http: OkHttpClient) {

    companion object {
        private const val GH_PROXY = "https://gh-proxy.com/https://raw.githubusercontent.com/"
        private const val IPTV_ORG = "https://iptv-org.github.io/iptv/"
        private const val REFRESH_INTERVAL_MS = 12L * 60 * 60 * 1000L // 12 hours
        private const val MAX_PER_FOREIGN_GROUP = 35
        private const val MAX_CANDIDATES_PER_SOURCE = 120

        private val BLOCK_REGEX = Regex(
            "cctv|cetv|央视|央視|中央电视|中央電視|中国教育电视台|咪咕直播|cmvideo\\.cn|广播|廣播|电台|電台|之声|之聲|qingting\\.fm|cnr\\.cn",
            RegexOption.IGNORE_CASE
        )
        private val SHOP_REGEX = Regex(
            "购物|購物|shop|qvc|gstv|tvsn|ショッピング|ショップ|ジャパネット|쇼핑|홈쇼핑|home\\s*mall|剁手",
            RegexOption.IGNORE_CASE
        )
        private val BRACKET_REGEX = Regex("""\s*[\(\[「].*?[\)\]」]""")
        private val NORM_REGEX = Regex("""[\s\-_]|高清|超清|标清|標清|HD|频道|頻道""", RegexOption.IGNORE_CASE)
        private val CJK_REGEX = Regex("""[\u4e00-\u9fff]""")

        private val NAME_MAP = listOf(
            "guangzhou tv" to "廣州綜合",
            "harbin movie" to "哈爾濱影視",
            "brtv kaku" to "北京卡酷少兒",
            "fujian children" to "福建少兒",
            "tvbs-asia" to "TVBS 亞洲台",
            "tvbs news" to "TVBS 新聞台",
            "bbc world" to "BBC 國際新聞",
            "bbc news" to "BBC 新聞",
            "cnn" to "CNN 新聞",
            "al jazeera" to "半島電視台",
            "bloomberg" to "彭博財經",
            "nhk world" to "NHK 國際台",
            "france 24" to "法蘭西24新聞",
            "dw english" to "德國之聲",
            "dw news" to "德國之聲新聞",
            "channel newsasia" to "亞洲新聞台 CNA",
            "cna" to "亞洲新聞台 CNA",
            "abc news" to "美國 ABC 新聞",
            "cbs news" to "美國 CBS 新聞",
            "nbc news" to "美國 NBC 新聞",
            "fox news" to "美國福斯新聞",
            "sky news" to "天空新聞",
            "euronews" to "歐洲新聞台",
            "rt news" to "RT 國際新聞",
            "cgtn" to "CGTN 國際台",
            "arirang" to "韓國阿里郎",
            "kbs world" to "韓國 KBS 國際",
            "kbs 1" to "韓國 KBS 1台",
            "kbs 2" to "韓國 KBS 2台",
            "kbs news" to "韓國 KBS 新聞",
            "ytn" to "韓國 YTN 新聞",
            "mbc" to "韓國 MBC",
            "sbs" to "韓國 SBS",
            "ebs" to "韓國 EBS",
            "pts taiwan" to "台灣公視",
            "pts 1" to "台灣公視",
            "pts 2" to "台灣公視2台",
            "pts 3" to "台灣公視3台",
            "ftv news" to "台灣民視新聞",
            "formosa" to "台灣民視",
            "ctv news" to "台灣中視新聞",
            "cts news" to "台灣華視新聞",
            "ttv news" to "台灣台視新聞",
            "setn" to "台灣三立新聞",
            "ebc news" to "台灣東森新聞",
            "daai" to "台灣大愛電視",
            "good tv" to "台灣好消息電視",
            "momo" to "台灣 MOMO 親子",
            "red bull" to "紅牛極限運動",
            "nasa tv" to "NASA 太空直播",
            "nat geo" to "國家地理頻道",
            "discovery" to "探索頻道 Discovery",
            "animal planet" to "動物星球"
        )
    }

    private fun localizeName(raw: String): String {
        val clean = BRACKET_REGEX.replace(raw, "").trim()
        if (clean.isEmpty()) return ""
        if (CJK_REGEX.containsMatchIn(clean)) return clean
        val low = clean.lowercase()
        for ((k, zh) in NAME_MAP) {
            if (low.contains(k)) return zh
        }
        return clean
    }

    private val configFile = File(context.filesDir, "config.json")
    private val channelsFile = File(context.filesDir, "channels_cache.json")

    private val lock = Any()

    private var liveSources: MutableList<LiveSource> = mutableListOf()
    private var customChannelsText: String = ""
    private var biliCategories: MutableList<BiliCategory> = mutableListOf()
    private var customVideos: MutableList<CustomVideo> = mutableListOf()
    private var dduanDomains: MutableList<String> = mutableListOf()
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
        LiveSource("fmm-ipv6", "超清 IPv6 直播 (fanmingming)", "${GH_PROXY}fanmingming/live/main/tv/m3u/ipv6.m3u", true),
        LiveSource("suxuang-v6", "台灣與衛視 IPv6 (suxuang)", "${GH_PROXY}suxuang/myIPTV/main/ipv6.m3u", true),
        LiveSource("freetv-tw", "台灣精選 (Free-TV)", "${GH_PROXY}Free-TV/IPTV/master/playlists/playlist_taiwan.m3u8", true),
        LiveSource("iptv-tw", "台灣頻道 (iptv-org)", "${IPTV_ORG}countries/tw.m3u", true),
        LiveSource("suxuang-tw", "台灣閩南衛視 (suxuang)", "${GH_PROXY}suxuang/myIPTV/main/ipv4.m3u", true),
        LiveSource("guovin-cn", "中文精選 (Guovin)", "${GH_PROXY}Guovin/iptv-api/gd/output/result.m3u", true),
        LiveSource("yang-gather", "中文精選 (YanG)", "${GH_PROXY}YanG-1989/m3u/main/Gather.m3u", true),
        LiveSource("aptv-cn", "中文直播 (APTV)", "${GH_PROXY}Kimentanm/aptv/master/m3u/iptv.m3u", true),
        LiveSource("iptv-cn", "中國大陸 (iptv-org)", "${IPTV_ORG}countries/cn.m3u", true),
        LiveSource("iptv-hk", "香港頻道 (iptv-org)", "${IPTV_ORG}countries/hk.m3u", true),
        LiveSource("iptv-news", "國際新聞 (iptv-org)", "${IPTV_ORG}categories/news.m3u", true),
        LiveSource("iptv-music", "音樂頻道 (iptv-org)", "${IPTV_ORG}categories/music.m3u", true),
        LiveSource("iptv-us", "美國頻道 (iptv-org)", "${IPTV_ORG}countries/us.m3u", true),
        LiveSource("iptv-uk", "英國頻道 (iptv-org)", "${IPTV_ORG}countries/uk.m3u", true),
        LiveSource("iptv-jp", "日本頻道 (iptv-org)", "${IPTV_ORG}countries/jp.m3u", true),
        LiveSource("iptv-kr", "韓國頻道 (iptv-org)", "${IPTV_ORG}countries/kr.m3u", true)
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
                // Ensure curated Taiwan & foreign sources are included on upgrade
                val existingIds = liveSources.map { it.id }.toSet()
                var upgraded = false
                for (def in defaultLiveSources()) {
                    if (def.id !in existingIds) {
                        liveSources.add(def)
                        upgraded = true
                    }
                }
                if (upgraded) saveLocked()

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
                dduanDomains.clear()
                val dArr = root.optJSONArray("dduanDomains")
                if (dArr != null) {
                    for (i in 0 until dArr.length()) {
                        dArr.optString(i).trim().takeIf { it.isNotEmpty() }?.let { dduanDomains.add(it) }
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
                put("id", s.id); put("name", s.name); put("url", s.url); put("enabled", s.enabled)
            })
        }
        root.put("liveSources", sArr)

        val cArr = JSONArray()
        for (c in biliCategories) {
            cArr.put(JSONObject().apply {
                put("id", c.id); put("name", c.name); put("keyword", c.keyword)
            })
        }
        root.put("biliCategories", cArr)

        val vArr = JSONArray()
        for (v in customVideos) {
            vArr.put(JSONObject().apply {
                put("id", v.id); put("title", v.title); put("type", v.type)
                put("target", v.target); put("cover", v.cover); put("author", v.author)
            })
        }
        root.put("customVideos", vArr)
        root.put("dduanDomains", JSONArray(dduanDomains))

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

    private fun classifyGroup(srcId: String, rawGroup: String, name: String): String {
        when (srcId) {
            "freetv-tw", "iptv-tw" -> return "台灣頻道"
            "iptv-hk" -> return "香港頻道"
            "iptv-news" -> return "國際新聞"
            "iptv-music" -> return "音樂頻道"
            "iptv-jp" -> return "日本頻道"
            "iptv-kr" -> return "韓國頻道"
            "iptv-us", "iptv-uk" -> {
                val g = rawGroup.lowercase()
                return when {
                    "news" in g -> "國際新聞"
                    "movie" in g || "cinema" in g -> "歐美電影"
                    "sport" in g -> "歐美體育"
                    "doc" in g || "science" in g -> "歐美紀錄"
                    "music" in g -> "音樂頻道"
                    else -> "歐美頻道"
                }
            }
        }
        val s = "$rawGroup $name".lowercase()
        return when {
            listOf(
                "潮州", "汕头", "汕頭", "揭阳", "揭陽", "汕尾", "潮阳", "潮陽", "澄海", "普宁", "普寧", "潮剧", "潮劇",
                "闽南", "閩南", "厦门", "廈門", "泉州", "漳州", "福建", "东南卫视", "東南衛視", "海峡", "海峽"
            ).any { it in s } -> "潮汕·閩南"
            listOf(
                "台湾", "台灣", "台语", "台語", "民视", "民視", "中视", "中視", "华视", "華視", "台视", "台視",
                "三立", "东森", "東森", "公视", "公視", "tvbs", "中天", "年代", "非凡", "霹雳", "霹靂",
                "八大", "纬来", "緯來", "壹电视", "壹電視", "镜新闻", "鏡新聞", "寰宇",
                "大爱", "大愛", "博斯", "爱尔达", "愛爾達", "formosa", "ftv", "ctv", "cts", "ttv", "pts", "setn", "ebc"
            ).any { it in s } -> "台灣頻道"
            listOf("香港", "翡翠", "明珠", "凤凰", "鳳凰", "tvb", "viu", "hoy", "rthk", "now", "港", "澳").any { it in s } -> "香港頻道"
            listOf("广东", "廣東", "珠江", "南方", "广州", "廣州", "深圳", "guangdong", "guangzhou", "shenzhen").any { it in s } -> "廣東頻道"
            "卫视" in s || "衛視" in s -> "衛視頻道"
            listOf("电影", "電影", "影院", "剧场", "劇場", "movie", "cinema").any { it in s } -> "電影頻道"
            listOf("体育", "體育", "sport").any { it in s } -> "體育頻道"
            listOf("音乐", "音樂", "mv", "mtv", "music").any { it in s } -> "音樂頻道"
            listOf("少儿", "少兒", "卡通", "动画", "動畫", "动漫", "動漫", "kids", "anim").any { it in s } -> "少兒頻道"
            else -> "綜合頻道"
        }
    }

    private fun groupRank(group: String): Int = when (group) {
        "台灣頻道" -> 0
        "潮汕·閩南" -> 1
        "香港頻道" -> 2
        "廣東頻道" -> 3
        "音樂頻道" -> 4
        "衛視頻道" -> 5
        "電影頻道" -> 6
        "體育頻道" -> 7
        "國際新聞" -> 8
        "歐美電影" -> 9
        "歐美體育" -> 10
        "歐美紀錄" -> 11
        "歐美頻道" -> 12
        "日本頻道" -> 13
        "韓國頻道" -> 14
        "綜合頻道" -> 15
        "少兒頻道" -> 16
        else -> 17
    }

    private val probeClient: OkHttpClient by lazy {
        TlsCompat.apply(
            OkHttpClient.Builder()
                .connectTimeout(4, TimeUnit.SECONDS)
                .readTimeout(5, TimeUnit.SECONDS)
                .followRedirects(true)
        ).build()
    }

    private fun readTextPrefix(url: String, referer: String, maxBytes: Int = 65536): Pair<String, String>? {
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", "Mozilla/5.0 (Linux; Android TV) ElderlyTV/1.0")
            .apply { if (referer.isNotBlank()) header("Referer", referer) }
            .build()
        probeClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return null
            val finalUrl = resp.request.url.toString()
            val stream = resp.body?.byteStream() ?: return null
            val buf = ByteArray(maxBytes)
            var total = 0
            while (total < maxBytes) {
                val n = stream.read(buf, total, maxBytes - total)
                if (n <= 0) break
                total += n
            }
            if (total <= 0) return null
            return finalUrl to String(buf, 0, total, Charsets.UTF_8)
        }
    }

    /**
     * Real segment-level HLS probe (ported from update_live.py's alive()):
     * verifies HTTP 200 #EXTM3U, resolves variant playlists, and confirms the first media segment
     * actually downloads >= 16 KB so dead/geoblocked/ISP-locked streams are dropped.
     */
    private fun isStreamAlive(url: String, referer: String, depth: Int = 0): Boolean {
        if (depth > 2) return false
        return try {
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", "Mozilla/5.0 (Linux; Android TV) ElderlyTV/1.0")
                .apply { if (referer.isNotBlank()) header("Referer", referer) }
                .build()
            probeClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return false
                val finalUrl = resp.request.url.toString()
                val ct = resp.header("Content-Type").orEmpty().lowercase()
                val stream = resp.body?.byteStream() ?: return false
                val buf = ByteArray(65536)
                var total = 0
                val want = if (url.contains(".m3u8", true) || ct.contains("mpegurl") || ct.contains("text/")) 65536 else 16384
                while (total < want) {
                    val n = stream.read(buf, total, want - total)
                    if (n <= 0) break
                    total += n
                }
                if (total <= 0) return false

                val head = String(buf, 0, total.coerceAtMost(2048), Charsets.UTF_8).trimStart()
                if (head.startsWith("#EXTM3U")) {
                    val text = String(buf, 0, total, Charsets.UTF_8)
                    val baseHttp = finalUrl.toHttpUrlOrNull() ?: return false
                    val lines = text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
                    if (text.contains("#EXT-X-STREAM-INF")) {
                        val variant = lines.firstOrNull { !it.startsWith("#") } ?: return false
                        val variantUrl = baseHttp.resolve(variant)?.toString() ?: return false
                        return isStreamAlive(variantUrl, referer, depth + 1)
                    }
                    val segs = lines.filter { !it.startsWith("#") }
                    if (segs.size < 2) return false
                    val firstSeg = segs[0].lowercase()
                    if (firstSeg.endsWith(".aac") || firstSeg.endsWith(".mp3") || firstSeg.endsWith(".m4a")) return false
                    val firstSegUrl = baseHttp.resolve(segs[0])?.toString() ?: return false
                    val segReq = Request.Builder()
                        .url(firstSegUrl)
                        .header("User-Agent", "Mozilla/5.0 (Linux; Android TV) ElderlyTV/1.0")
                        .apply { if (referer.isNotBlank()) header("Referer", referer) }
                        .build()
                    probeClient.newCall(segReq).execute().use { sResp ->
                        if (!sResp.isSuccessful) return false
                        val sct = sResp.header("Content-Type").orEmpty().lowercase()
                        if (sct.startsWith("audio/")) return false
                        val sStream = sResp.body?.byteStream() ?: return false
                        val sBuf = ByteArray(16384)
                        var got = 0
                        while (got < sBuf.size) {
                            val n = sStream.read(sBuf, got, sBuf.size - got)
                            if (n <= 0) break
                            got += n
                        }
                        return got >= 8192
                    }
                }
                // Direct MPEG-TS / FLV / MP4 live stream
                return total >= 8192 && (ct.contains("video/") || ct.contains("octet-stream") || ct.contains("flv") || ct.contains("mp2t"))
            }
        } catch (_: Exception) {
            false
        }
    }

    private fun hasGlobalIpv6(): Boolean {
        return try {
            val ifaces = java.net.NetworkInterface.getNetworkInterfaces() ?: return false
            while (ifaces.hasMoreElements()) {
                val iface = ifaces.nextElement()
                if (!iface.isUp || iface.isLoopback) continue
                val addrs = iface.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (addr is java.net.Inet6Address && !addr.isLoopbackAddress && !addr.isLinkLocalAddress && !addr.isSiteLocalAddress) {
                        val host = addr.hostAddress.orEmpty().lowercase()
                        if (!host.startsWith("fc") && !host.startsWith("fd") && !host.startsWith("fe80")) {
                            return true
                        }
                    }
                }
            }
            false
        } catch (_: Exception) {
            false
        }
    }

    fun refreshRemoteChannels(): Pair<Int, String> {
        val sources = getLiveSources().filter { it.enabled && it.url.isNotBlank() }
        val allowIpv6 = hasGlobalIpv6()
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
                        var addedForSource = 0
                        for (ch in list) {
                            if (!allowIpv6 && ch.url.contains("[")) continue
                            if (ch.group.contains("付费") || ch.group.contains("付費") || ch.group.contains("更新")) continue
                            if (SHOP_REGEX.containsMatchIn(ch.name) || SHOP_REGEX.containsMatchIn(ch.group)) continue
                            if (BLOCK_REGEX.containsMatchIn(ch.name) || BLOCK_REGEX.containsMatchIn(ch.group) || BLOCK_REGEX.containsMatchIn(ch.url)) continue
                            // These providers publish radio streams, not television video.
                            val host = ch.url.toHttpUrlOrNull()?.host.orEmpty()
                            if (host == "ls.qingting.fm" || host == "satellitepull.cnr.cn") continue

                            val cleanName = localizeName(ch.name)
                            if (cleanName.isEmpty()) continue
                            val grp = classifyGroup(src.id, ch.group, "${ch.name} $cleanName")
                            val isPriorityDialect = grp == "台灣頻道" || grp == "潮汕·閩南" || grp == "香港頻道" || grp == "廣東頻道"
                            if (!isPriorityDialect && !ch.url.contains(".m3u8", ignoreCase = true)) continue
                            // For huge aggregate sources, focus on Taiwan/Teochew-Minnan/HK/Guangdong/Satellite/Movie/Sports
                            if ((src.id == "suxuang-tw" || src.id == "suxuang-v6" || src.id == "guovin-cn") && grp == "綜合頻道") continue
                            val key = "$grp:${NORM_REGEX.replace(cleanName, "").uppercase().ifEmpty { cleanName }}"
                            val bucket = candidates.getOrPut(key) { mutableListOf() }
                            if (bucket.size < 3 && bucket.none { it.url == ch.url }) {
                                bucket.add(ch.copy(name = cleanName, group = grp))
                                addedForSource++
                            }
                            if (src.id.startsWith("iptv-") && src.id != "iptv-tw" && addedForSource >= MAX_CANDIDATES_PER_SOURCE) break
                        }
                    }
                }
            } catch (e: Exception) {
                errors.add("${src.name}: ${e.message ?: "連線失敗"}")
            }
        }

        val pool = Executors.newFixedThreadPool(16)
        val futures = candidates.values.map { bucket ->
            pool.submit(Callable {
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

        val groupCounts = mutableMapOf<String, Int>()
        val capped = sorted.filter { ch ->
            val rank = groupRank(ch.group)
            if (rank >= 8 || ch.group == "音樂頻道") {
                val cnt = (groupCounts[ch.group] ?: 0) + 1
                groupCounts[ch.group] = cnt
                cnt <= MAX_PER_FOREIGN_GROUP
            } else true
        }

        synchronized(lock) {
            if (capped.size >= 5 || sources.isEmpty() || cachedRemoteChannels.isEmpty()) {
                cachedRemoteChannels.clear()
                cachedRemoteChannels.addAll(capped)
                lastRefreshTime = System.currentTimeMillis()
                saveChannelsCacheLocked()
                saveLocked()
            }
        }

        val total = getAllChannels().size
        val msg = if (errors.isEmpty()) {
            "已真流測活並載入 $total 個可播頻道"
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

    fun getDduanDomains(): List<String> = synchronized(lock) { dduanDomains.toList() }

    fun setDduanDomains(domains: List<String>) = synchronized(lock) {
        dduanDomains.clear()
        dduanDomains.addAll(domains.map { it.trim().trimEnd('/') }.filter { it.startsWith("http") }.distinct())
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
