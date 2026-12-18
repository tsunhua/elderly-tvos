package com.elderlytv.data

import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.net.URLEncoder
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

class BiliApi {

    companion object {
        const val USER_AGENT =
            "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"
        const val REFERER = "https://www.bilibili.com/"

        private val BAD_FILTER = Regex(
            "性感|黑丝|白丝|丝袜|肉丝|蕾丝|擦边|内衣|比基尼|泳装|大尺度|福利姬|诱惑|色情|情色|约炮|裸聊|娇喘|丰胸|乳头|胸部|热舞|低俗|情趣|少妇|嫩模|写真|博彩|赌博|黄片|成人",
            RegexOption.IGNORE_CASE
        )
        private val BV_REGEX = Regex("""(BV[0-9A-Za-z]{10})""")
        private val HTML_TAG_REGEX = Regex("""<[^>]+>""")
    }

    private val cookieStore = ConcurrentHashMap<String, MutableList<Cookie>>()

    private val client: OkHttpClient = TlsCompat.apply(
        OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(12, TimeUnit.SECONDS)
            .followRedirects(true)
            .cookieJar(object : CookieJar {
            override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
                val list = cookieStore.getOrPut(url.host) { mutableListOf() }
                synchronized(list) {
                    for (c in cookies) {
                        list.removeAll { it.name == c.name }
                        list.add(c)
                    }
                }
            }

            override fun loadForRequest(url: HttpUrl): List<Cookie> {
                val out = mutableListOf<Cookie>()
                for ((host, list) in cookieStore) {
                    if (url.host == host || url.host.endsWith(".$host") || host.endsWith(".bilibili.com")) {
                        synchronized(list) { out.addAll(list) }
                    }
                }
                return out
            }
        })
    ).build()

    @Volatile
    private var lastWarmup: Long = 0L

    private fun warmup() {
        val now = System.currentTimeMillis()
        if (now - lastWarmup < 30 * 60 * 1000L) return
        try {
            val req = Request.Builder()
                .url("https://www.bilibili.com/")
                .header("User-Agent", USER_AGENT)
                .build()
            client.newCall(req).execute().use { it.body?.string()?.take(200) }
            lastWarmup = now
        } catch (_: Exception) {
        }
    }

    private fun getJson(url: String): JSONObject {
        warmup()
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
            .header("Referer", REFERER)
            .build()
        client.newCall(req).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            return if (body.isNotBlank()) JSONObject(body) else JSONObject()
        }
    }

    fun search(keyword: String, page: Int = 1): List<BiliVideo> {
        val result = if (keyword == "__popular__" || keyword == "热门 精选 高能 必看") {
            val json = getJson("https://api.bilibili.com/x/web-interface/popular?pn=$page&ps=24")
            json.optJSONObject("data")?.optJSONArray("list")
        } else {
            val encoded = URLEncoder.encode(keyword, "UTF-8")
            val url = "https://api.bilibili.com/x/web-interface/search/type?search_type=video&keyword=$encoded&page=$page"
            getJson(url).optJSONObject("data")?.optJSONArray("result")
        } ?: return emptyList()
        val out = mutableListOf<BiliVideo>()
        for (i in 0 until result.length()) {
            val it = result.optJSONObject(i) ?: continue
            val bvid = it.optString("bvid")
            if (bvid.isBlank()) continue
            val rawTitle = it.optString("title")
            val title = cleanTitle(rawTitle)
            if (BAD_FILTER.containsMatchIn(title)) continue
            val pic = normalizePic(it.optString("pic"))
            val dur = formatDuration(it.opt("duration"))
            val author = it.optJSONObject("owner")?.optString("name")?.takeIf { n -> n.isNotBlank() }
                ?: it.optString("author")
            out.add(BiliVideo(bvid, it.optLong("cid", 0L), title, pic, dur, author))
        }
        val counts = mutableMapOf<String, Int>()
        val primary = mutableListOf<BiliVideo>()
        val overflow = mutableListOf<BiliVideo>()
        for (v in out) {
            val key = v.author.trim().lowercase()
            val c = counts[key] ?: 0
            if (key.isEmpty() || c < 2) {
                counts[key] = c + 1
                primary.add(v)
            } else {
                overflow.add(v)
            }
        }
        return (primary + overflow).take(24)
    }

    fun extractBvid(input: String): String? {
        val direct = BV_REGEX.find(input)?.groupValues?.getOrNull(1)
        if (direct != null) return direct
        // Handle b23.tv short link
        if (input.contains("b23.tv", ignoreCase = true) || input.startsWith("http")) {
            try {
                val req = Request.Builder().url(input.trim()).header("User-Agent", USER_AGENT).build()
                client.newCall(req).execute().use { resp ->
                    val finalUrl = resp.request.url.toString()
                    return BV_REGEX.find(finalUrl)?.groupValues?.getOrNull(1)
                }
            } catch (_: Exception) {
            }
        }
        return null
    }

    fun resolveCustomVideo(input: String, customTitle: String = ""): CustomVideo? {
        val trimmed = input.trim()
        if (trimmed.isEmpty()) return null
        val bvid = extractBvid(trimmed)
        if (bvid != null) {
            return try {
                val json = getJson("https://api.bilibili.com/x/web-interface/view?bvid=$bvid")
                val data = json.optJSONObject("data")
                val title = customTitle.ifBlank { data?.optString("title").orEmpty().ifBlank { bvid } }
                val pic = normalizePic(data?.optString("pic").orEmpty())
                val author = data?.optJSONObject("owner")?.optString("name").orEmpty()
                CustomVideo(UUID.randomUUID().toString(), title, "bili", bvid, pic, author)
            } catch (_: Exception) {
                CustomVideo(UUID.randomUUID().toString(), customTitle.ifBlank { bvid }, "bili", bvid)
            }
        }
        if (trimmed.startsWith("http://", true) || trimmed.startsWith("https://", true)) {
            val title = customTitle.ifBlank { trimmed.substringAfterLast('/').substringBefore('?').ifBlank { "自定義影片" } }
            return CustomVideo(UUID.randomUUID().toString(), title, "url", trimmed)
        }
        return null
    }

    fun getPlayUrl(bvid: String, cid: Long = 0L): String? {
        var resolvedCid = cid
        if (resolvedCid == 0L) {
            val v = getJson("https://api.bilibili.com/x/web-interface/view?bvid=$bvid")
            resolvedCid = v.optJSONObject("data")?.optLong("cid", 0L) ?: 0L
        }
        if (resolvedCid == 0L) return null

        for (qn in listOf(64, 32, 16)) {
            val p = getJson(
                "https://api.bilibili.com/x/player/playurl?bvid=$bvid&cid=$resolvedCid&qn=$qn&fnval=1&platform=html5&high_quality=1"
            )
            val durl = p.optJSONObject("data")?.optJSONArray("durl")
            val url = durl?.optJSONObject(0)?.optString("url")
            if (!url.isNullOrBlank()) return url
        }
        return null
    }

    private fun cleanTitle(raw: String): String =
        HTML_TAG_REGEX.replace(raw, "")
            .replace("&amp;", "&")
            .replace("&quot;", "\"")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .trim()

    private fun normalizePic(raw: String): String = when {
        raw.startsWith("//") -> "https:$raw"
        raw.startsWith("http://") -> "https://${raw.removePrefix("http://")}"
        else -> raw
    }

    private fun formatDuration(raw: Any?): String {
        if (raw is Number) {
            val total = raw.toInt()
            val m = total / 60
            val s = total % 60
            val h = m / 60
            val rm = m % 60
            return if (h > 0) "%d:%02d:%02d".format(h, rm, s) else "%d:%02d".format(rm, s)
        }
        return raw?.toString().orEmpty()
    }
}
