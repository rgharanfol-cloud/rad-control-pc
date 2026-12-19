package com.radcontrol.tv

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.Gravity
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

class MainActivity : Activity() {
    private val ui = Handler(Looper.getMainLooper())
    private lateinit var svc: TextView
    private lateinit var watch: TextView
    private lateinit var ask: TextView
    private lateinit var askRow: LinearLayout

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun tv(t: String, size: Float, color: Int) = TextView(this).apply {
        text = t; textSize = size; setTextColor(color); gravity = Gravity.CENTER
    }

    private fun btn(t: String, color: Int, click: () -> Unit) = Button(this).apply {
        text = t; setTextColor(Color.WHITE); isAllCaps = false; textSize = 18f
        background = GradientDrawable().apply { cornerRadius = dp(8).toFloat(); setColor(color) }
        setPadding(dp(28), dp(10), dp(28), dp(10))
        layoutParams = LinearLayout.LayoutParams(-2, -2).apply { setMargins(dp(10), dp(8), dp(10), dp(8)) }
        setOnClickListener { click() }
        isFocusable = true
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setBackgroundDrawable(ColorDrawable(Color.BLACK))
        val c = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
            setPadding(dp(40), dp(24), dp(40), dp(24))
        }
        c.addView(ImageView(this).apply {
            setImageResource(R.drawable.logo)
            layoutParams = LinearLayout.LayoutParams(dp(110), dp(110))
        })
        c.addView(tv("RAD CONTROL for TV", 26f, Color.parseColor("#E10600")).apply { setTypeface(typeface, Typeface.BOLD) })
        svc = tv("", 18f, Color.WHITE)
        watch = tv("", 18f, Color.GRAY)
        c.addView(svc); c.addView(watch)
        ask = tv("", 20f, Color.YELLOW)
        askRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER
            addView(btn("Allow", Color.parseColor("#2E7D32")) { RadService.decide(this@MainActivity, true) })
            addView(btn("Deny", Color.parseColor("#B71C1C")) { RadService.decide(this@MainActivity, false) })
        }
        c.addView(ask); c.addView(askRow)
        c.addView(btn("Open Accessibility settings", Color.parseColor("#D50000")) {
            try { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) } catch (e: Exception) {}
        })
        c.addView(tv(
            "1) Turn ON the 'Rad Control' accessibility service.\n" +
            "2) On the watch: Settings > Control > TV, then press START.\n" +
            "3) Allow the watch here the first time.\n\n" +
            "Left click = tap   |   Right click = Back   |   Bezel = scroll\n" +
            "Macros: 1 Play/Pause, 2 Vol+, 3 Vol-, 4 Mute, 5 Home\n" +
            "Voice: text is typed into the focused text field", 14f, Color.GRAY))
        setContentView(c)
    }

    override fun onResume() { super.onResume(); ui.post(tick) }
    override fun onPause() { super.onPause(); ui.removeCallbacks(tick) }

    private val tick = object : Runnable {
        override fun run() {
            val on = RadService.isEnabled(this@MainActivity)
            svc.text = if (on) "Service: ON" else "Service: OFF - enable it in Accessibility settings"
            svc.setTextColor(if (on) Color.parseColor("#31D158") else Color.parseColor("#FF5252"))
            val connected = SystemClock.elapsedRealtime() - RadService.lastSeen < 5000 && RadService.lastSeen != 0L
            watch.text = if (connected) "Watch connected: ${RadService.watchName}" else "Waiting for watch..."
            val pid = RadService.pendingId
            ask.text = if (pid != null) "Allow '${RadService.pendingName}' to control this TV?" else ""
            askRow.visibility = if (pid != null) android.view.View.VISIBLE else android.view.View.GONE
            ui.postDelayed(this, 500)
        }
    }
}
