package com.elderlytv.server

import android.content.Context
import android.media.AudioManager
import android.os.Build
import com.elderlytv.data.BiliApi
import com.elderlytv.data.ConfigStore
import com.elderlytv.data.LiveChannel
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.util.concurrent.Executors

class RemoteServer(
    private val context: Context,
    private val store: ConfigStore,
    private val biliApi: BiliApi
) {
    private val executor = Executors.newCachedThreadPool()
    private var serverSocket: ServerSocket? = null

    @Volatile
    private var running = false

    @Volatile
    var port: Int = 8080
        private set

    fun start() {
        if (running) return
        running = true
        executor.execute {
            var bound: ServerSocket? = null
            for (p in 8080..8090) {
                try {
                    bound = ServerSocket(p)
                    port = p
                    break
                } catch (_: Exception) {
                }
            }
            serverSocket = bound ?: return@execute
            while (running) {
                try {
                    val socket = bound.accept()
                    executor.execute { handleClient(socket) }
                } catch (_: Exception) {
                    if (!running) break
                }
            }
        }
    }

    fun stop() {
        running = false
        try {
            serverSocket?.close()
        } catch (_: Exception) {
        }
        serverSocket = null
    }

    fun getLanIp(): String {
        try {
            val ifaces = NetworkInterface.getNetworkInterfaces() ?: return ""
            var fallback = ""
            while (ifaces.hasMoreElements()) {
                val iface = ifaces.nextElement()
                if (!iface.isUp || iface.isLoopback) continue
                val addrs = iface.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        val ip = addr.hostAddress.orEmpty()
                        if (ip.startsWith("192.168.") || ip.startsWith("10.")) return ip
                        if (fallback.isEmpty()) fallback = ip
                    }
                }
            }
            return fallback
        } catch (_: Exception) {
            return ""
        }
    }

    fun getRemoteUrl(): String {
        val ip = getLanIp()
        return if (ip.isNotEmpty()) "http://$ip:$port/" else ""
    }

    private fun handleClient(socket: Socket) {
        socket.use { s ->
            s.soTimeout = 10000
            val input = BufferedInputStream(s.getInputStream())
            val output = s.getOutputStream()

            val headerBytes = ByteArrayOutputStream()
            var state = 0 // looking for \r\n\r\n
            while (true) {
                val b = input.read()
                if (b == -1) return
                headerBytes.write(b)
                state = when {
                    state == 0 && b == '\r'.code -> 1
                    state == 1 && b == '\n'.code -> 2
                    state == 2 && b == '\r'.code -> 3
                    state == 3 && b == '\n'.code -> 4
                    else -> if (b == '\r'.code) 1 else 0
                }
                if (state == 4 || headerBytes.size() > 65536) break
            }

            val headerText = headerBytes.toString("UTF-8")
            val lines = headerText.split("\r\n")
            if (lines.isEmpty()) return
            val parts = lines[0].split(" ")
            if (parts.size < 2) return
            val method = parts[0].uppercase()
            val fullPath = parts[1]
            val qIdx = fullPath.indexOf('?')
            val path = if (qIdx >= 0) fullPath.substring(0, qIdx) else fullPath
            val queryStr = if (qIdx >= 0) fullPath.substring(qIdx + 1) else ""

            var contentLength = 0
            for (i in 1 until lines.size) {
                val idx = lines[i].indexOf(':')
                if (idx > 0) {
                    val k = lines[i].substring(0, idx).trim().lowercase()
                    val v = lines[i].substring(idx + 1).trim()
                    if (k == "content-length") contentLength = v.toIntOrNull() ?: 0
                }
            }

            val body = if (contentLength > 0 && contentLength <= 2_000_000) {
                val buf = ByteArray(contentLength)
                var readTotal = 0
                while (readTotal < contentLength) {
                    val n = input.read(buf, readTotal, contentLength - readTotal)
                    if (n <= 0) break
                    readTotal += n
                }
                String(buf, 0, readTotal, Charsets.UTF_8)
            } else ""

            try {
                route(method, path, parseQuery(queryStr), body, output)
            } catch (e: Exception) {
                sendJson(output, JSONObject().put("ok", false).put("error", e.message ?: "內部錯誤"), 500)
            }
        }
    }

    private fun route(
        method: String,
        path: String,
        query: Map<String, String>,
        body: String,
        out: OutputStream
    ) {
        if (method == "OPTIONS") {
            sendResponse(out, 204, "text/plain", ByteArray(0))
            return
        }

        when {
            path == "/" || path == "/remote" -> {
                val html = context.assets.open("remote.html").use { it.readBytes() }
                sendResponse(out, 200, "text/html; charset=utf-8", html)
            }

            path.startsWith("/c/") -> {
                val cmd = path.removePrefix("/c/").trim()
                handleRemoteCommand(cmd)
                sendJson(out, JSONObject().put("ok", true).put("cmd", cmd))
            }

            path == "/api/mouse" -> {
                val dx = query["dx"]?.toFloatOrNull() ?: 0f
                val dy = query["dy"]?.toFloatOrNull() ?: 0f
                val btn = query["b"]?.toIntOrNull() ?: 0
                val scroll = query["s"]?.toIntOrNull() ?: 0
                RemoteBus.post(RemoteEvent.Mouse(dx, dy, btn, scroll))
                sendJson(out, JSONObject().put("ok", true))
            }

            path == "/api/volume" -> {
                val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                val pct = query["v"]?.toIntOrNull()?.coerceIn(0, 100)
                if (am != null && pct != null) {
                    val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
                    val target = ((pct / 100.0) * max).toInt().coerceIn(0, max)
                    am.setStreamVolume(AudioManager.STREAM_MUSIC, target, AudioManager.FLAG_SHOW_UI)
                }
                val curPct = getVolumePercent(am)
                sendJson(out, JSONObject().put("ok", true).put("volume", curPct))
            }

            path == "/api/state" -> {
                val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                val muted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && am != null) {
                    am.isStreamMute(AudioManager.STREAM_MUSIC)
                } else false
                sendJson(
                    out,
                    JSONObject()
                        .put("ok", true)
                        .put("screen", RemoteBus.currentScreen)
                        .put("title", RemoteBus.currentTitle)
                        .put("muted", muted)
                        .put("volume", getVolumePercent(am))
                        .put("ip", getLanIp())
                        .put("port", port)
                        .put("channelCount", store.getAllChannels().size)
                )
            }

            path == "/api/config" -> {
                val cfg = store.exportConfigJson()
                val channels = store.getAllChannels()
                val chArr = JSONArray()
                channels.take(300).forEach { ch ->
                    chArr.put(JSONObject().apply {
                        put("name", ch.name)
                        put("group", ch.group)
                        put("url", ch.url)
                        put("referer", ch.referer)
                        put("custom", ch.custom)
                    })
                }
                cfg.put("channels", chArr)
                cfg.put("totalChannels", channels.size)
                cfg.put("ok", true)
                sendJson(out, cfg)
            }

            path == "/api/live/source" && method == "POST" -> {
                val j = JSONObject(body)
                val url = j.optString("url").trim()
                if (url.isEmpty()) {
                    sendJson(out, JSONObject().put("ok", false).put("error", "請輸入訂閱網址"), 400)
                    return
                }
                store.addLiveSource(j.optString("name", "自定義訂閱"), url)
                val (count, msg) = store.refreshRemoteChannels()
                RemoteBus.post(RemoteEvent.ConfigUpdated)
                sendJson(out, JSONObject().put("ok", true).put("count", count).put("msg", msg))
            }

            path == "/api/live/source/delete" && method == "POST" -> {
                val j = JSONObject(body)
                store.deleteLiveSource(j.optString("id"))
                val (count, msg) = store.refreshRemoteChannels()
                RemoteBus.post(RemoteEvent.ConfigUpdated)
                sendJson(out, JSONObject().put("ok", true).put("count", count).put("msg", msg))
            }

            path == "/api/live/source/toggle" && method == "POST" -> {
                val j = JSONObject(body)
                store.toggleLiveSource(j.optString("id"))
                val (count, msg) = store.refreshRemoteChannels()
                RemoteBus.post(RemoteEvent.ConfigUpdated)
                sendJson(out, JSONObject().put("ok", true).put("count", count).put("msg", msg))
            }

            path == "/api/live/custom" && method == "POST" -> {
                val j = JSONObject(body)
                store.setCustomChannelsText(j.optString("text", ""))
                RemoteBus.post(RemoteEvent.ConfigUpdated)
                sendJson(out, JSONObject().put("ok", true).put("count", store.getAllChannels().size))
            }

            path == "/api/live/refresh" && method == "POST" -> {
                val (count, msg) = store.refreshRemoteChannels()
                RemoteBus.post(RemoteEvent.ConfigUpdated)
                sendJson(out, JSONObject().put("ok", true).put("count", count).put("msg", msg))
            }

            path == "/api/live/play" && method == "POST" -> {
                val j = JSONObject(body)
                val ch = LiveChannel(
                    name = j.optString("name", "直播頻道"),
                    group = j.optString("group", "直播"),
                    url = j.optString("url"),
                    referer = j.optString("referer", "")
                )
                if (ch.url.isBlank()) {
                    sendJson(out, JSONObject().put("ok", false).put("error", "無效的播放網址"), 400)
                    return
                }
                RemoteBus.post(RemoteEvent.PlayChannel(ch))
                sendJson(out, JSONObject().put("ok", true))
            }

            path == "/api/bili/search" -> {
                val q = query["q"].orEmpty().trim()
                val page = query["page"]?.toIntOrNull() ?: 1
                val list = if (q.isNotEmpty()) biliApi.search(q, page) else emptyList()
                val arr = JSONArray()
                list.forEach { v ->
                    arr.put(JSONObject().apply {
                        put("bvid", v.bvid); put("cid", v.cid); put("title", v.title)
                        put("pic", v.pic); put("dur", v.dur); put("author", v.author)
                    })
                }
                sendJson(out, JSONObject().put("ok", true).put("items", arr))
            }

            path == "/api/bili/search_tv" && method == "POST" -> {
                val j = JSONObject(body)
                val q = j.optString("q").trim()
                if (q.isNotEmpty()) RemoteBus.post(RemoteEvent.SearchBili(q))
                sendJson(out, JSONObject().put("ok", true))
            }

            path == "/api/bili/category" && method == "POST" -> {
                val j = JSONObject(body)
                val name = j.optString("name").trim()
                if (name.isEmpty()) {
                    sendJson(out, JSONObject().put("ok", false).put("error", "請輸入分類名稱"), 400)
                    return
                }
                store.addBiliCategory(name, j.optString("keyword", name))
                RemoteBus.post(RemoteEvent.ConfigUpdated)
                sendJson(out, JSONObject().put("ok", true))
            }

            path == "/api/bili/category/delete" && method == "POST" -> {
                val j = JSONObject(body)
                store.deleteBiliCategory(j.optString("id"))
                RemoteBus.post(RemoteEvent.ConfigUpdated)
                sendJson(out, JSONObject().put("ok", true))
            }

            path == "/api/bili/play" && method == "POST" -> {
                val j = JSONObject(body)
                val bvid = j.optString("bvid").trim()
                val input = j.optString("input").trim()
                val title = j.optString("title").trim()
                val cid = j.optLong("cid", 0L)

                if (bvid.isNotEmpty()) {
                    RemoteBus.post(RemoteEvent.PlayBili(bvid, title.ifEmpty { bvid }, cid))
                    sendJson(out, JSONObject().put("ok", true))
                    return
                }

                val resolved = biliApi.resolveCustomVideo(input, title)
                if (resolved == null) {
                    sendJson(out, JSONObject().put("ok", false).put("error", "無法解析連結或 BV 號"), 400)
                    return
                }
                if (resolved.type == "bili") {
                    RemoteBus.post(RemoteEvent.PlayBili(resolved.target, resolved.title))
                } else {
                    RemoteBus.post(RemoteEvent.PlayDirectUrl(resolved.target, resolved.title))
                }
                sendJson(out, JSONObject().put("ok", true).put("title", resolved.title))
            }

            path == "/api/video/add" && method == "POST" -> {
                val j = JSONObject(body)
                val input = j.optString("input").trim()
                val title = j.optString("title").trim()
                val resolved = biliApi.resolveCustomVideo(input, title)
                if (resolved == null) {
                    sendJson(out, JSONObject().put("ok", false).put("error", "請輸入有效的 B站連結、BV號或影片直鏈"), 400)
                    return
                }
                store.addCustomVideo(resolved)
                RemoteBus.post(RemoteEvent.ConfigUpdated)
                sendJson(out, JSONObject().put("ok", true).put("title", resolved.title))
            }

            path == "/api/dduan/search" -> {
                val q = query["q"].orEmpty().trim()
                val api = com.elderlytv.App.instance.dduanApi
                val list = if (q.isNotEmpty()) api.search(q) else api.fetchList("/movie", 1)
                val arr = JSONArray()
                list.take(20).forEach { it ->
                    arr.put(JSONObject().put("path", it.path).put("title", it.title).put("cover", it.cover))
                }
                sendJson(out, JSONObject().put("ok", true).put("items", arr))
            }

            path == "/api/dduan/play" && method == "POST" -> {
                val j = JSONObject(body)
                val moviePath = j.optString("path").trim()
                val title = j.optString("title").trim()
                val api = com.elderlytv.App.instance.dduanApi
                val sources = api.fetchSources(moviePath)
                var chosenUrl = ""
                for (s in sources) {
                    val u = s.episodes.firstOrNull()?.url ?: continue
                    if (api.isStreamPlayable(u)) {
                        chosenUrl = u; break
                    }
                }
                if (chosenUrl.isEmpty()) chosenUrl = sources.firstOrNull()?.episodes?.firstOrNull()?.url.orEmpty()
                if (chosenUrl.isEmpty()) {
                    sendJson(out, JSONObject().put("ok", false).put("error", "暫無可用播放源"), 400)
                } else {
                    RemoteBus.post(RemoteEvent.PlayDirectUrl(chosenUrl, title.ifEmpty { "低端影視" }, "${api.activeDomain}/"))
                    sendJson(out, JSONObject().put("ok", true))
                }
            }

            path == "/api/dduan/domains" && method == "GET" -> {
                val api = com.elderlytv.App.instance.dduanApi
                val arr = JSONArray()
                api.domainStatuses.forEach { st ->
                    arr.put(JSONObject().put("domain", st.domain).put("ok", st.ok).put("ms", st.latencyMs))
                }
                sendJson(
                    out,
                    JSONObject()
                        .put("ok", true)
                        .put("active", api.activeDomain)
                        .put("custom", JSONArray(store.getDduanDomains()))
                        .put("statuses", arr)
                )
            }

            path == "/api/dduan/domains" && method == "POST" -> {
                val j = JSONObject(body)
                val text = j.optString("text", "")
                if (j.has("text")) {
                    val list = text.lineSequence().map { it.trim() }.filter { it.startsWith("http") }.toList()
                    store.setDduanDomains(list)
                }
                val statuses = com.elderlytv.App.instance.dduanApi.refreshDomains()
                RemoteBus.post(RemoteEvent.ConfigUpdated)
                val arr = JSONArray()
                statuses.forEach { st ->
                    arr.put(JSONObject().put("domain", st.domain).put("ok", st.ok).put("ms", st.latencyMs))
                }
                sendJson(
                    out,
                    JSONObject()
                        .put("ok", true)
                        .put("active", com.elderlytv.App.instance.dduanApi.activeDomain)
                        .put("statuses", arr)
                )
            }

            path == "/api/video/delete" && method == "POST" -> {
                val j = JSONObject(body)
                store.deleteCustomVideo(j.optString("id"))
                RemoteBus.post(RemoteEvent.ConfigUpdated)
                sendJson(out, JSONObject().put("ok", true))
            }

            else -> {
                sendJson(out, JSONObject().put("ok", false).put("error", "Not Found"), 404)
            }
        }
    }

    private fun getVolumePercent(am: AudioManager?): Int {
        if (am == null) return 50
        val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        val cur = am.getStreamVolume(AudioManager.STREAM_MUSIC).coerceIn(0, max)
        return (cur * 100) / max
    }

    private fun handleRemoteCommand(cmd: String) {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        when (cmd) {
            "vol_up" -> am?.adjustStreamVolume(
                AudioManager.STREAM_MUSIC,
                AudioManager.ADJUST_RAISE,
                AudioManager.FLAG_SHOW_UI
            )
            "vol_down" -> am?.adjustStreamVolume(
                AudioManager.STREAM_MUSIC,
                AudioManager.ADJUST_LOWER,
                AudioManager.FLAG_SHOW_UI
            )
            "mute" -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                am?.adjustStreamVolume(
                    AudioManager.STREAM_MUSIC,
                    AudioManager.ADJUST_TOGGLE_MUTE,
                    AudioManager.FLAG_SHOW_UI
                )
            }
            else -> RemoteBus.post(RemoteEvent.Command(cmd))
        }
    }

    private fun parseQuery(qs: String): Map<String, String> {
        if (qs.isBlank()) return emptyMap()
        val map = mutableMapOf<String, String>()
        for (pair in qs.split('&')) {
            val idx = pair.indexOf('=')
            if (idx > 0) {
                val k = URLDecoder.decode(pair.substring(0, idx), "UTF-8")
                val v = URLDecoder.decode(pair.substring(idx + 1), "UTF-8")
                map[k] = v
            }
        }
        return map
    }

    private fun sendJson(out: OutputStream, json: JSONObject, status: Int = 200) {
        sendResponse(out, status, "application/json; charset=utf-8", json.toString().toByteArray(Charsets.UTF_8))
    }

    private fun sendResponse(out: OutputStream, status: Int, contentType: String, body: ByteArray) {
        val statusText = when (status) {
            200 -> "OK"
            204 -> "No Content"
            400 -> "Bad Request"
            404 -> "Not Found"
            else -> "Error"
        }
        val header = buildString {
            append("HTTP/1.1 $status $statusText\r\n")
            append("Content-Type: $contentType\r\n")
            append("Content-Length: ${body.size}\r\n")
            append("Access-Control-Allow-Origin: *\r\n")
            append("Access-Control-Allow-Methods: GET, POST, OPTIONS\r\n")
            append("Access-Control-Allow-Headers: Content-Type\r\n")
            append("Cache-Control: no-store\r\n")
            append("Connection: close\r\n\r\n")
        }
        out.write(header.toByteArray(Charsets.UTF_8))
        if (body.isNotEmpty()) out.write(body)
        out.flush()
    }
}
