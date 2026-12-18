package com.elderlytv.data

import android.content.Context
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

class ConfigStore(private val context: Context, private val http: OkHttpClient) {

    private val configFile = File(context.filesDir, "config.json")
    private val channelsFile = File(context.filesDir, "channels_cache.json")

    private val lock = Any()

    private var liveSources: MutableList<LiveSource> = mutableListOf()
    private var customChannelsText: String = ""
    private var biliCategories: MutableList<BiliCategory> = mutableListOf()
    private var customVideos: MutableList<CustomVideo> = mutableListOf()
    private var cachedRemoteChannels: MutableList<LiveChannel> = mutableListOf()

    init {
        load()
    }

    private fun defaultBiliCategories(): MutableList<BiliCategory> = mutableListOf(
        BiliCategory("opera", "戲曲潮劇", "潮剧 戏曲 精选"),
        BiliCategory("movie", "經典電影", "经典电影 完整版 高清"),
        BiliCategory("drama", "電視劇", "经典电视剧 全集 国产剧"),
        BiliCategory("doc", "紀錄片", "央视 纪录片 自然 历史"),
        BiliCategory("news", "時事新聞", "时事 新闻 国际 深度 解读"),
        BiliCategory("food", "家常美食", "家常菜 美食 做法"),
        BiliCategory("music", "經典老歌", "经典老歌 怀旧 金曲"),
        BiliCategory("health", "養生太極", "中老年 养生 八段锦 太极"),
        BiliCategory("kids", "少兒動畫", "少儿 动画片 故事 绘本"),
        BiliCategory("sci", "自然科普", "科普 动物 自然 世界")
    )

    private fun defaultLiveSources(): MutableList<LiveSource> = mutableListOf(
        LiveSource(
            id = "iptv-cn",
            name = "開源中文直播源 (iptv-org)",
            url = "https://iptv-org.github.io/iptv/languages/zho.m3u",
            enabled = true
        )
    )

    private fun load() = synchronized(lock) {
        if (configFile.exists()) {
            try {
                val root = JSONObject(configFile.readText(Charsets.UTF_8))
                customChannelsText = root.optString("customChannelsText", "")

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
                    cachedRemoteChannels.add(
                        LiveChannel(
                            name = o.optString("name"),
                            group = o.optString("group", "直播"),
                            url = o.optString("url"),
                            referer = o.optString("referer", ""),
                            custom = false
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

    fun refreshRemoteChannels(): Pair<Int, String> {
        val sources = getLiveSources().filter { it.enabled && it.url.isNotBlank() }
        val fetched = mutableListOf<LiveChannel>()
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
                        fetched.addAll(list)
                    }
                }
            } catch (e: Exception) {
                errors.add("${src.name}: ${e.message ?: "連線失敗"}")
            }
        }

        synchronized(lock) {
            if (fetched.isNotEmpty() || sources.isEmpty()) {
                cachedRemoteChannels.clear()
                cachedRemoteChannels.addAll(fetched)
                saveChannelsCacheLocked()
            }
        }

        val total = getAllChannels().size
        val msg = if (errors.isEmpty()) {
            "已載入 $total 個頻道"
        } else {
            "已載入 $total 個頻道（部分來源失敗：${errors.joinToString("; ")}）"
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
