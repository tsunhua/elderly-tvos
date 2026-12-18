package com.elderlytv.data

object PlaylistParser {

    fun parse(text: String, defaultGroup: String = "自定義", isCustom: Boolean = false): List<LiveChannel> {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return emptyList()
        return if (trimmed.contains("#EXTM3U", ignoreCase = true) || trimmed.contains("#EXTINF", ignoreCase = true)) {
            parseM3u(trimmed, defaultGroup, isCustom)
        } else {
            parseTxt(trimmed, defaultGroup, isCustom)
        }
    }

    private fun parseM3u(text: String, defaultGroup: String, isCustom: Boolean): List<LiveChannel> {
        val out = mutableListOf<LiveChannel>()
        var pendingName = ""
        var pendingGroup = defaultGroup
        var pendingReferer = ""

        val groupRegex = Regex("""group-title="([^"]*)"""", RegexOption.IGNORE_CASE)
        val refRegex = Regex("""http-referrer=(.+)""", RegexOption.IGNORE_CASE)

        for (rawLine in text.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            when {
                line.startsWith("#EXTINF", ignoreCase = true) -> {
                    val gm = groupRegex.find(line)
                    pendingGroup = gm?.groupValues?.getOrNull(1)?.trim().orEmpty().ifEmpty { defaultGroup }
                    val commaIdx = line.lastIndexOf(',')
                    pendingName = if (commaIdx >= 0 && commaIdx < line.length - 1) {
                        line.substring(commaIdx + 1).trim()
                    } else {
                        "未命名頻道"
                    }
                    pendingReferer = ""
                }
                line.startsWith("#EXTVLCOPT", ignoreCase = true) -> {
                    val rm = refRegex.find(line)
                    if (rm != null) pendingReferer = rm.groupValues[1].trim()
                }
                line.startsWith("#") -> Unit
                line.startsWith("http://", ignoreCase = true) ||
                line.startsWith("https://", ignoreCase = true) ||
                line.startsWith("rtmp://", ignoreCase = true) ||
                line.startsWith("rtsp://", ignoreCase = true) -> {
                    val name = pendingName.ifEmpty { "頻道 ${out.size + 1}" }
                    out.add(LiveChannel(name, pendingGroup, line, pendingReferer, isCustom))
                    pendingName = ""
                    pendingReferer = ""
                }
            }
        }
        return out
    }

    private fun parseTxt(text: String, defaultGroup: String, isCustom: Boolean): List<LiveChannel> {
        val out = mutableListOf<LiveChannel>()
        var currentGroup = defaultGroup

        for (rawLine in text.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith("#") || line.startsWith("//")) continue
            val commaIdx = line.indexOf(',')
            if (commaIdx <= 0) continue
            val left = line.substring(0, commaIdx).trim()
            val right = line.substring(commaIdx + 1).trim()
            if (right.equals("#genre#", ignoreCase = true)) {
                if (left.isNotEmpty()) currentGroup = left
                continue
            }
            // Support multiple URLs separated by '#' on one line
            val urls = right.split('#').map { it.trim() }.filter {
                it.startsWith("http://", ignoreCase = true) ||
                    it.startsWith("https://", ignoreCase = true) ||
                    it.startsWith("rtmp://", ignoreCase = true) ||
                    it.startsWith("rtsp://", ignoreCase = true)
            }
            for ((idx, u) in urls.withIndex()) {
                val chName = if (urls.size > 1) "$left (${idx + 1})" else left
                out.add(LiveChannel(chName, currentGroup, u, "", isCustom))
            }
        }
        return out
    }
}
