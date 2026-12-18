package com.elderlytv.data

import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URLEncoder
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

data class DduanItem(
    val path: String,
    val title: String,
    val cover: String
)

data class DduanEpisode(
    val label: String,
    val url: String
)

data class DduanSource(
    val name: String,
    val episodes: List<DduanEpisode>
)

data class DomainStatus(
    val domain: String,
    val ok: Boolean,
    val latencyMs: Long
)

class DduanApi(private val store: ConfigStore) {

    companion object {
        const val USER_AGENT =
            "Mozilla/5.0 (Linux; Android TV) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"

        val DEFAULT_DOMAINS = listOf(
            "https://dduanys.homes",
            "https://ddys.io",
            "https://ddys.pro",
            "https://ddys.mov",
            "https://ddys.tv",
            "https://ddys.art",
            "https://ddys.site"
        )

        private val CARD_LINK_REGEX = Regex(
            """<a\s+href="(/movie/[^"?#]+)"[^>]*>([\s\S]*?)</a>""",
            RegexOption.IGNORE_CASE
        )
        private val IMG_SRC_REGEX = Regex("""src="([^"]+)"""", RegexOption.IGNORE_CASE)
        private val IMG_ALT_REGEX = Regex("""alt="([^"]+)"""", RegexOption.IGNORE_CASE)
        private val SWITCH_SOURCE_REGEX = Regex(
            """switchSource\(\s*\d+\s*,\s*'([^']+)'\s*,\s*'([^']*)'\s*\)""",
            RegexOption.IGNORE_CASE
        )
        private val DIRECT_M3U8_REGEX = Regex("""https?://[^\s"'<>\\]+\.m3u8[^\s"'<>\\]*""", RegexOption.IGNORE_CASE)
        private val CANONICAL_REGEX = Regex("""https?://[a-zA-Z0-9.-]*(?:ddys|dduanys)[a-zA-Z0-9.-]*""", RegexOption.IGNORE_CASE)
    }

    private val client: OkHttpClient = TlsCompat.apply(
        OkHttpClient.Builder()
            .connectTimeout(7, TimeUnit.SECONDS)
            .readTimeout(12, TimeUnit.SECONDS)
            .followRedirects(true)
    ).build()

    private val probeClient: OkHttpClient = TlsCompat.apply(
        OkHttpClient.Builder()
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .followRedirects(true)
    ).build()

    @Volatile
    var activeDomain: String = DEFAULT_DOMAINS[0]
        private set

    @Volatile
    var activeLatencyMs: Long = 0L
        private set

    @Volatile
    var lastCheckTime: Long = 0L
        private set

    @Volatile
    var domainStatuses: List<DomainStatus> = emptyList()
        private set

    private data class CacheEntry<T>(val data: T, val timeMs: Long)
    private val listCache = ConcurrentHashMap<String, CacheEntry<List<DduanItem>>>()
    private val detailCache = ConcurrentHashMap<String, CacheEntry<List<DduanSource>>>()
    private val listTtlMs = 30L * 60 * 1000L // 30 minutes
    private val detailTtlMs = 20L * 60 * 1000L // 20 minutes

    fun clearCache() {
        listCache.clear()
        detailCache.clear()
    }

    fun isDomainCheckStale(): Boolean {
        return lastCheckTime == 0L || (System.currentTimeMillis() - lastCheckTime) >= 6L * 60 * 60 * 1000L
    }

    fun getAllCandidateDomains(): List<String> {
        val custom = store.getDduanDomains()
        return (custom + DEFAULT_DOMAINS)
            .map { it.trim().trimEnd('/') }
            .filter { it.startsWith("http://", true) || it.startsWith("https://", true) }
            .distinct()
    }

    fun refreshDomains(): List<DomainStatus> {
        val candidates = getAllCandidateDomains()
        val pool = Executors.newFixedThreadPool(6)
        val discovered = mutableSetOf<String>()

        val futures = candidates.map { domain ->
            pool.submit(Callable {
                val t0 = System.currentTimeMillis()
                try {
                    val req = Request.Builder()
                        .url("$domain/movie")
                        .header("User-Agent", USER_AGENT)
                        .build()
                    probeClient.newCall(req).execute().use { resp ->
                        val ms = System.currentTimeMillis() - t0
                        if (!resp.isSuccessful) {
                            DomainStatus(domain, false, ms)
                        } else {
                            val body = resp.body?.string().orEmpty()
                            val valid = body.contains("movie-card") || body.contains("低端影视") || body.contains("/movie/")
                            if (valid) {
                                CANONICAL_REGEX.findAll(body).forEach { m ->
                                    val found = m.value.trimEnd('/')
                                    if (!found.contains("img.") && !found.contains("cdn.")) {
                                        synchronized(discovered) { discovered.add(found) }
                                    }
                                }
                            }
                            DomainStatus(domain, valid, ms)
                        }
                    }
                } catch (_: Exception) {
                    DomainStatus(domain, false, System.currentTimeMillis() - t0)
                }
            })
        }

        val results = mutableListOf<DomainStatus>()
        for (f in futures) {
            try {
                results.add(f.get())
            } catch (_: Exception) {
            }
        }
        pool.shutdown()

        val sorted = results.sortedWith(compareBy<DomainStatus>({ !it.ok }, { it.latencyMs }))
        domainStatuses = sorted
        lastCheckTime = System.currentTimeMillis()

        val best = sorted.firstOrNull { it.ok }
        if (best != null) {
            activeDomain = best.domain
            activeLatencyMs = best.latencyMs
        }
        return sorted
    }

    private fun fetchHtml(pathAndQuery: String): String {
        val tried = mutableSetOf<String>()
        val order = listOf(activeDomain) + domainStatuses.filter { it.ok }.map { it.domain } + getAllCandidateDomains()
        for (domain in order.distinct()) {
            if (!tried.add(domain)) continue
            try {
                val url = if (pathAndQuery.startsWith("http")) pathAndQuery else "$domain$pathAndQuery"
                val req = Request.Builder()
                    .url(url)
                    .header("User-Agent", USER_AGENT)
                    .header("Referer", "$domain/")
                    .build()
                client.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) {
                        val html = resp.body?.string().orEmpty()
                        if (html.isNotBlank()) {
                            activeDomain = domain
                            return html
                        }
                    }
                }
            } catch (_: Exception) {
            }
        }
        return ""
    }

    fun fetchList(categoryPath: String, page: Int = 1, forceRefresh: Boolean = false): List<DduanItem> {
        val path = when {
            categoryPath == "/" -> if (page <= 1) "/" else "/movie/page/$page"
            page <= 1 -> categoryPath
            else -> "$categoryPath/page/$page"
        }
        val now = System.currentTimeMillis()
        if (!forceRefresh) {
            val cached = listCache[path]
            if (cached != null && now - cached.timeMs < listTtlMs && cached.data.isNotEmpty()) {
                return cached.data
            }
        }
        val html = fetchHtml(path)
        val items = parseCards(html)
        if (items.isNotEmpty()) {
            listCache[path] = CacheEntry(items, now)
        }
        return items.ifEmpty { listCache[path]?.data.orEmpty() }
    }

    fun search(query: String): List<DduanItem> {
        val q = URLEncoder.encode(query.trim(), "UTF-8")
        val html = fetchHtml("/search?q=$q")
        return parseCards(html)
    }

    private fun parseCards(html: String): List<DduanItem> {
        if (html.isBlank()) return emptyList()
        val seen = linkedMapOf<String, DduanItem>()
        for (m in CARD_LINK_REGEX.findAll(html)) {
            val path = m.groupValues[1]
            if (seen.containsKey(path)) continue
            val inner = m.groupValues[2]
            val imgSrc = IMG_SRC_REGEX.find(inner)?.groupValues?.getOrNull(1).orEmpty()
            val alt = IMG_ALT_REGEX.find(inner)?.groupValues?.getOrNull(1).orEmpty()
            if (imgSrc.isBlank() || alt.isBlank()) continue
            val cover = when {
                imgSrc.startsWith("http") -> imgSrc
                imgSrc.startsWith("//") -> "https:$imgSrc"
                else -> "$activeDomain$imgSrc"
            }
            seen[path] = DduanItem(path, decodeHtml(alt), cover)
        }
        return seen.values.toList()
    }

    fun fetchSources(moviePath: String, forceRefresh: Boolean = false): List<DduanSource> {
        val now = System.currentTimeMillis()
        if (!forceRefresh) {
            val cached = detailCache[moviePath]
            if (cached != null && now - cached.timeMs < detailTtlMs && cached.data.isNotEmpty()) {
                return cached.data
            }
        }
        val html = fetchHtml(moviePath)
        if (html.isBlank()) return detailCache[moviePath]?.data.orEmpty()

        val sources = mutableListOf<DduanSource>()
        var idx = 1
        for (m in SWITCH_SOURCE_REGEX.findAll(html)) {
            val rawList = m.groupValues[1]
            val eps = rawList.split('#').mapNotNull { entry ->
                val parts = entry.split('$')
                if (parts.size >= 2) {
                    val label = parts[0].trim().ifEmpty { "正片" }
                    val url = parts[1].trim()
                    if (url.startsWith("http")) DduanEpisode(label, url) else null
                } else {
                    val u = entry.trim()
                    if (u.startsWith("http")) DduanEpisode("正片", u) else null
                }
            }
            if (eps.isNotEmpty()) {
                sources.add(DduanSource("線路 ${idx++}", eps))
            }
        }

        if (sources.isEmpty()) {
            val urls = DIRECT_M3U8_REGEX.findAll(html).map { it.value }.distinct().toList()
            if (urls.isNotEmpty()) {
                sources.add(DduanSource("預設線路", urls.mapIndexed { i, u ->
                    DduanEpisode(if (urls.size == 1) "正片" else "第${i + 1}集", u)
                }))
            }
        }
        if (sources.isNotEmpty()) {
            detailCache[moviePath] = CacheEntry(sources, now)
        }
        return sources
    }

    fun isStreamPlayable(url: String): Boolean {
        return try {
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", USER_AGENT)
                .header("Referer", "$activeDomain/")
                .build()
            probeClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return false
                val buf = ByteArray(1024)
                val n = resp.body?.byteStream()?.read(buf) ?: 0
                if (n <= 0) return false
                val head = String(buf, 0, n, Charsets.UTF_8).trimStart()
                head.startsWith("#EXTM3U") || n >= 512
            }
        } catch (_: Exception) {
            false
        }
    }

    private fun decodeHtml(s: String): String =
        s.replace("&amp;", "&")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .trim()
}
