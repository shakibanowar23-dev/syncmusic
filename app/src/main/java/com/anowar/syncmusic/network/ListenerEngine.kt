package com.anowar.syncmusic.network

import com.anowar.syncmusic.data.FileMeta
import com.anowar.syncmusic.data.LyricCard
import com.anowar.syncmusic.sync.ClockSync
import org.json.JSONObject
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.File
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.Executors
import kotlin.concurrent.thread

interface ListenerCallbacks {
    fun onStatus(text: String)
    fun onConnected(slot: Int)
    fun onFileReady(file: File, meta: FileMeta)
    fun onDownloadProgress(pct: Int)
    fun onSongLoading(meta: FileMeta)
    fun onPlayAt(hostTimeMs: Long, positionMs: Long)
    fun onPauseAt(hostTimeMs: Long, positionMs: Long)
    fun onSeek(hostTimeMs: Long, positionMs: Long, playing: Boolean)
    fun onCards(cards: List<LyricCard>)
    fun onNudge(deltaMs: Long)
    fun onDisconnected(reason: String)
}

class ListenerEngine(
    private val hostIp: String,
    private val port: Int,
    private val code: String,
    private val name: String,
    private val cacheDir: File,
    private val cb: ListenerCallbacks
) {
    val clock = ClockSync()
    /** UI supplies this phone's total timing-balance shift for reports. */
    @Volatile var balanceMsProvider: () -> Long = { 0 }
    @Volatile var running = false; private set
    @Volatile private var lastHostSeen = System.currentTimeMillis()
    private var socket: Socket? = null
    private var writer: BufferedWriter? = null
    private var udp: DatagramSocket? = null
    @Volatile private var downloadingHash: String? = null
    @Volatile private var pendingMeta: FileMeta? = null
    @Volatile private var currentMeta: FileMeta? = null
    @Volatile private var downloadAttempts = 0
    // Ordered single-thread writer (previously a new thread per message:
    // READY/DOWNLOADING/HEARTBEAT could arrive out of order).
    private val writeQueue = Executors.newSingleThreadExecutor()

    fun connect() {
        running = true
        thread(name = "listener-main") { mainLoop() }
    }

    fun disconnect() {
        val wasRunning = running
        running = false
        if (wasRunning) send(Protocol.msg("BYE"))
        try { Thread.sleep(120) } catch (e: Exception) {}
        closeAll()
        writeQueue.shutdownNow()
    }

    /** UI calls this only after the song actually prepared OK on this phone. */
    fun sendReady() {
        currentMeta?.let { send(Protocol.msg("READY").put("sha256", it.sha256)) }
    }

    private fun closeAll() {
        try { socket?.close() } catch (e: Exception) {}
        try { udp?.close() } catch (e: Exception) {}
    }

    private fun send(o: JSONObject) {
        val w = writer ?: return
        val line = o.toString()
        try {
            writeQueue.execute {
                try { w.write(line); w.newLine(); w.flush() } catch (e: Exception) {}
            }
        } catch (e: Exception) { /* queue shut down */ }
    }

    private fun mainLoop() {
        try {
            val s = Socket()
            s.connect(InetSocketAddress(hostIp, port), 6000)
            s.tcpNoDelay = true
            s.keepAlive = true
            try { s.trafficClass = 0x10 } catch (e: Exception) {}
            s.soTimeout = 30000
            socket = s
            val reader = BufferedReader(InputStreamReader(s.getInputStream(), Charsets.UTF_8))
            writer = BufferedWriter(OutputStreamWriter(s.getOutputStream(), Charsets.UTF_8))
            send(Protocol.msg("HELLO").put("code", code).put("name", name))
            lastHostSeen = System.currentTimeMillis()
            thread(name = "listener-heartbeat") { heartbeatLoop() }
            thread(name = "listener-clock") { clockLoop() }
            thread(name = "listener-syncreport") { syncReportLoop() }

            while (running) {
                val line = reader.readLine() ?: break
                lastHostSeen = System.currentTimeMillis()
                val o = try { JSONObject(line) } catch (e: Exception) { continue }
                when (o.optString("type")) {
                    "WELCOME" -> cb.onConnected(o.optInt("slot"))
                    "ERROR" -> {
                        cb.onDisconnected(o.optString("message", "Host did not accept the connection"))
                        running = false
                        break
                    }
                    "FILE_META" -> handleFileMeta(Protocol.parseFileMeta(o))
                    "PLAY_AT" -> cb.onPlayAt(o.optLong("hostTime"), o.optLong("positionMs"))
                    "PAUSE_AT" -> cb.onPauseAt(o.optLong("hostTime"), o.optLong("positionMs"))
                    "SEEK" -> cb.onSeek(o.optLong("hostTime"), o.optLong("positionMs"), o.optBoolean("playing"))
                    "CARDS" -> cb.onCards(Protocol.parseCards(o))
                    "NUDGE" -> cb.onNudge(o.optLong("deltaMs"))
                    "HOST_BYE" -> {
                        cb.onDisconnected("Host ended the session")
                        running = false
                        break
                    }
                    "HEARTBEAT" -> { /* lastHostSeen updated above */ }
                }
            }
            if (running) cb.onDisconnected("Disconnected from the Host")
        } catch (e: SocketTimeoutException) {
            if (running) cb.onDisconnected("No answer from the Host. Make sure you joined the Host's hotspot/Wi-Fi (not mobile data), then tap Join again.")
        } catch (e: ConnectException) {
            if (running) cb.onDisconnected("Host phone found but the party is not open. Ask the Host to open SyncMusic and tap 'Create Party' first.")
        } catch (e: UnknownHostException) {
            if (running) cb.onDisconnected("That IP looks wrong. Copy the IP exactly from the Host's screen.")
        } catch (e: Exception) {
            if (running) cb.onDisconnected("Could not connect — check the IP/code and that you are on the same Wi-Fi/hotspot")
        } finally {
            running = false
            closeAll()
        }
    }

    private fun heartbeatLoop() {
        while (running) {
            Thread.sleep(2000)
            if (!running) break
            send(Protocol.msg("HEARTBEAT"))
            if (System.currentTimeMillis() - lastHostSeen > 9000) {
                cb.onDisconnected("Host is not responding")
                running = false
                closeAll()
                break
            }
        }
    }

    private fun clockLoop() {
        try {
            val ds = DatagramSocket()
            ds.soTimeout = 1200
            udp = ds
            val addr = InetAddress.getByName(hostIp)
            while (running) {
                try {
                    val t1 = System.currentTimeMillis()
                    val data = "PING $t1".toByteArray(Charsets.UTF_8)
                    ds.send(DatagramPacket(data, data.size, addr, Protocol.UDP_PORT))
                    val buf = ByteArray(256)
                    val packet = DatagramPacket(buf, buf.size)
                    ds.receive(packet)
                    val t4 = System.currentTimeMillis()
                    val parts = String(packet.data, 0, packet.length, Charsets.UTF_8).split(" ")
                    if (parts.size == 4 && parts[0] == "PONG") {
                        clock.addSample(parts[1].toLong(), parts[2].toLong(), parts[3].toLong(), t4)
                    }
                } catch (e: Exception) {
                    // timeout or transient — retry next round
                }
                // Burst on join for a fast, solid estimate, then keep
                // refining every second during the whole party so clock
                // drift between phones is continuously corrected.
                Thread.sleep(if (clock.sampleCount() < 30) 100 else 1000)
            }
        } catch (e: Exception) { }
    }

    /** Tell the host how tight this phone's timing is (slot shows ±ms). */
    private fun syncReportLoop() {
        while (running) {
            Thread.sleep(4000)
            if (!running) break
            if (clock.sampleCount() >= 3) {
                send(Protocol.msg("SYNC_REPORT")
                    .put("jitterMs", clock.jitterMs())
                    .put("rttMs", clock.medianRttMs())
                    .put("balanceMs", balanceMsProvider()))
            }
        }
    }

    private fun handleFileMeta(meta: FileMeta) {
        currentMeta = meta
        cb.onSongLoading(meta)
        if (downloadingHash == meta.sha256) return
        if (downloadingHash != null) { pendingMeta = meta; return }
        downloadingHash = meta.sha256
        // Everything (incl. cached-file hash check) off the control reader
        // thread: hashing a big file there froze PLAY/PAUSE messages.
        thread(name = "listener-download") {
            val cached = File(cacheDir, "${meta.sha256}.audio")
            if (cached.exists() && cached.length() == meta.size && NetUtil.sha256(cached) == meta.sha256) {
                downloadingHash = null
                cb.onStatus("Song already here, no download needed ✓")
                downloadAttempts = 0
                cb.onDownloadProgress(100)
                cb.onFileReady(cached, meta)
                val next = pendingMeta; pendingMeta = null
                if (next != null && running) handleFileMeta(next)
                return@thread
            }
            try {
                cb.onStatus("Downloading song: ${meta.name}")
                val tmp = File(cacheDir, "${meta.sha256}.part")
                val s = Socket()
                s.receiveBufferSize = 256 * 1024
                s.connect(InetSocketAddress(hostIp, port), 6000)
                val out = s.getOutputStream()
                out.write("GETFILE $code ${meta.sha256}\n".toByteArray(Charsets.UTF_8))
                out.flush()
                val input = s.getInputStream()
                var received = 0L
                var lastPct = -1
                tmp.outputStream().use { fos ->
                    val buf = ByteArray(256 * 1024)
                    while (received < meta.size) {
                        val n = input.read(buf, 0, minOf(buf.size.toLong(), meta.size - received).toInt())
                        if (n < 0) break
                        fos.write(buf, 0, n)
                        received += n
                        val pct = if (meta.size > 0) (received * 100 / meta.size).toInt() else 100
                        if (pct != lastPct && (pct >= 100 || pct >= lastPct + 2)) {
                            lastPct = pct
                            cb.onDownloadProgress(pct)
                            if (pct >= 100 || pct % 5 == 0) send(Protocol.msg("DOWNLOADING").put("pct", pct))
                        }
                    }
                }
                s.close()
                if (received != meta.size) throw Exception("Incomplete download ($received/${meta.size})")
                val hash = NetUtil.sha256(tmp)
                if (hash != meta.sha256) {
                    tmp.delete()
                    throw Exception("File does not match (hash mismatch) — try again")
                }
                if (cached.exists()) cached.delete()
                tmp.renameTo(cached)
                cb.onDownloadProgress(100)
                cb.onFileReady(cached, meta)
            } catch (e: Exception) {
                if (running && pendingMeta == null && downloadAttempts < 2) {
                    downloadAttempts++
                    // One automatic retry: hotspot hiccups are common and
                    // a half-shared file must never reach the player.
                    cb.onStatus("Download hiccup — retrying…")
                    pendingMeta = meta // finally-block restarts the download
                }
                cb.onStatus("Download failed: ${e.message}")
            } finally {
                downloadingHash = null
                // Host changed the song while we were downloading: fetch the new one.
                val next = pendingMeta
                pendingMeta = null
                if (next != null && running) handleFileMeta(next)
            }
        }
    }
}
