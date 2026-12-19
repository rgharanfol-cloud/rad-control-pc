package com.radcontrol.tv

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.media.AudioManager
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.util.Base64
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress

/**
 * Rad Control TV receiver. Speaks the same UDP protocol as the PC app and turns it into
 * an on-screen pointer, taps, swipes, media keys and text entry (through accessibility).
 */
class RadService : AccessibilityService() {

    companion object {
        const val PORT = 48620
        @Volatile var instance: RadService? = null
        @Volatile var pendingId: String? = null
        @Volatile var pendingName: String = ""
        @Volatile var lastSeen = 0L
        @Volatile var watchName = ""

        fun decide(ctx: Context, allow: Boolean) {
            val id = pendingId ?: return
            val p = ctx.getSharedPreferences("radtv", Context.MODE_PRIVATE)
            val key = if (allow) "allowed" else "denied"
            val set = HashSet(p.getStringSet(key, emptySet())!!)
            set.add(id)
            p.edit().putStringSet(key, set).apply()
            pendingId = null
        }

        fun isEnabled(ctx: Context): Boolean {
            val s = Settings.Secure.getString(ctx.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: return false
            return s.contains(ctx.packageName + "/")
        }
    }

    private val main = Handler(Looper.getMainLooper())
    private lateinit var wm: WindowManager
    private lateinit var audio: AudioManager
    private var cursorView: View? = null
    private var lp: WindowManager.LayoutParams? = null
    private var cx = 0f
    private var cy = 0f
    private var sw = 1920
    private var sh = 1080
    private var scale = 1f

    @Volatile private var socket: DatagramSocket? = null
    private var mcLock: WifiManager.MulticastLock? = null

    private val tvName: String get() = ("TV " + Build.MODEL).replace("|", "_")

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        audio = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val dm = resources.displayMetrics
        sw = dm.widthPixels; sh = dm.heightPixels
        scale = sw / 1920f
        cx = sw / 2f; cy = sh / 2f
        addCursor()
        try {
            val w = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            mcLock = w.createMulticastLock("radc").also { it.setReferenceCounted(false); it.acquire() }
        } catch (e: Exception) {}
        startServer()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        instance = null
        try { socket?.close() } catch (e: Exception) {}
        socket = null
        try { mcLock?.release() } catch (e: Exception) {}
        try { cursorView?.let { wm.removeView(it) } } catch (e: Exception) {}
        cursorView = null
        return super.onUnbind(intent)
    }

    // ---------------- cursor overlay ----------------
    private fun addCursor() {
        val size = (28 * resources.displayMetrics.density).toInt().coerceAtLeast(40)
        val v = object : View(this) {
            val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
            val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#D50000"); style = Paint.Style.STROKE; strokeWidth = 4f
            }
            override fun onDraw(c: Canvas) {
                val s = width.toFloat()
                val path = Path().apply {
                    moveTo(2f, 2f); lineTo(2f, s * 0.85f); lineTo(s * 0.30f, s * 0.62f)
                    lineTo(s * 0.52f, s * 0.95f); lineTo(s * 0.66f, s * 0.87f)
                    lineTo(s * 0.45f, s * 0.55f); lineTo(s * 0.80f, s * 0.55f); close()
                }
                c.drawPath(path, fill)
                c.drawPath(path, edge)
            }
        }
        val params = WindowManager.LayoutParams(
            size, size,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.TOP or Gravity.START; x = cx.toInt(); y = cy.toInt() }
        cursorView = v
        lp = params
        wm.addView(v, params)
    }

    private fun moveCursor(dx: Int, dy: Int) {
        cx = (cx + dx * scale).coerceIn(0f, sw - 1f)
        cy = (cy + dy * scale).coerceIn(0f, sh - 1f)
        val p = lp ?: return
        p.x = cx.toInt(); p.y = cy.toInt()
        try { cursorView?.let { wm.updateViewLayout(it, p) } } catch (e: Exception) {}
    }

    // ---------------- actions ----------------
    private fun tap() {
        val path = Path().apply { moveTo(cx + 2f, cy + 2f) }
        val g = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 60)).build()
        dispatchGesture(g, null, null)
    }

    private fun scroll(n: Int) {
        val dist = (n * 320).coerceIn(-900, 900).toFloat()
        val y2 = (cy + dist).coerceIn(5f, sh - 5f)
        val path = Path().apply { moveTo(cx, cy); lineTo(cx, y2) }
        val g = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 280)).build()
        dispatchGesture(g, null, null)
    }

    private fun mediaKey(code: Int) {
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
    }

    private fun volume(dir: Int) {
        audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, dir, AudioManager.FLAG_SHOW_UI)
    }

    private fun typeText(text: String) {
        val node = rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: return
        var old = node.text?.toString() ?: ""
        if (Build.VERSION.SDK_INT >= 26 && node.isShowingHintText) old = ""
        val args = Bundle()
        args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, old + text)
        node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    private fun backspace() {
        val node = rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        val old = node?.text?.toString() ?: ""
        if (node != null && old.isNotEmpty() && !(Build.VERSION.SDK_INT >= 26 && node.isShowingHintText)) {
            val args = Bundle()
            args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, old.dropLast(1))
            node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        } else performGlobalAction(GLOBAL_ACTION_BACK)
    }

    private fun macro(n: Int) {
        when (n) {
            1 -> mediaKey(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
            2 -> volume(AudioManager.ADJUST_RAISE)
            3 -> volume(AudioManager.ADJUST_LOWER)
            4 -> volume(AudioManager.ADJUST_TOGGLE_MUTE)
            5 -> performGlobalAction(GLOBAL_ACTION_HOME)
        }
    }

    // ---------------- network ----------------
    private fun startServer() {
        Thread {
            try {
                val s = DatagramSocket(null)
                s.reuseAddress = true
                s.bind(java.net.InetSocketAddress(PORT))
                socket = s
                val buf = ByteArray(2048)
                while (socket === s) {
                    try {
                        val pk = DatagramPacket(buf, buf.size)
                        s.receive(pk)
                        handle(String(pk.data, 0, pk.length, Charsets.UTF_8), pk.address, pk.port)
                    } catch (e: Exception) { if (socket !== s) break }
                }
            } catch (e: Exception) {}
        }.start()
    }

    private fun reply(to: InetAddress, port: Int, state: String) {
        try {
            val b = "RADC1|ACK|$tvName|$state|TV".toByteArray(Charsets.UTF_8)
            socket?.send(DatagramPacket(b, b.size, to, port))
        } catch (e: Exception) {}
    }

    private fun handle(text: String, from: InetAddress, port: Int) {
        val p = text.trim().split("|")
        if (p.size < 3 || p[0] != "RADC1") return
        val id = p[1]; val cmd = p[2]
        val prefs = getSharedPreferences("radtv", Context.MODE_PRIVATE)
        val allowed = prefs.getStringSet("allowed", emptySet())!!
        val denied = prefs.getStringSet("denied", emptySet())!!
        if (cmd == "HELLO") {
            val name = p.getOrNull(3) ?: "watch"
            val state = when {
                id in allowed -> "OK"
                id in denied -> "DENIED"
                else -> { if (pendingId == null) { pendingId = id; pendingName = name }; "PENDING" }
            }
            if (state == "OK") { lastSeen = SystemClock.elapsedRealtime(); watchName = name }
            reply(from, port, state)
            return
        }
        if (id !in allowed) return
        lastSeen = SystemClock.elapsedRealtime()
        when (cmd) {
            "M" -> if (p.size >= 5) { val dx = p[3].toInt(); val dy = p[4].toInt(); main.post { moveCursor(dx, dy) } }
            "C" -> if (p.size >= 4) main.post { if (p[3] == "L") tap() else performGlobalAction(GLOBAL_ACTION_BACK) }
            "S" -> if (p.size >= 4) { val n = p[3].toInt(); main.post { scroll(n) } }
            "G" -> if (p.size >= 4) { val n = p[3].toInt(); main.post { macro(n) } }
            "K" -> if (p.size >= 4) main.post {
                when (p[3]) {
                    "NEXT" -> mediaKey(KeyEvent.KEYCODE_MEDIA_NEXT)
                    "PREV" -> mediaKey(KeyEvent.KEYCODE_MEDIA_PREVIOUS)
                    "START" -> mediaKey(KeyEvent.KEYCODE_MEDIA_PLAY)
                    "END" -> performGlobalAction(GLOBAL_ACTION_BACK)
                    "BLACK" -> performGlobalAction(GLOBAL_ACTION_HOME)
                    "ENTER" -> tap()
                    "BKSP" -> backspace()
                }
            }
            "T" -> if (p.size >= 5) {
                val txt = String(Base64.decode(p[4], Base64.DEFAULT), Charsets.UTF_8)
                main.post { typeText(txt) }
            }
        }
    }
}
