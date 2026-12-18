package com.elderlytv.server

import android.os.Handler
import android.os.Looper
import com.elderlytv.data.LiveChannel

sealed class RemoteEvent {
    data class Command(val cmd: String) : RemoteEvent()
    data class Mouse(val dx: Float = 0f, val dy: Float = 0f, val btn: Int = 0, val scroll: Int = 0) : RemoteEvent()
    data class PlayChannel(val channel: LiveChannel) : RemoteEvent()
    data class PlayBili(val bvid: String, val title: String, val cid: Long = 0L) : RemoteEvent()
    data class PlayDirectUrl(val url: String, val title: String, val referer: String = "") : RemoteEvent()
    data class SearchBili(val query: String) : RemoteEvent()
    data object ConfigUpdated : RemoteEvent()
}

interface RemoteListener {
    fun onRemoteEvent(event: RemoteEvent)
}

object RemoteBus {
    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile
    var currentScreen: String = "home"

    @Volatile
    var currentTitle: String = "主頁"

    @Volatile
    private var activeListener: RemoteListener? = null

    fun attach(listener: RemoteListener, screen: String, title: String) {
        activeListener = listener
        currentScreen = screen
        currentTitle = title
    }

    fun detach(listener: RemoteListener) {
        if (activeListener === listener) {
            activeListener = null
        }
    }

    fun post(event: RemoteEvent) {
        mainHandler.post {
            activeListener?.onRemoteEvent(event)
        }
    }
}
