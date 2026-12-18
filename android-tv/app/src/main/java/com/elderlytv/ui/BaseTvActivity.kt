package com.elderlytv.ui

import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.appcompat.app.AppCompatActivity
import com.elderlytv.data.LiveChannel
import com.elderlytv.server.RemoteBus
import com.elderlytv.server.RemoteEvent
import com.elderlytv.server.RemoteListener

abstract class BaseTvActivity : AppCompatActivity(), RemoteListener {

    abstract val screenName: String
    open val screenTitle: String get() = "極簡電視"

    private var cursorView: View? = null
    private var cursorX = -1f
    private var cursorY = -1f
    private val cursorHandler = Handler(Looper.getMainLooper())
    private val hideCursorRunnable = Runnable { cursorView?.visibility = View.GONE }

    override fun onResume() {
        super.onResume()
        RemoteBus.attach(this, screenName, screenTitle)
    }

    override fun onPause() {
        cursorHandler.removeCallbacks(hideCursorRunnable)
        RemoteBus.detach(this)
        super.onPause()
    }

    override fun onRemoteEvent(event: RemoteEvent) {
        when (event) {
            is RemoteEvent.Mouse -> handleMouseEvent(event)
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

    private fun ensureCursor(): View {
        cursorView?.let { return it }
        val root = window.decorView as ViewGroup
        val size = (28 * resources.displayMetrics.density).toInt()
        val dot = View(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(0xEEFFFFFF.toInt())
                setStroke((3 * resources.displayMetrics.density).toInt(), Color.parseColor("#F6D379"))
            }
            visibility = View.GONE
            isClickable = false
            isFocusable = false
        }
        val lp = FrameLayout.LayoutParams(size, size, Gravity.TOP or Gravity.START)
        root.addView(dot, lp)
        cursorView = dot
        if (cursorX < 0f || cursorY < 0f) {
            cursorX = root.width / 2f
            cursorY = root.height / 2f
        }
        return dot
    }

    private fun handleMouseEvent(e: RemoteEvent.Mouse) {
        val root = window.decorView as ViewGroup
        val w = root.width.coerceAtLeast(1).toFloat()
        val h = root.height.coerceAtLeast(1).toFloat()
        val dot = ensureCursor()

        if (cursorX < 0f || cursorY < 0f) {
            cursorX = w / 2f
            cursorY = h / 2f
        }
        if (e.dx != 0f || e.dy != 0f) {
            cursorX = (cursorX + e.dx * 1.8f).coerceIn(0f, w - 1f)
            cursorY = (cursorY + e.dy * 1.8f).coerceIn(0f, h - 1f)
        }

        dot.translationX = cursorX - dot.width / 2f
        dot.translationY = cursorY - dot.height / 2f
        dot.visibility = View.VISIBLE
        cursorHandler.removeCallbacks(hideCursorRunnable)
        cursorHandler.postDelayed(hideCursorRunnable, 6000)

        when (e.btn) {
            1 -> {
                val now = SystemClock.uptimeMillis()
                val down = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, cursorX, cursorY, 0)
                val up = MotionEvent.obtain(now, now + 40, MotionEvent.ACTION_UP, cursorX, cursorY, 0)
                root.dispatchTouchEvent(down)
                root.dispatchTouchEvent(up)
                down.recycle()
                up.recycle()
            }
            3 -> {
                if (!onCustomCommand("back")) handleDefaultCommand("back")
            }
        }

        if (e.scroll != 0) {
            val scrolled = scrollTargetAt(root, cursorX.toInt(), cursorY.toInt(), e.scroll * 55)
            if (!scrolled) {
                if (e.scroll < 0) sendKey(KeyEvent.KEYCODE_DPAD_UP)
                else sendKey(KeyEvent.KEYCODE_DPAD_DOWN)
            }
        }
    }

    private fun scrollTargetAt(view: View, x: Int, y: Int, dy: Int): Boolean {
        if (view.visibility != View.VISIBLE) return false
        val loc = IntArray(2)
        view.getLocationOnScreen(loc)
        val inside = x >= loc[0] && x <= loc[0] + view.width && y >= loc[1] && y <= loc[1] + view.height
        if (!inside) return false
        if (view is ViewGroup) {
            for (i in view.childCount - 1 downTo 0) {
                if (scrollTargetAt(view.getChildAt(i), x, y, dy)) return true
            }
        }
        if (view.canScrollVertically(if (dy > 0) 1 else -1)) {
            if (view is androidx.recyclerview.widget.RecyclerView) {
                view.smoothScrollBy(0, dy)
            } else {
                view.scrollBy(0, dy)
            }
            return true
        }
        return false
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
            "dduan" -> {
                if (this !is DduanActivity) {
                    startActivity(Intent(this, DduanActivity::class.java))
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
        if (currentFocus == null) {
            window.decorView.requestFocus()
        }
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
