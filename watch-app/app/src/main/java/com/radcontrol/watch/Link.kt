package com.radcontrol.watch

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress

/** UDP link to the PC: auto-discovery by broadcast, then unicast. */
class Link(private val ctx: Context, private val st: Settings) {
    enum class State { NO_NETWORK, SEARCHING, PENDING, DENIED, CONNECTED }

    companion object { const val PORT = 48620 }

    @Volatile var listener: ((State, String) -> Unit)? = null
    @Volatile var onCommand: ((String) -> Unit)? = null

    private val thread = HandlerThread("radc-net").also { it.start() }
    private val h = Handler(thread.looper)

    @Volatile private var socket: DatagramSocket? = null
    @Volatile private var pc: InetAddress? = null
    @Volatile private var lastAck = 0L
    @Volatile private var running = false
    @Volatile var state = State.NO_NETWORK
        private set
    @Volatile var pcName = ""
        private set

    private var cb: ConnectivityManager.NetworkCallback? = null

    private fun setState(s: State) {
        if (s != state) { state = s; listener?.invoke(s, pcName) }
    }

    fun start() {
        if (running) return
        running = true
        setState(State.NO_NETWORK)
        val cm = ctx.getSystemService(ConnectivityManager::class.java)
        val req = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build()
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) { h.post { openSocket(network) } }
            override fun onLost(network: Network) { h.post { closeSocket(); setState(State.NO_NETWORK) } }
        }
        cb = callback
        try { cm.requestNetwork(req, callback) } catch (e: Exception) { /* fallback below */ }
        h.postDelayed({ if (running && socket == null) openSocket(null) }, 5000)
        h.post(tick)
    }

    fun stop() {
        if (!running) return
        running = false
        h.removeCallbacksAndMessages(null)
        try { cb?.let { ctx.getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(it) } } catch (e: Exception) {}
        cb = null
        val s = socket
        val a = pc
        h.post {
            try {
                if (s != null && a != null) {
                    val b = "RADC1|${st.deviceId}|BYE".toByteArray()
                    s.send(DatagramPacket(b, b.size, a, PORT))
                }
            } catch (e: Exception) {}
            closeSocket()
        }
        pc = null
        lastAck = 0
        state = State.NO_NETWORK
    }

    private fun closeSocket() {
        try { socket?.close() } catch (e: Exception) {}
        socket = null
    }

    private fun openSocket(n: Network?) {
        if (!running) return
        closeSocket()
        try {
            val s = DatagramSocket()
            n?.bindSocket(s)
            s.broadcast = true
            socket = s
            setState(State.SEARCHING)
            Thread {
                val buf = ByteArray(1024)
                while (running && socket === s) {
                    try {
                        val pk = DatagramPacket(buf, buf.size)
                        s.receive(pk)
                        handle(String(pk.data, 0, pk.length, Charsets.UTF_8), pk.address)
                    } catch (e: Exception) { if (!running || socket !== s) break }
                }
            }.start()
        } catch (e: Exception) { setState(State.NO_NETWORK) }
    }

    private fun handle(text: String, from: InetAddress) {
        val p = text.trim().split("|")
        if (p.size < 3 || p[0] != "RADC1") return
        if (p[1] == "CMD") { onCommand?.invoke(p.drop(2).joinToString("|")); return }
        if (p.size < 4 || p[1] != "ACK") return
        pcName = p[2]
        pc = from
        lastAck = SystemClock.elapsedRealtime()
        when (p[3]) {
            "OK" -> { st.lastPcIp = from.hostAddress; setState(State.CONNECTED) }
            "DENIED" -> setState(State.DENIED)
            else -> setState(State.PENDING)
        }
    }

    private val tick = object : Runnable {
        override fun run() {
            if (!running) return
            val s = socket
            val alive = SystemClock.elapsedRealtime() - lastAck < 4000
            if (s != null) {
                if (!alive && state != State.NO_NETWORK) {
                    pc = null
                    if (state == State.CONNECTED) setState(State.SEARCHING)
                }
                sendHello(s, alive)
            }
            h.postDelayed(this, if (alive) 2000 else 1000)
        }
    }

    private fun sendHello(s: DatagramSocket, alive: Boolean) {
        val b = "RADC1|${st.deviceId}|HELLO|${st.deviceName}".toByteArray()
        val targets = ArrayList<InetAddress>()
        try { pc?.let { targets.add(it) } } catch (e: Exception) {}
        try { st.lastPcIp?.let { targets.add(InetAddress.getByName(it)) } } catch (e: Exception) {}
        if (!alive) {
            try { targets.add(InetAddress.getByName("255.255.255.255")) } catch (e: Exception) {}
            try {
                @Suppress("DEPRECATION")
                val d = (ctx.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager).dhcpInfo
                if (d != null && d.ipAddress != 0) {
                    val bc = (d.ipAddress and d.netmask) or d.netmask.inv()
                    targets.add(InetAddress.getByAddress(byteArrayOf(
                        (bc and 0xff).toByte(), ((bc shr 8) and 0xff).toByte(),
                        ((bc shr 16) and 0xff).toByte(), ((bc shr 24) and 0xff).toByte())))
                }
            } catch (e: Exception) {}
        }
        for (t in targets.distinct()) {
            try { s.send(DatagramPacket(b, b.size, t, PORT)) } catch (e: Exception) {}
        }
    }

    /** Call from a background thread (sensor thread). */
    fun send(cmd: String) {
        val s = socket ?: return
        val a = pc ?: return
        if (state != State.CONNECTED) return
        val b = "RADC1|${st.deviceId}|$cmd".toByteArray(Charsets.UTF_8)
        try { s.send(DatagramPacket(b, b.size, a, PORT)) } catch (e: Exception) {}
    }

    /** Safe to call from the UI thread. */
    fun sendAsync(cmd: String) { h.post { send(cmd) } }

    /** For important one-shot messages (text): sent twice, the PC drops the duplicate. */
    fun sendTwice(cmd: String) { h.post { send(cmd) }; h.postDelayed({ send(cmd) }, 60) }
}
