package com.anowar.syncmusic.network

import com.anowar.syncmusic.data.FileMeta
import com.anowar.syncmusic.data.LyricCard
import com.anowar.syncmusic.data.SlotState
import com.anowar.syncmusic.data.SlotStatus
import org.json.JSONObject
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.File
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Executors
import kotlin.concurrent.thread

class HostEngine(
    val sessionCode: String,
    private val onSlotsChanged: (List<SlotState>) -> Unit,
    private val onLog: (String) -> Unit
) {
    @Volatile var running = false; private set
    var fileMeta: FileMeta? = null; private set
    var audioFile: File? = null; private set
    var cards: List<LyricCard> = emptyList()

    // Playback state for late joiners; updated by the UI layer.
    @Volatile var playing = false
    @Volatile var baseHostTimeMs = 0L
    @Volatile var basePositionMs = 0L

    private var server: ServerSocket? = null
    private var udp: DatagramSocket? = null
    private val pool = Executors.newCachedThreadPool()
    // ALL control writes go through this single thread, in order.
    // (Previously each broadcast raced on the cached pool: PAUSE could
    // overtake PLAY, READY could be overwritten by a late DOWNLOADING.)
    private val writeQueue = Executors.newSingleThreadExecutor()

    private class Client(
        val slot: Int, val socket: Socket, val writer: BufferedWriter,
        @Volatile var lastSeen: Long = System.currentTimeMillis()
    )

    private val clients = mutableMapOf<Int, Client>()
    val slots: List<SlotState> = (1..15).map { SlotState(it) }

    init {
        slots[0].name = "Host (me)"
        slots[0].status = SlotStatus.READY
    }

    fun start(): Boolean {
        return try {
            server = ServerSocket().apply {
                reuseAddress = true
                bind(InetSocketAddress(Protocol.TCP_PORT))
            }
            running = true
            thread(name = "host-accept") { acceptLoop() }
            thread(name = "host-udp") { udpLoop() }
            thread(name = "host-watchdog") { watchdogLoop() }
            notifySlots()
            true
        } catch (e: Exception) {
            onLog("Server could not start: ${e.message}")
            false
        }
    }

    fun stop() {
        running = false
        broadcast(Protocol.msg("HOST_BYE"))
        synchronized(clients) { clients.values.forEach { try { it.socket.close() } catch (e: Exception) {} }; clients.clear() }
        try { server?.close() } catch (e: Exception) {}
        try { udp?.close() } catch (e: Exception) {}
        // Give HOST_BYE a moment to flush before tearing down writers.
        try { Thread.sleep(150) } catch (e: Exception) {}
        writeQueue.shutdownNow()
        pool.shutdownNow()
    }

    fun setFile(file: File, meta: FileMeta) {
        audioFile = file
        fileMeta = meta
        playing = false
        synchronized(clients) {
            clients.keys.forEach { slot ->
                slots[slot - 1].status = SlotStatus.CONNECTED
                slots[slot - 1].downloadPct = 0
            }
        }
        broadcast(Protocol.fileMetaJson(meta))
        notifySlots()
    }

    fun updateCards(newCards: List<LyricCard>) {
        cards = newCards
        broadcast(Protocol.cardsJson(cards))
    }

    fun broadcastPlay(hostStartTimeMs: Long, positionMs: Long) {
        playing = true; baseHostTimeMs = hostStartTimeMs; basePositionMs = positionMs
        markPlaying(true)
        broadcast(Protocol.msg("PLAY_AT").put("hostTime", hostStartTimeMs).put("positionMs", positionMs))
    }

    fun broadcastPause(hostTimeMs: Long, positionMs: Long) {
        playing = false; baseHostTimeMs = hostTimeMs; basePositionMs = positionMs
        markPlaying(false)
        broadcast(Protocol.msg("PAUSE_AT").put("hostTime", hostTimeMs).put("positionMs", positionMs))
    }

    fun broadcastSeek(hostTimeMs: Long, positionMs: Long, isPlaying: Boolean) {
        playing = isPlaying; baseHostTimeMs = hostTimeMs; basePositionMs = positionMs
        markPlaying(isPlaying)
        broadcast(Protocol.msg("SEEK").put("hostTime", hostTimeMs).put("positionMs", positionMs).put("playing", isPlaying))
    }

    private fun markPlaying(isPlaying: Boolean) {
        synchronized(clients) {
            clients.keys.forEach { slot ->
                val s = slots[slot - 1]
                if (s.status == SlotStatus.READY || s.status == SlotStatus.PLAYING) {
                    s.status = if (isPlaying) SlotStatus.PLAYING else SlotStatus.READY
                }
            }
        }
        slots[0].status = if (isPlaying) SlotStatus.PLAYING else SlotStatus.READY
        notifySlots()
    }

    fun readyCount(): Int = synchronized(clients) {
        clients.keys.count { slots[it - 1].status == SlotStatus.READY || slots[it - 1].status == SlotStatus.PLAYING }
    }
    fun clientCount(): Int = synchronized(clients) { clients.size }

    /** Host nudges one listener's timing balance by deltaMs (tap their slot). */
    fun sendNudge(slot: Int, deltaMs: Long) {
        val c = synchronized(clients) { clients[slot] } ?: return
        sendTo(c, Protocol.msg("NUDGE").put("deltaMs", deltaMs))
    }
    /** Connected friends whose song is not fully loaded yet. */
    fun loadingCount(): Int = synchronized(clients) {
        clients.keys.count {
            val s = slots[it - 1].status
            s == SlotStatus.CONNECTED || s == SlotStatus.DOWNLOADING
        }
    }

    private fun notifySlots() {
        // Defensive copy so UI never sees half-mutated state.
        onSlotsChanged(slots.map { it.copy() })
    }

    private fun broadcast(o: JSONObject) {
        val line = o.toString()
        val targets = synchronized(clients) { clients.values.toList() }
        writeQueue.execute {
            targets.forEach { c ->
                try { c.writer.write(line); c.writer.newLine(); c.writer.flush() }
                catch (e: Exception) { try { c.socket.close() } catch (e2: Exception) {} }
            }
        }
    }

    private fun sendTo(c: Client, o: JSONObject) {
        val line = o.toString()
        writeQueue.execute {
            try { c.writer.write(line); c.writer.newLine(); c.writer.flush() }
            catch (e: Exception) { try { c.socket.close() } catch (e2: Exception) {} }
        }
    }

    private fun acceptLoop() {
        while (running) {
            val socket = try { server?.accept() } catch (e: Exception) { break } ?: break
            pool.execute { handleConnection(socket) }
        }
    }

    private fun handleConnection(socket: Socket) {
        try {
            socket.tcpNoDelay = true
            socket.keepAlive = true
            try { socket.trafficClass = 0x10 } catch (e: Exception) {} // IPTOS_LOWDELAY
            socket.soTimeout = 30000
            val reader = BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.UTF_8))
            val first = reader.readLine() ?: run { socket.close(); return }
            if (first.startsWith("GETFILE ")) {
                serveFile(socket, first)
                return
            }
            val hello = JSONObject(first)
            if (hello.optString("type") != "HELLO") { socket.close(); return }
            val writer = BufferedWriter(OutputStreamWriter(socket.getOutputStream(), Charsets.UTF_8))
            if (hello.optString("code") != sessionCode) {
                writer.write(Protocol.msg("ERROR").put("message", "Wrong session code").toString()); writer.newLine(); writer.flush()
                socket.close(); return
            }
            val slot: Int
            synchronized(clients) {
                slot = (2..15).firstOrNull { it !in clients } ?: -1
                if (slot == -1) {
                    writer.write(Protocol.msg("ERROR").put("message", "Session full (15 people already)").toString()); writer.newLine(); writer.flush()
                    socket.close(); return
                }
                clients[slot] = Client(slot, socket, writer)
            }
            val client = clients[slot]!!
            val name = hello.optString("name", "Listener").take(24)
            slots[slot - 1].name = name
            slots[slot - 1].status = SlotStatus.CONNECTED
            slots[slot - 1].downloadPct = 0
            sendTo(client, Protocol.msg("WELCOME").put("slot", slot))
            fileMeta?.let { sendTo(client, Protocol.fileMetaJson(it)) }
            if (cards.isNotEmpty()) sendTo(client, Protocol.cardsJson(cards))
            notifySlots()
            onLog("$name joined (slot $slot)")

            while (running) {
                val line = reader.readLine() ?: break
                client.lastSeen = System.currentTimeMillis()
                val o = try { JSONObject(line) } catch (e: Exception) { continue }
                when (o.optString("type")) {
                    "HEARTBEAT" -> sendTo(client, Protocol.msg("HEARTBEAT"))
                    "DOWNLOADING" -> {
                        val pct = o.optInt("pct")
                        val st = slots[slot - 1]
                        // Ignore stale progress after READY; throttle UI updates.
                        if (st.status != SlotStatus.READY && st.status != SlotStatus.PLAYING &&
                            (st.status != SlotStatus.DOWNLOADING || pct >= st.downloadPct + 5 || pct >= 100)) {
                            st.status = SlotStatus.DOWNLOADING
                            st.downloadPct = pct
                            notifySlots()
                        } else if (st.status == SlotStatus.DOWNLOADING) {
                            st.downloadPct = pct
                        }
                    }
                    "READY" -> {
                        slots[slot - 1].status = if (playing) SlotStatus.PLAYING else SlotStatus.READY
                        slots[slot - 1].downloadPct = 100
                        notifySlots()
                        // Late joiner: start them at the current position.
                        if (playing) {
                            val now = System.currentTimeMillis()
                            val pos = basePositionMs + (now + 1500 - baseHostTimeMs)
                            sendTo(client, Protocol.msg("PLAY_AT").put("hostTime", now + 1500).put("positionMs", pos))
                        }
                    }
                    "SYNC_REPORT" -> {
                        val st = slots[slot - 1]
                        val jitter = o.optLong("jitterMs", -1)
                        val rtt = o.optLong("rttMs", -1)
                        val balance = o.optLong("balanceMs", 0)
                        // Only repaint the grid when something visibly changed.
                        if (kotlin.math.abs(jitter - st.syncJitterMs) >= 5 ||
                            kotlin.math.abs(rtt - st.syncRttMs) >= 20 ||
                            balance != st.balanceMs) {
                            st.syncJitterMs = jitter; st.syncRttMs = rtt
                            st.balanceMs = balance
                            notifySlots()
                        } else {
                            st.syncJitterMs = jitter; st.syncRttMs = rtt
                            st.balanceMs = balance
                        }
                    }
                    "BYE" -> break
                }
            }
        } catch (e: Exception) {
            // fall through to cleanup
        } finally {
            var freedSlot = -1
            synchronized(clients) {
                val entry = clients.entries.firstOrNull { it.value.socket === socket }
                if (entry != null) { freedSlot = entry.key; clients.remove(entry.key) }
            }
            if (freedSlot > 0) {
                slots[freedSlot - 1].status = SlotStatus.DISCONNECTED
                notifySlots()
                onLog("${slots[freedSlot - 1].name} disconnected (slot $freedSlot)")
                // Free the slot fully after showing disconnected briefly.
                pool.execute {
                    Thread.sleep(4000)
                    synchronized(clients) {
                        if (freedSlot !in clients && slots[freedSlot - 1].status == SlotStatus.DISCONNECTED) {
                            slots[freedSlot - 1].status = SlotStatus.EMPTY
                            slots[freedSlot - 1].name = ""
                            slots[freedSlot - 1].downloadPct = 0
                            notifySlots()
                        }
                    }
                }
            }
            try { socket.close() } catch (e: Exception) {}
        }
    }

    private fun serveFile(socket: Socket, request: String) {
        try {
            val parts = request.split(" ")
            // GETFILE <code> <sha256>
            val meta = fileMeta; val file = audioFile
            if (parts.size < 3 || parts[1] != sessionCode || meta == null || file == null || parts[2] != meta.sha256) {
                socket.close(); return
            }
            socket.sendBufferSize = 256 * 1024
            val out = java.io.BufferedOutputStream(socket.getOutputStream(), 256 * 1024)
            file.inputStream().use { input ->
                val buf = ByteArray(256 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                }
                out.flush()
            }
        } catch (e: Exception) {
        } finally {
            try { socket.close() } catch (e: Exception) {}
        }
    }

    private fun udpLoop() {
        try {
            udp = DatagramSocket(Protocol.UDP_PORT)
            val buf = ByteArray(256)
            while (running) {
                val packet = DatagramPacket(buf, buf.size)
                udp?.receive(packet)
                val t2 = System.currentTimeMillis()
                val text = String(packet.data, 0, packet.length, Charsets.UTF_8)
                // PING <t1>  ->  PONG <t1> <t2> <t3>
                val parts = text.split(" ")
                if (parts.size == 2 && parts[0] == "PING") {
                    val reply = "PONG ${parts[1]} $t2 ${System.currentTimeMillis()}".toByteArray(Charsets.UTF_8)
                    udp?.send(DatagramPacket(reply, reply.size, packet.address, packet.port))
                }
            }
        } catch (e: Exception) {
            if (running) onLog("Clock sync (UDP) stopped: ${e.message}")
        }
    }

    private fun watchdogLoop() {
        while (running) {
            Thread.sleep(2000)
            val now = System.currentTimeMillis()
            val dead = synchronized(clients) {
                clients.values.filter { now - it.lastSeen > 8000 }
            }
            dead.forEach { try { it.socket.close() } catch (e: Exception) {} }
        }
    }
}
