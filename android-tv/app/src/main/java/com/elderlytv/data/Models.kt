package com.elderlytv.data

data class LiveSource(
    val id: String,
    val name: String,
    val url: String,
    val enabled: Boolean = true
)

data class LiveChannel(
    val name: String,
    val group: String,
    val url: String,
    val referer: String = "",
    val custom: Boolean = false,
    val backupUrls: List<String> = emptyList()
)

data class BiliCategory(
    val id: String,
    val name: String,
    val keyword: String
)

data class CustomVideo(
    val id: String,
    val title: String,
    val type: String, // "bili" or "url"
    val target: String, // BV id or direct video URL
    val cover: String = "",
    val author: String = ""
)

data class BiliVideo(
    val bvid: String,
    val cid: Long,
    val title: String,
    val pic: String,
    val dur: String,
    val author: String
)
