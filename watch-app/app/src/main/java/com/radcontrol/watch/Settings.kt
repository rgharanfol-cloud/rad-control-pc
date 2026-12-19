package com.radcontrol.watch

import android.content.Context
import android.os.Build
import java.util.UUID

class Settings(ctx: Context) {
    private val p = ctx.getSharedPreferences("radc", Context.MODE_PRIVATE)

    @Volatile var speed: Int = p.getInt("speed", 5)
        set(v) { field = v.coerceIn(1, 10); p.edit().putInt("speed", field).apply() }

    @Volatile var pinch: Int = p.getInt("pinch", 6)
        set(v) { field = v.coerceIn(1, 10); p.edit().putInt("pinch", field).apply() }

    @Volatile var invX: Boolean = p.getBoolean("invx", false)
        set(v) { field = v; p.edit().putBoolean("invx", v).apply() }

    @Volatile var invY: Boolean = p.getBoolean("invy", false)
        set(v) { field = v; p.edit().putBoolean("invy", v).apply() }

    /** 0 = Sweep (wrist yaw), 1 = Twist (forearm roll) for the horizontal axis */
    @Volatile var mode: Int = p.getInt("mode", 0)
        set(v) { field = v; p.edit().putInt("mode", v).apply() }

    @Volatile var presence: Boolean = p.getBoolean("presence", false)
        set(v) { field = v; p.edit().putBoolean("presence", v).apply() }

    @Volatile var hrShare: Boolean = p.getBoolean("hr", false)
        set(v) { field = v; p.edit().putBoolean("hr", v).apply() }

    @Volatile var langFa: Boolean = p.getBoolean("fa", true)
        set(v) { field = v; p.edit().putBoolean("fa", v).apply() }

    @Volatile var presentMin: Int = p.getInt("pmin", 20)
        set(v) { field = v.coerceIn(1, 180); p.edit().putInt("pmin", field).apply() }

    var lastPcIp: String?
        get() = p.getString("ip", null)
        set(v) { p.edit().putString("ip", v).apply() }

    val deviceId: String = p.getString("id", null) ?: UUID.randomUUID().toString().take(8).also {
        p.edit().putString("id", it).apply()
    }

    val deviceName: String = ("Watch " + Build.MODEL).replace("|", "_")
}
