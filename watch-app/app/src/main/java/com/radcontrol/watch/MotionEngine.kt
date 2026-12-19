package com.radcontrol.watch

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.HandlerThread
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

enum class PinchMode { CLICK, MACRO, PRESENT, GAME }

/**
 * Wrist-motion engine.
 *  - Gyroscope      -> cursor movement (when tracking)
 *  - Accelerometer  -> pinch detection (high-pass spike detector) and wrist tilt (game stick)
 */
class MotionEngine(
    ctx: Context,
    private val link: Link,
    private val st: Settings,
    private val onEvent: (String) -> Unit
) : SensorEventListener {

    private val sm = ctx.getSystemService(SensorManager::class.java)
    private val gyro: Sensor? = sm.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
    private val acc: Sensor? = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    private val th = HandlerThread("radc-sensors").also { it.start() }
    private val h = Handler(th.looper)

    @Volatile var tracking = false
    @Volatile var pinchMode = PinchMode.CLICK
    @Volatile var tilt = false
    @Volatile var peak = 0f
    @Volatile var pinchCount = 0
    private var running = false

    // gyro state
    private var lastGyroT = 0L
    private var accX = 0f
    private var accY = 0f
    private var lastSendMs = 0L
    @Volatile private var gyroMag = 0f
    private var freezeUntilNs = 0L

    // pinch state
    private var lastAccT = 0L
    private var lpX = 0f; private var lpY = 0f; private var lpZ = 0f
    private var bg = 0f
    private var lastSpikeNs = 0L
    private var group = 0
    private val finalizer = Runnable { finishGroup() }

    // tilt state
    private var lastStickMs = 0L
    private var lastSx = 999
    private var lastSy = 999

    fun start() {
        if (running) return
        running = true
        lastGyroT = 0; lastAccT = 0; accX = 0f; accY = 0f; lastSx = 999; lastSy = 999
        gyro?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_FASTEST, h) }
        acc?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_FASTEST, h) }
    }

    fun stop() {
        running = false
        tracking = false
        sm.unregisterListener(this)
        h.removeCallbacks(finalizer)
        group = 0
    }

    fun release() { stop(); th.quitSafely() }

    override fun onAccuracyChanged(s: Sensor?, a: Int) {}

    override fun onSensorChanged(e: SensorEvent) {
        if (e.sensor.type == Sensor.TYPE_GYROSCOPE) onGyro(e) else onAccel(e)
    }

    // ---------------- cursor ----------------
    private fun dz(v: Float): Float {
        val d = 0.05f
        return if (abs(v) < d) 0f else if (v > 0) v - d else v + d
    }

    private fun onGyro(e: SensorEvent) {
        val gx = e.values[0]; val gy = e.values[1]; val gz = e.values[2]
        gyroMag = sqrt(gx * gx + gy * gy + gz * gz)
        val t = e.timestamp
        if (lastGyroT == 0L) { lastGyroT = t; return }
        val dt = (t - lastGyroT) * 1e-9f
        lastGyroT = t
        if (dt <= 0f || dt > 0.1f || !tracking || t < freezeUntilNs) return

        var rx = if (st.mode == 0) -gz else gx
        var ry = gy
        if (st.invX) rx = -rx
        if (st.invY) ry = -ry
        rx = dz(rx); ry = dz(ry)
        val mag = sqrt(rx * rx + ry * ry)
        val gain = 1f + 0.6f * min(mag, 4f) / 4f
        val pxPerRad = 300f * st.speed
        accX += rx * dt * pxPerRad * gain
        accY += ry * dt * pxPerRad * gain

        val ms = t / 1_000_000
        if (ms - lastSendMs >= 16) {
            lastSendMs = ms
            val ix = accX.toInt(); val iy = accY.toInt()
            if (ix != 0 || iy != 0) {
                accX -= ix; accY -= iy
                link.send("M|$ix|$iy")
            }
        }
    }

    // ---------------- pinch + tilt ----------------
    private fun onAccel(e: SensorEvent) {
        val ax = e.values[0]; val ay = e.values[1]; val az = e.values[2]
        val t = e.timestamp
        if (lastAccT == 0L) { lastAccT = t; lpX = ax; lpY = ay; lpZ = az; return }
        val dt = (t - lastAccT) * 1e-9f
        lastAccT = t
        if (dt <= 0f || dt > 0.2f) return
        val a = dt / (0.25f + dt)
        lpX += a * (ax - lpX); lpY += a * (ay - lpY); lpZ += a * (az - lpZ)
        val hx = ax - lpX; val hy = ay - lpY; val hz = az - lpZ
        val m = sqrt(hx * hx + hy * hy + hz * hz)
        bg += dt / (1f + dt) * (min(m, 3f) - bg)
        peak = max(peak * 0.995f, m)

        if (tilt) sendStick(t)

        val thr = 0.65f - 0.055f * st.pinch
        val quiet = gyroMag < 2.0f
        if (quiet && m > max(thr, 4f * bg) && t - lastSpikeNs > 100_000_000L) {
            lastSpikeNs = t
            freezeUntilNs = t + 250_000_000L
            pinchCount++
            onEvent("spike")
            if (pinchMode == PinchMode.GAME) {
                link.send("P|F")
                onEvent("F")
                return
            }
            group++
            h.removeCallbacks(finalizer)
            h.postDelayed(finalizer, 420)
        }
    }

    private fun sendStick(t: Long) {
        var sx = (lpY / 5f).coerceIn(-1f, 1f)
        var sy = (-lpX / 5f).coerceIn(-1f, 1f)
        if (st.invX) sx = -sx
        if (st.invY) sy = -sy
        var ix = (sx * 100).toInt(); var iy = (sy * 100).toInt()
        if (abs(ix) < 12) ix = 0
        if (abs(iy) < 12) iy = 0
        val ms = t / 1_000_000
        if (ms - lastStickMs >= 33 && (ix != lastSx || iy != lastSy || ms - lastStickMs >= 200)) {
            lastStickMs = ms; lastSx = ix; lastSy = iy
            link.send("J|$ix|$iy")
        }
    }

    private fun finishGroup() {
        val n = group
        group = 0
        when (pinchMode) {
            PinchMode.CLICK -> when {
                n == 2 -> { if (tracking) link.send("C|L"); onEvent("L") }
                n in 3..5 -> { if (tracking) link.send("C|R"); onEvent("R") }
            }
            PinchMode.MACRO -> if (n in 1..5) { link.send("G|$n"); onEvent("G$n") }
            PinchMode.PRESENT -> when (n) {
                1 -> { link.send("K|NEXT"); onEvent("NEXT") }
                2 -> { link.send("K|PREV"); onEvent("PREV") }
            }
            PinchMode.GAME -> {}
        }
    }
}
