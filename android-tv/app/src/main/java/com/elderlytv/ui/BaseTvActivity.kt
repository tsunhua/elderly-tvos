package com.elderlytv.ui

import android.content.Intent
import android.view.KeyEvent
import androidx.appcompat.app.AppCompatActivity
import com.elderlytv.data.LiveChannel
import com.elderlytv.server.RemoteBus
import com.elderlytv.server.RemoteEvent
import com.elderlytv.server.RemoteListener

abstract class BaseTvActivity : AppCompatActivity(), RemoteListener {

    abstract val screenName: String
    open val screenTitle: String get() = "極簡電視"

    override fun onResume() {
        super.onResume()
        RemoteBus.attach(this, screenName, screenTitle)
    }

    override fun onPause() {
        RemoteBus.detach(this)
        super.onPause()
    }

    override fun onRemoteEvent(event: RemoteEvent) {
        when (event) {
            is RemoteEvent.PlayChannel -> openLiveChannel(event.channel)
            is RemoteEvent.PlayBili -> openBiliPlayer(event.bvid, event.title, event.cid)
            is RemoteEvent.PlayDirectUrl -> openUrlPlayer(event.url, event.title, event.referer)
            is RemoteEvent.SearchBili -> openBiliSearch(event.query)
            is RemoteEvent.ConfigUpdated -> onConfigUpdated()
            is RemoteEvent.Command -> {
                if (!onCustomCommand(event.cmd)) {
                    handleDefaultCommand(event.cmd)
                }
            }
        }
    }

    protected open fun onCustomCommand(cmd: String): Boolean = false

    protected open fun onConfigUpdated() {}

    private fun handleDefaultCommand(cmd: String) {
        when (cmd) {
            "home" -> {
                if (this !is MainActivity) {
                    val i = Intent(this, MainActivity::class.java)
                    i.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    startActivity(i)
                }
            }
            "live" -> {
                if (this !is LiveActivity) {
                    startActivity(Intent(this, LiveActivity::class.java))
                }
            }
            "bili" -> {
                if (this !is BiliActivity) {
                    startActivity(Intent(this, BiliActivity::class.java))
                }
            }
            "back" -> {
                if (this !is MainActivity) finish()
            }
            "up" -> sendKey(KeyEvent.KEYCODE_DPAD_UP)
            "down" -> sendKey(KeyEvent.KEYCODE_DPAD_DOWN)
            "left" -> sendKey(KeyEvent.KEYCODE_DPAD_LEFT)
            "right" -> sendKey(KeyEvent.KEYCODE_DPAD_RIGHT)
            "enter" -> sendKey(KeyEvent.KEYCODE_DPAD_CENTER)
        }
    }

    protected fun sendKey(keyCode: Int) {
        dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
        dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
    }

    protected fun openLiveChannel(ch: LiveChannel) {
        val i = Intent(this, LiveActivity::class.java).apply {
            putExtra("play_url", ch.url)
            putExtra("play_name", ch.name)
            putExtra("play_group", ch.group)
            putExtra("play_ref", ch.referer)
            addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        startActivity(i)
    }

    protected fun openBiliPlayer(bvid: String, title: String, cid: Long = 0L) {
        val i = Intent(this, PlayerActivity::class.java).apply {
            putExtra("mode", "bili")
            putExtra("bvid", bvid)
            putExtra("cid", cid)
            putExtra("title", title)
        }
        startActivity(i)
    }

    protected fun openUrlPlayer(url: String, title: String, referer: String = "") {
        val i = Intent(this, PlayerActivity::class.java).apply {
            putExtra("mode", "url")
            putExtra("url", url)
            putExtra("title", title)
            putExtra("referer", referer)
        }
        startActivity(i)
    }

    protected fun openBiliSearch(query: String) {
        val i = Intent(this, BiliActivity::class.java).apply {
            putExtra("search_query", query)
            addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        startActivity(i)
    }
}
