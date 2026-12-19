package com.radcontrol.watch

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.speech.RecognizerIntent
import android.util.Base64
import android.view.Gravity
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {

    private val RED = Color.parseColor("#D50000")
    private val GRAY = Color.parseColor("#2A2A2A")
    private val GREEN = Color.parseColor("#31D158")

    enum class Page { MAIN, SETTINGS, PRESENT, MACRO, GAME, VOICE, HEALTH }

    private lateinit var st: Settings
    private lateinit var link: Link
    private lateinit var engine: MotionEngine
    private lateinit var vib: Vibrator
    private val ui = Handler(Looper.getMainLooper())

    private val views = HashMap<Page, View>()
    private val fb = HashMap<Page, TextView>()
    private val fbDefault = HashMap<Page, String>()
    private var page = Page.MAIN

    private lateinit var status: TextView
    private lateinit var startBtn: Button
    private lateinit var dragBtn: Button
    private lateinit var laserBtn: Button
    private lateinit var timerText: TextView
    private lateinit var timerBtn: Button
    private lateinit var live: TextView
    private lateinit var voiceText: TextView
    private lateinit var hrText: TextView
    private lateinit var hrBtn: Button

    private var dragging = false
    private var laserOn = false
    private var skipLinkStop = false

    // timer
    private var timerEnd = 0L
    private var warned5 = false
    private var warned1 = false

    // heart rate
    private lateinit var sm: SensorManager
    private var hrRunning = false
    private var lastHrSend = 0L

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    // ================= lifecycle =================
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setBackgroundDrawable(ColorDrawable(Color.BLACK))
        Hub.init(this)
        st = Hub.st
        link = Hub.link
        sm = getSystemService(SensorManager::class.java)
        vib = getSystemService(Vibrator::class.java)
        link.listener = { s, name -> runOnUiThread { showState(s, name) } }
        link.onCommand = { c -> runOnUiThread { handleCommand(c) } }
        engine = MotionEngine(this, link, st) { ev -> onEngineEvent(ev) }

        views[Page.MAIN] = buildMain()
        views[Page.SETTINGS] = buildSettings()
        views[Page.PRESENT] = buildPresent()
        views[Page.MACRO] = buildMacro()
        views[Page.GAME] = buildGame()
        views[Page.VOICE] = buildVoice()
        views[Page.HEALTH] = buildHealth()
        setContentView(views[Page.MAIN])
        views[Page.MAIN]?.requestFocus()
        if (st.presence) startPresence()
    }

    override fun onResume() {
        super.onResume()
        Hub.foreground = true
        skipLinkStop = false
        link.start()
        showState(link.state, link.pcName)
        engineForPage()
        if (st.hrShare) startHr()
        ui.post(liveTick)
    }

    override fun onPause() {
        super.onPause()
        Hub.foreground = false
        ui.removeCallbacks(liveTick)
        stopTracking()
        engine.stop()
        stopHr()
        if (!st.presence && !skipLinkStop) link.stop()
    }

    override fun onDestroy() {
        super.onDestroy()
        link.listener = null
        link.onCommand = null
        ui.removeCallbacksAndMessages(null)
        engine.release()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (page != Page.MAIN) go(Page.MAIN) else super.onBackPressed()
    }

    // ================= bezel = scroll wheel =================
    override fun dispatchGenericMotionEvent(ev: MotionEvent): Boolean {
        if (engine.tracking && ev.action == MotionEvent.ACTION_SCROLL &&
            ev.isFromSource(InputDevice.SOURCE_ROTARY_ENCODER)) {
            val v = ev.getAxisValue(MotionEvent.AXIS_SCROLL)
            if (v != 0f) link.sendAsync("S|" + (if (v > 0) 1 else -1))
            return true
        }
        return super.dispatchGenericMotionEvent(ev)
    }

    // ================= UI helpers =================
    private fun tv(text: String, size: Float, color: Int): TextView = TextView(this).apply {
        this.text = text; textSize = size; setTextColor(color); gravity = Gravity.CENTER
    }

    private fun btn(text: String, color: Int, w: Int, h: Int, click: (Button) -> Unit): Button =
        Button(this).apply {
            this.text = text
            setTextColor(Color.WHITE); textSize = 13f; isAllCaps = false
            background = GradientDrawable().apply { cornerRadius = dp(22).toFloat(); setColor(color) }
            setPadding(0, 0, 0, 0); minHeight = 0; minWidth = 0; minimumHeight = 0; minimumWidth = 0
            layoutParams = LinearLayout.LayoutParams(dp(w), dp(h)).apply { setMargins(dp(3), dp(3), dp(3), dp(3)) }
            setOnClickListener { click(this) }
        }

    private fun recolor(b: Button, color: Int) { (b.background as GradientDrawable).setColor(color) }

    private fun row(vararg v: View): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER
        v.forEach { addView(it) }
    }

    private fun scrollPage(content: LinearLayout): ScrollView {
        content.orientation = LinearLayout.VERTICAL
        content.gravity = Gravity.CENTER_HORIZONTAL
        content.setPadding(dp(18), dp(34), dp(18), dp(44))
        return ScrollView(this).apply {
            setBackgroundColor(Color.BLACK); isFocusable = true; isFocusableInTouchMode = true
            addView(content)
        }
    }

    private fun header(c: LinearLayout, title: String, p: Page, hint: String) {
        c.addView(tv(title, 13f, RED).apply { setTypeface(typeface, Typeface.BOLD) })
        val f = tv(hint, 10f, Color.GRAY)
        fb[p] = f; fbDefault[p] = hint
        c.addView(f)
    }

    private fun backBtn(): Button = btn("Back", RED, 110, 36) { go(Page.MAIN) }

    private fun stepper(title: String, get: () -> Int, set: (Int) -> Unit, step: Int = 1): View {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER }
        box.addView(tv(title, 11f, Color.GRAY))
        val value = tv(get().toString(), 16f, Color.WHITE).apply { layoutParams = LinearLayout.LayoutParams(dp(40), -2) }
        box.addView(row(
            btn("-", GRAY, 40, 34) { set(get() - step); value.text = get().toString() },
            value,
            btn("+", GRAY, 40, 34) { set(get() + step); value.text = get().toString() }))
        return box
    }

    private fun onOff(b: Boolean) = if (b) "ON" else "OFF"
    private fun modeName() = if (st.mode == 0) "Sweep" else "Twist"

    // ================= pages =================
    private fun buildMain(): View {
        val c = LinearLayout(this)
        c.addView(ImageView(this).apply {
            setImageResource(R.drawable.logo)
            layoutParams = LinearLayout.LayoutParams(dp(60), dp(60))
        })
        c.addView(tv("RAD CONTROL", 13f, RED).apply { setTypeface(typeface, Typeface.BOLD) })
        status = tv("Searching PC...", 12f, Color.GRAY)
        fb[Page.MAIN] = status
        c.addView(status)
        startBtn = btn("START", RED, 150, 44) { toggleTracking() }
        c.addView(startBtn)
        dragBtn = btn("Drag", GRAY, 52, 38) { toggleDrag() }
        c.addView(row(
            btn("Left", GRAY, 52, 38) { link.sendAsync("C|L"); buzz(25) },
            btn("Right", GRAY, 52, 38) { link.sendAsync("C|R"); buzz(25) },
            dragBtn))
        c.addView(row(btn("Present", GRAY, 88, 34) { go(Page.PRESENT) }, btn("Macros", GRAY, 88, 34) { go(Page.MACRO) }))
        c.addView(row(btn("Game", GRAY, 88, 34) { go(Page.GAME) }, btn("Voice", GRAY, 88, 34) { go(Page.VOICE) }))
        c.addView(row(btn("Health", GRAY, 88, 34) { go(Page.HEALTH) }, btn("Settings", GRAY, 88, 34) { go(Page.SETTINGS) }))
        c.addView(tv("Pinch x2 = click\nPinch x3 = right click\nBezel = scroll", 10f, Color.DKGRAY).apply {
            setPadding(0, dp(6), 0, 0)
        })
        return scrollPage(c)
    }

    private fun buildSettings(): View {
        val c = LinearLayout(this)
        c.addView(tv("SETTINGS", 13f, RED))
        c.addView(stepper("Cursor speed", { st.speed }, { st.speed = it }))
        c.addView(stepper("Pinch sensitivity", { st.pinch }, { st.pinch = it }))
        live = tv("peak 0.00   pinches 0", 11f, GREEN)
        c.addView(live)
        c.addView(btn("Invert X: ${onOff(st.invX)}", GRAY, 130, 34) { st.invX = !st.invX; it.text = "Invert X: ${onOff(st.invX)}" })
        c.addView(btn("Invert Y: ${onOff(st.invY)}", GRAY, 130, 34) { st.invY = !st.invY; it.text = "Invert Y: ${onOff(st.invY)}" })
        c.addView(btn("Horizontal: ${modeName()}", GRAY, 150, 34) { st.mode = 1 - st.mode; it.text = "Horizontal: ${modeName()}" })
        c.addView(btn("Background link: ${onOff(st.presence)}", GRAY, 170, 34) {
            st.presence = !st.presence
            it.text = "Background link: ${onOff(st.presence)}"
            if (st.presence) startPresence() else stopPresence()
        })
        c.addView(backBtn())
        return scrollPage(c)
    }

    private fun buildPresent(): View {
        val c = LinearLayout(this)
        header(c, "PRESENT", Page.PRESENT, "Pinch x1 = next, x2 = back")
        c.addView(row(btn("< Prev", GRAY, 84, 44) { link.sendAsync("K|PREV"); buzz(20) },
            btn("Next >", RED, 84, 44) { link.sendAsync("K|NEXT"); buzz(20) }))
        c.addView(row(btn("Start", GRAY, 58, 34) { link.sendAsync("K|START") },
            btn("End", GRAY, 58, 34) { link.sendAsync("K|END") },
            btn("Black", GRAY, 58, 34) { link.sendAsync("K|BLACK") }))
        laserBtn = btn("Laser: OFF", GRAY, 130, 34) { setLaser(!laserOn) }
        c.addView(laserBtn)
        timerText = tv("--:--", 22f, Color.WHITE)
        c.addView(timerText)
        c.addView(stepper("Timer (minutes)", { st.presentMin }, { st.presentMin = it }, 5))
        timerBtn = btn("Start timer", GRAY, 130, 34) { toggleTimer() }
        c.addView(timerBtn)
        c.addView(backBtn())
        return scrollPage(c)
    }

    private fun buildMacro(): View {
        val c = LinearLayout(this)
        header(c, "MACROS", Page.MACRO, "Pinch 1-5 times")
        c.addView(tv("Actions are set in the PC app.\nTap a number to run it.", 10f, Color.DKGRAY))
        c.addView(row(macroBtn(1), macroBtn(2), macroBtn(3)))
        c.addView(row(macroBtn(4), macroBtn(5)))
        c.addView(backBtn())
        return scrollPage(c)
    }

    private fun macroBtn(n: Int) = btn("$n", GRAY, 50, 44) { link.sendAsync("G|$n"); buzz(25); flash("Macro $n") }

    private fun buildGame(): View {
        val c = LinearLayout(this)
        header(c, "GAME", Page.GAME, "Tilt wrist = stick, pinch = fire")
        c.addView(row(padBtn("A", GREEN), padBtn("B", RED)))
        c.addView(row(padBtn("X", Color.parseColor("#1E88E5")), padBtn("Y", Color.parseColor("#FBC02D"))))
        c.addView(tv("Fix a reversed stick with\nInvert X / Y in Settings", 10f, Color.DKGRAY))
        c.addView(backBtn())
        return scrollPage(c)
    }

    private fun padBtn(name: String, color: Int): Button {
        val b = btn(name, color, 60, 52) { }
        b.setOnTouchListener { _, ev ->
            when (ev.action) {
                MotionEvent.ACTION_DOWN -> { link.sendAsync("P|$name|1"); buzz(15) }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> link.sendAsync("P|$name|0")
            }
            true
        }
        return b
    }

    private fun buildVoice(): View {
        val c = LinearLayout(this)
        header(c, "VOICE TYPING", Page.VOICE, "Text is typed on the PC")
        c.addView(btn("Speak", RED, 130, 44) { startVoice() })
        voiceText = tv("", 11f, Color.WHITE).apply { setPadding(0, dp(4), 0, dp(4)) }
        c.addView(voiceText)
        c.addView(btn("Language: ${if (st.langFa) "Persian" else "English"}", GRAY, 150, 34) {
            st.langFa = !st.langFa
            it.text = "Language: ${if (st.langFa) "Persian" else "English"}"
        })
        c.addView(row(btn("Enter", GRAY, 64, 34) { link.sendAsync("K|ENTER") },
            btn("Delete", GRAY, 64, 34) { link.sendAsync("K|BKSP") }))
        c.addView(backBtn())
        return scrollPage(c)
    }

    private fun buildHealth(): View {
        val c = LinearLayout(this)
        header(c, "HEALTH", Page.HEALTH, "Heart rate to PC, break alerts")
        hrText = tv("-- bpm", 26f, RED)
        c.addView(hrText)
        hrBtn = btn("Share heart rate: ${onOff(st.hrShare)}", GRAY, 180, 36) {
            st.hrShare = !st.hrShare
            it.text = "Share heart rate: ${onOff(st.hrShare)}"
            if (st.hrShare) startHr() else stopHr()
        }
        c.addView(hrBtn)
        c.addView(tv("The PC reminds you to take\nbreaks and buzzes the watch.", 10f, Color.DKGRAY))
        c.addView(backBtn())
        return scrollPage(c)
    }

    // ================= navigation =================
    private fun go(p: Page) {
        stopTracking()
        if (page == Page.GAME) { engine.tilt = false; link.sendAsync("MD|mouse") }
        page = p
        engine.pinchMode = when (p) {
            Page.PRESENT -> PinchMode.PRESENT
            Page.MACRO -> PinchMode.MACRO
            Page.GAME -> PinchMode.GAME
            else -> PinchMode.CLICK
        }
        if (p == Page.GAME) { engine.tilt = true; link.sendAsync("MD|game") }
        engineForPage()
        setContentView(views[p])
        views[p]?.requestFocus()
    }

    private fun engineForPage() {
        val needs = page == Page.SETTINGS || page == Page.PRESENT || page == Page.MACRO || page == Page.GAME
        if (needs) {
            engine.pinchMode = when (page) {
                Page.PRESENT -> PinchMode.PRESENT
                Page.MACRO -> PinchMode.MACRO
                Page.GAME -> PinchMode.GAME
                else -> PinchMode.CLICK
            }
            engine.tilt = page == Page.GAME
            engine.pinchCount = 0
            engine.start()
        } else if (!engine.tracking) {
            engine.stop()
        }
        if (page == Page.MAIN) window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    // ================= mouse tracking =================
    private fun toggleTracking() {
        if (engine.tracking) { stopTracking(); if (page == Page.MAIN) engine.stop() } else startTracking()
    }

    private fun startTracking() {
        engine.start()
        engine.tracking = true
        startBtn.text = "STOP"
        recolor(startBtn, GREEN)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        buzz(60)
    }

    private fun stopTracking() {
        val was = engine.tracking
        engine.tracking = false
        if (dragging) toggleDrag()
        if (laserOn) setLaser(false)
        startBtn.text = "START"
        recolor(startBtn, RED)
        if (was) buzz(30)
    }

    private fun setLaser(on: Boolean) {
        laserOn = on
        laserBtn.text = "Laser: ${onOff(on)}"
        recolor(laserBtn, if (on) RED else GRAY)
        link.sendAsync("L|" + (if (on) 1 else 0))
        if (on) { engine.start(); engine.tracking = true; buzz(30) } else { engine.tracking = false }
    }

    private fun toggleDrag() {
        dragging = !dragging
        link.sendAsync("B|" + (if (dragging) 1 else 0))
        dragBtn.text = if (dragging) "Drop" else "Drag"
        recolor(dragBtn, if (dragging) RED else GRAY)
        buzz(25)
    }

    // ================= presentation timer =================
    private fun toggleTimer() {
        if (timerEnd != 0L) {
            timerEnd = 0L
            ui.removeCallbacks(timerTick)
            timerText.text = "--:--"
            timerBtn.text = "Start timer"
            recolor(timerBtn, GRAY)
        } else {
            timerEnd = SystemClock.elapsedRealtime() + st.presentMin * 60_000L
            warned5 = false; warned1 = false
            timerBtn.text = "Stop timer"
            recolor(timerBtn, RED)
            timerTick.run()
        }
    }

    private val timerTick = object : Runnable {
        override fun run() {
            if (timerEnd == 0L) return
            val left = ((timerEnd - SystemClock.elapsedRealtime()) / 1000).toInt()
            if (left <= 0) {
                timerText.text = "00:00"
                try { vib.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 500, 200, 500, 200, 500), -1)) } catch (e: Exception) {}
                timerEnd = 0L
                timerBtn.text = "Start timer"
                recolor(timerBtn, GRAY)
                return
            }
            timerText.text = String.format("%02d:%02d", left / 60, left % 60)
            if (left <= 300 && !warned5) { warned5 = true; buzz(400) }
            if (left <= 60 && !warned1) { warned1 = true; try { vib.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 250, 150, 250), -1)) } catch (e: Exception) {} }
            ui.postDelayed(this, 1000)
        }
    }

    // ================= voice =================
    private fun startVoice() {
        val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, if (st.langFa) "fa-IR" else "en-US")
        try {
            skipLinkStop = true
            startActivityForResult(i, 77)
        } catch (e: Exception) {
            skipLinkStop = false
            Toast.makeText(this, "No voice input app on this watch", Toast.LENGTH_LONG).show()
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 77 && resultCode == RESULT_OK) {
            val t = data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
            if (!t.isNullOrBlank()) sendText(t)
        }
    }

    private fun sendText(text: String) {
        val t = text.take(300)
        voiceText.text = t
        if (link.state != Link.State.CONNECTED) { flash("PC not connected"); return }
        val b64 = Base64.encodeToString(t.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        link.sendTwice("T|${System.currentTimeMillis() % 1_000_000}|$b64")
        buzz(40)
        flash("Typed on PC")
    }

    // ================= heart rate =================
    private val hrListener = object : SensorEventListener {
        override fun onSensorChanged(e: SensorEvent) {
            val v = e.values[0]
            if (v <= 0f) return
            val now = SystemClock.elapsedRealtime()
            if (now - lastHrSend > 4000) { lastHrSend = now; link.sendAsync("H|${v.toInt()}") }
            runOnUiThread { hrText.text = "${v.toInt()} bpm" }
        }
        override fun onAccuracyChanged(s: Sensor?, a: Int) {}
    }

    private fun startHr() {
        if (hrRunning) return
        if (checkSelfPermission(Manifest.permission.BODY_SENSORS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.BODY_SENSORS), 7)
            return
        }
        val s = sm.getDefaultSensor(Sensor.TYPE_HEART_RATE)
        if (s == null) { flash("No heart-rate sensor"); return }
        hrRunning = sm.registerListener(hrListener, s, SensorManager.SENSOR_DELAY_NORMAL)
    }

    private fun stopHr() {
        if (!hrRunning) return
        sm.unregisterListener(hrListener)
        hrRunning = false
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 7 && grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED && st.hrShare) startHr()
    }

    // ================= background link =================
    private fun startPresence() {
        try { startForegroundService(Intent(this, PresenceService::class.java)) } catch (e: Exception) {}
    }

    private fun stopPresence() { stopService(Intent(this, PresenceService::class.java)) }

    // ================= feedback =================
    private fun buzz(ms: Long) {
        try { vib.vibrate(VibrationEffect.createOneShot(ms, VibrationEffect.DEFAULT_AMPLITUDE)) } catch (e: Exception) {}
    }

    private val restoreFb = Runnable {
        if (page == Page.MAIN) showState(link.state, link.pcName)
        else fb[page]?.let { it.text = fbDefault[page] ?: ""; it.setTextColor(Color.GRAY) }
    }

    private fun flash(msg: String) {
        val v = fb[page] ?: return
        v.text = msg
        v.setTextColor(RED)
        ui.removeCallbacks(restoreFb)
        ui.postDelayed(restoreFb, 800)
    }

    private fun onEngineEvent(ev: String) {
        val msg = when {
            ev == "L" -> "Left click"
            ev == "R" -> "Right click"
            ev == "F" -> "FIRE"
            ev == "NEXT" -> "Next slide"
            ev == "PREV" -> "Previous slide"
            ev.startsWith("G") -> "Macro " + ev.substring(1)
            else -> null
        }
        if (msg != null) { buzz(35); runOnUiThread { flash(msg) } }
    }

    /** Commands pushed by the PC (break reminders etc.). */
    private fun handleCommand(c: String) {
        val p = c.split("|")
        when (p[0]) {
            "BUZZ" -> buzz((p.getOrNull(1)?.toLongOrNull() ?: 300L).coerceIn(50L, 1500L))
            "MSG" -> Toast.makeText(this, p.drop(1).joinToString("|"), Toast.LENGTH_LONG).show()
        }
    }

    private fun showState(s: Link.State, name: String) {
        if (page != Page.MAIN) return
        when (s) {
            Link.State.NO_NETWORK -> { status.text = "Turn on watch Wi-Fi"; status.setTextColor(Color.GRAY) }
            Link.State.SEARCHING -> { status.text = "Searching PC..."; status.setTextColor(Color.GRAY) }
            Link.State.PENDING -> { status.text = "Approve on PC"; status.setTextColor(Color.YELLOW) }
            Link.State.DENIED -> { status.text = "Denied by PC"; status.setTextColor(RED) }
            Link.State.CONNECTED -> { status.text = "● $name"; status.setTextColor(GREEN) }
        }
        if (s == Link.State.CONNECTED) buzz(40)
    }

    private val liveTick = object : Runnable {
        override fun run() {
            if (page == Page.SETTINGS) live.text = String.format("peak %.2f   pinches %d", engine.peak, engine.pinchCount)
            ui.postDelayed(this, 200)
        }
    }
}
