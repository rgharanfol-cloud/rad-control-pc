package com.radcontrol.watch

import android.content.Context

/** Process-wide singletons so the link survives while the app runs in the background. */
object Hub {
    lateinit var st: Settings
    lateinit var link: Link
    @Volatile var foreground = false
    private var ready = false

    fun init(ctx: Context) {
        if (ready) return
        val app = ctx.applicationContext
        st = Settings(app)
        link = Link(app, st)
        ready = true
    }
}
