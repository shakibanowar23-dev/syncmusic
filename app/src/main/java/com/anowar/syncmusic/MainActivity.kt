package com.anowar.syncmusic

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import com.anowar.syncmusic.data.FileMeta
import com.anowar.syncmusic.data.LyricCard
import com.anowar.syncmusic.data.SlotState
import com.anowar.syncmusic.data.SlotStatus
import com.anowar.syncmusic.network.BleHelper
import com.anowar.syncmusic.network.BlePermissions
import com.anowar.syncmusic.network.HostEngine
import com.anowar.syncmusic.network.ListenerCallbacks
import com.anowar.syncmusic.network.ListenerEngine
import com.anowar.syncmusic.network.NetUtil
import com.anowar.syncmusic.network.NsdHelper
import com.anowar.syncmusic.network.Protocol
import com.anowar.syncmusic.player.PlayerController
import com.anowar.syncmusic.service.PlaybackService
import com.anowar.syncmusic.sync.Drift
import com.anowar.syncmusic.sync.DriftAction
import com.anowar.syncmusic.ui.EqualizerView
import com.anowar.syncmusic.ui.QrCode
import com.anowar.syncmusic.ui.RadarView
import com.anowar.syncmusic.ui.Theme
import com.anowar.syncmusic.ui.bigButton
import com.anowar.syncmusic.ui.card
import com.anowar.syncmusic.ui.cardBg
import com.anowar.syncmusic.ui.dp
import com.anowar.syncmusic.ui.fmtTime
import com.anowar.syncmusic.ui.input
import com.anowar.syncmusic.ui.label
import com.anowar.syncmusic.ui.title
import java.io.File
import kotlin.concurrent.thread
import kotlin.random.Random

class MainActivity : Activity() {

    private val handler = Handler(Looper.getMainLooper())
    private lateinit var player: PlayerController
    private var hostEngine: HostEngine? = null
    private var listenerEngine: ListenerEngine? = null
    private var nsd: NsdHelper? = null
    private var ble: BleHelper? = null
    private var isHost = false
    private var inSession = false

    // Playback sync state
    @Volatile private var playing = false
    @Volatile private var baseHostTimeMs = 0L
    @Volatile private var basePositionMs = 0L
    private var cards: List<LyricCard> = emptyList()
    private var shownCardText: String? = null
    private var manualOffsetMs: Long = 0

    // Dynamic views (rebuilt per screen)
    private var statusView: TextView? = null
    private var positionView: TextView? = null
    private var seekBar: SeekBar? = null
    private var lyricView: TextView? = null
    private var slotGrid: LinearLayout? = null
    private var fileView: TextView? = null
    private var radarView: RadarView? = null
    private var equalizerView: EqualizerView? = null
    private var downloadBar: ProgressBar? = null
    private var partyInfoView: TextView? = null
    private var qrView: ImageView? = null
    private var seeking = false
    private var tickCount = 0
    private var hostCode: String = ""
    private var lastHostIp: String? = null
    private var qrAnimator: android.animation.ObjectAnimator? = null
    private var stepsView: TextView? = null
    private var pendingJoin: Protocol.JoinInfo? = null
    private var pendingName: String = "Listener"
    private val prevSlotStatus = mutableMapOf<Int, SlotStatus>()

    private val ticker = object : Runnable {
        override fun run() {
            tick()
            handler.postDelayed(this, 500)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        player = PlayerController(this)
        manualOffsetMs = getSharedPreferences("syncmusic", MODE_PRIVATE).getLong("offsetMs", 0)
        player.onCompletion = { playing = false }
        val join = intent?.dataString?.let { Protocol.parseJoinLink(it) }
        if (join != null) {
            showListenerScreen(join)
        } else {
            showRolePicker()
        }
        handler.post(ticker)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val join = intent.dataString?.let { Protocol.parseJoinLink(it) }
        if (join != null) showListenerScreen(join)
    }

    override fun onDestroy() {
        handler.removeCallbacks(ticker)
        cleanupSession()
        if (::player.isInitialized) player.release()
        super.onDestroy()
    }

    @Deprecated("Back goes to role picker during a session")
    override fun onBackPressed() {
        if (inSession) showRolePicker() else super.onBackPressed()
    }

    // ---------- common ----------

    private fun rootScroll(): Pair<ScrollView, LinearLayout> {
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(18), dp(18), dp(28))
            setBackgroundColor(Theme.BG)
        }
        val scroll = ScrollView(this).apply { setBackgroundColor(Theme.BG); addView(col) }
        return scroll to col
    }

    private fun showScreen(scroll: ScrollView) {
        scroll.alpha = 0f
        setContentView(scroll)
        scroll.animate().alpha(1f).setDuration(280).start()
    }

    private fun setStatus(text: String) {
        handler.post { statusView?.text = text }
    }

    private fun hasPerm(p: String) = checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

    private fun requestPerms(perms: Array<String>, code: Int = 7) {
        val needed = perms.filter { !hasPerm(it) }
        if (needed.isNotEmpty()) requestPermissions(needed.toTypedArray(), code)
    }

    private fun requestSessionPermissions() {
        val perms = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= 33) {
            perms.add(Manifest.permission.POST_NOTIFICATIONS)
            perms.add(Manifest.permission.NEARBY_WIFI_DEVICES)
        }
        perms.addAll(BlePermissions.required())
        requestPerms(perms.toTypedArray())
    }

    private fun startService() {
        try { startForegroundService(Intent(this, PlaybackService::class.java)) } catch (e: Exception) {}
    }

    private fun stopService() {
        try { stopService(Intent(this, PlaybackService::class.java)) } catch (e: Exception) {}
    }

    private fun cleanupSession() {
        qrAnimator?.cancel(); qrAnimator = null
        hostEngine?.stop(); hostEngine = null
        listenerEngine?.disconnect(); listenerEngine = null
        nsd?.shutdown(); nsd = null
        ble?.shutdown(); ble = null
        playing = false
        inSession = false
        prevSlotStatus.clear()
        stopService()
    }

    private fun tick() {
        tickCount++
        equalizerView?.playing = playing && player.isPlaying
        // Host IP can appear/change after hotspot is switched on: keep the
        // party info, QR code and Bluetooth advert up to date automatically.
        if (isHost && inSession && tickCount % 4 == 0) refreshHostPartyInfo()
        if (!player.prepared) return
        val pos = player.positionMs
        positionView?.text = "${fmtTime(pos)} / ${fmtTime(player.durationMs)}" +
            if (!isHost && listenerEngine != null) "   •   Sync offset: ${listenerEngine!!.clock.offsetMs()}ms" else ""
        if (!seeking) {
            seekBar?.let {
                it.max = (player.durationMs / 1000).toInt().coerceAtLeast(1)
                it.progress = (pos / 1000).toInt()
            }
        }
        updateLyric(pos)
        val le = listenerEngine
        if (!isHost && le != null && playing && player.isPlaying) {
            val hostNow = le.clock.hostNowMs()
            if (hostNow >= baseHostTimeMs) {
                val expected = Drift.expectedPosition(basePositionMs, baseHostTimeMs, hostNow, manualOffsetMs)
                val drift = expected - pos
                when (val action = Drift.decide(drift)) {
                    DriftAction.NONE -> player.setSpeed(1.0f)
                    DriftAction.SPEED_UP, DriftAction.SLOW_DOWN -> player.setSpeed(Drift.speedFor(action))
                    DriftAction.SEEK -> { player.seekTo(expected); player.setSpeed(1.0f) }
                }
            }
        }
    }

    private fun updateLyric(posMs: Long) {
        val view = lyricView ?: return
        val current = cards.lastOrNull { it.atMs <= posMs && posMs - it.atMs < 9000 }
        if (current?.text != shownCardText) {
            shownCardText = current?.text
            if (current == null) {
                view.text = ""
            } else {
                view.alpha = 0f
                view.text = "♪ ${current.text}"
                view.animate().alpha(1f).setDuration(600).start()
            }
        }
    }

    private fun lyricCardView(col: LinearLayout) {
        val cardBox = card()
        lyricView = TextView(this).apply {
            textSize = 20f; setTextColor(Theme.TEXT); gravity = Gravity.CENTER
            setPadding(dp(8), dp(18), dp(8), dp(18)); minHeight = dp(72)
        }
        cardBox.addView(lyricView)
        col.addView(cardBox)
    }

    private fun playerControls(col: LinearLayout, hostControls: Boolean) {
        equalizerView = EqualizerView(this)
        col.addView(equalizerView)
        positionView = label("0:00 / 0:00", Theme.TEXT, 16f).apply { gravity = Gravity.CENTER }
        col.addView(positionView)
        seekBar = SeekBar(this).apply {
            isEnabled = hostControls
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {}
                override fun onStartTrackingTouch(sb: SeekBar?) { seeking = true }
                override fun onStopTrackingTouch(sb: SeekBar?) {
                    seeking = false
                    if (hostControls) hostSeek((sb?.progress ?: 0) * 1000L)
                }
            })
        }
        col.addView(seekBar)
        col.addView(label("Volume"))
        val vol = SeekBar(this).apply {
            max = 100; progress = 90
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                    player.setVolume(p / 100f)
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
        }
        col.addView(vol)
        player.setVolume(0.9f)
    }

    private fun stepCard(col: LinearLayout, steps: List<String>) {
        val box = card()
        steps.forEachIndexed { i, s ->
            box.addView(label("${i + 1}.  $s", Theme.TEXT, 15f))
        }
        col.addView(box)
    }

    // ---------- role picker ----------

    private fun showRolePicker() {
        cleanupSession()
        player.release()
        cards = emptyList(); shownCardText = null
        val (scroll, col) = rootScroll()
        col.addView(title("🎵 SyncMusic", 32f).apply { gravity = Gravity.CENTER })
        col.addView(label("Version 0.2.0", Theme.MUTED, 13f).apply { gravity = Gravity.CENTER })
        radarView = RadarView(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(110), dp(110)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
            }
        }
        col.addView(radarView)
        col.addView(label(
            "Listen to the same song together on 15 phones — no internet needed.\nOne person is the Host and picks the song. Everyone else joins as a Listener.",
            Theme.MUTED, 15f
        ).apply { gravity = Gravity.CENTER })
        col.addView(bigButton("🎉  Create Party (I'm the Host)").apply {
            setOnClickListener { requestSessionPermissions(); showHostScreen() }
        })
        col.addView(bigButton("🎧  Join Party (I'm a Listener)", Theme.ACCENT2).apply {
            setOnClickListener { requestSessionPermissions(); showListenerScreen(null) }
        })
        col.addView(label(
            "How it works: the Host turns on their phone hotspot, Listeners connect to that hotspot, " +
            "then join the party inside this app. Bluetooth helps phones find the party nearby; " +
            "the music itself travels over the hotspot/Wi-Fi, because Bluetooth is too slow for 15 phones."
        ))
        showScreen(scroll)
    }

    // ---------- host ----------

    private fun showHostScreen() {
        cleanupSession()
        isHost = true
        inSession = true
        hostCode = "%04d".format(Random.nextInt(10000))
        lastHostIp = null
        val engine = HostEngine(hostCode,
            onSlotsChanged = { slots -> handler.post { renderSlots(slots) } },
            onLog = { msg -> setStatus(msg) }
        )
        hostEngine = engine
        val started = engine.start()
        nsd = NsdHelper(this).also { it.register("SyncMusic Party $hostCode", Protocol.TCP_PORT, hostCode) }
        ble = BleHelper(this)
        startService()

        val (scroll, col) = rootScroll()
        col.addView(title("🎉 Your Party"))
        stepCard(col, listOf(
            "Turn ON your phone hotspot (button below). Friends connect to your hotspot like normal Wi-Fi.",
            "Pick a song.",
            "Friends open SyncMusic, tap Join Party, and tap your party — or scan the QR code below with their phone camera.",
            "When a friend shows green \"Ready\", press Play. The song starts on every phone together."
        ))
        col.addView(bigButton("📶  Open Hotspot Settings", Theme.CARD2).apply {
            setOnClickListener { openHotspotSettings() }
        })

        val info = card()
        partyInfoView = label("", Theme.TEXT, 17f)
        info.addView(partyInfoView)
        qrView = ImageView(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(210), dp(210)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                topMargin = dp(8); bottomMargin = dp(4)
            }
        }
        info.addView(qrView)
        info.addView(label("Friends can scan this QR code with their phone camera to join.", Theme.MUTED, 13f)
            .apply { gravity = Gravity.CENTER })
        col.addView(info)
        val prefs = getSharedPreferences("syncmusic", MODE_PRIVATE)
        val hsBox = card()
        hsBox.addView(label("Your hotspot name & password (one time only)", Theme.TEXT, 15f))
        hsBox.addView(label("Android does not let apps read these, so type them once — SyncMusic remembers them. " +
            "Find them in Settings → Hotspot & tethering → Wi-Fi hotspot. Then friends who scan the QR " +
            "join your hotspot automatically."))
        val ssidInput = input("Hotspot name (SSID)", prefs.getString("hotspotSsid", "") ?: "")
        val passInput = input("Hotspot password", prefs.getString("hotspotPass", "") ?: "")
        hsBox.addView(ssidInput); hsBox.addView(passInput)
        hsBox.addView(bigButton("Save hotspot info into QR code", Theme.ACCENT2).apply {
            setOnClickListener {
                prefs.edit()
                    .putString("hotspotSsid", ssidInput.text.toString().trim())
                    .putString("hotspotPass", passInput.text.toString())
                    .apply()
                refreshHostPartyInfo(force = true)
                setStatus("Saved ✓ The QR code now joins friends to your hotspot automatically.")
            }
        })
        col.addView(hsBox)
        refreshHostPartyInfo(force = true)
        // Gentle pulse so the QR draws the eye.
        qrView?.let { qv ->
            qrAnimator?.cancel()
            qrAnimator = android.animation.ObjectAnimator.ofFloat(qv, "scaleX", 1f, 1.035f).apply {
                duration = 900
                repeatCount = android.animation.ValueAnimator.INFINITE
                repeatMode = android.animation.ValueAnimator.REVERSE
                addUpdateListener { qv.scaleY = qv.scaleX }
                start()
            }
        }

        val shareRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        shareRow.addView(bigButton("Share party link", Theme.CARD2).apply {
            layoutParams = LinearLayout.LayoutParams(0, dp(52), 1f).apply { rightMargin = dp(6) }
            setOnClickListener { shareParty() }
        })
        shareRow.addView(bigButton("Copy code", Theme.CARD2).apply {
            layoutParams = LinearLayout.LayoutParams(0, dp(52), 1f).apply { leftMargin = dp(6) }
            setOnClickListener {
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("SyncMusic code", hostCode))
                setStatus("Party code copied: $hostCode")
            }
        })
        col.addView(shareRow)

        statusView = label(
            if (started) "Waiting for friends… turn on the hotspot and pick a song."
            else "⚠ Party could not start. Close other music apps and reopen SyncMusic.",
            Theme.WARN, 15f
        )
        col.addView(statusView)
        fileView = label("No song picked yet")
        col.addView(fileView)
        col.addView(bigButton("📂  Pick a song (from this phone)").apply {
            setOnClickListener {
                val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "audio/*"
                }
                startActivityForResult(intent, 42)
            }
        })

        col.addView(label("People in the party (15 slots)", Theme.TEXT, 16f))
        radarView = RadarView(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(84), dp(84)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
            }
        }
        col.addView(radarView)
        slotGrid = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(slotGrid)
        renderSlots(engine.slots.map { it.copy() })

        lyricCardView(col)
        playerControls(col, hostControls = true)

        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row.addView(bigButton("▶  Play").apply {
            layoutParams = LinearLayout.LayoutParams(0, dp(60), 1f).apply { rightMargin = dp(6) }
            setOnClickListener { hostPlay() }
        })
        row.addView(bigButton("⏸  Pause", Theme.WARN).apply {
            layoutParams = LinearLayout.LayoutParams(0, dp(60), 1f).apply { leftMargin = dp(6) }
            setOnClickListener { hostPause() }
        })
        col.addView(row)

        val composer = card()
        composer.addView(label("Add a lyric / note card", Theme.TEXT, 16f))
        val lyricText = input("Type a lyric line or a short note")
        val lyricSec = input("Show at second (blank = current time)").apply {
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
        }
        composer.addView(lyricText); composer.addView(lyricSec)
        val cardsLabel = label("")
        composer.addView(bigButton("Add card and send to everyone", Theme.ACCENT2).apply {
            setOnClickListener {
                val text = lyricText.text.toString().trim()
                if (text.isEmpty()) { setStatus("Type the card text first"); return@setOnClickListener }
                val sec = lyricSec.text.toString().toLongOrNull()
                val atMs = if (sec != null) sec * 1000 else player.positionMs
                cards = (cards + LyricCard(atMs, text)).sortedBy { it.atMs }
                engine.updateCards(cards)
                lyricText.setText("")
                cardsLabel.text = cards.joinToString("\n") { "${fmtTime(it.atMs)} — ${it.text}" }
                setStatus("Card sent ✓")
            }
        })
        composer.addView(cardsLabel)
        col.addView(composer)

        col.addView(label(
            "Tip: many phone hotspots allow only 8–10 people. For a full 15, use home Wi-Fi or a small router. " +
            "Bluetooth only helps friends find this party — keep the hotspot on for the music."
        ))
        col.addView(bigButton("End party", Theme.BAD).apply {
            setOnClickListener { showRolePicker() }
        })
        showScreen(scroll)
    }

    private fun refreshHostPartyInfo(force: Boolean = false) {
        val ip = NetUtil.localIps().firstOrNull()
        if (!force && ip == lastHostIp) return
        lastHostIp = ip
        partyInfoView?.text = if (ip == null)
            "Party code:  $hostCode\n\n⚠ No hotspot/Wi-Fi found yet.\nTurn ON your hotspot above — this screen updates by itself."
        else
            "Party code:  $hostCode\nHost IP:  $ip"
        val linkIp = ip ?: "192.168.43.1"
        try {
            qrView?.setImageBitmap(QrCode.toBitmap(currentJoinLink(linkIp), dp(210)))
        } catch (e: Exception) { }
        // Bluetooth advert carries the same join info for nearby discovery.
        try {
            ble?.stopAdvertising()
            if (ip != null) ble?.startAdvertising(ip, Protocol.TCP_PORT, hostCode)
        } catch (e: Exception) { }
    }

    private fun currentJoinLink(ip: String): String {
        val prefs = getSharedPreferences("syncmusic", MODE_PRIVATE)
        return Protocol.joinLink(ip, Protocol.TCP_PORT, hostCode,
            hostName = Build.MODEL ?: "Host",
            ssid = prefs.getString("hotspotSsid", "") ?: "",
            pass = prefs.getString("hotspotPass", "") ?: "")
    }

    private fun shareParty() {
        val ip = lastHostIp ?: NetUtil.localIps().firstOrNull() ?: "192.168.43.1"
        val text = "Join my SyncMusic party!\n1) Connect to my hotspot\n2) Open this link: " +
            currentJoinLink(ip) +
            "\nOr in SyncMusic tap Join Party and enter code $hostCode (Host IP $ip)"
        try {
            startActivity(Intent.createChooser(
                Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_TEXT, text)
                }, "Share party"))
        } catch (e: Exception) { setStatus("Could not open sharing") }
    }

    private fun openHotspotSettings() {
        val intents = listOf(
            Intent("android.settings.TETHER_SETTINGS"),
            Intent(Settings.ACTION_WIRELESS_SETTINGS),
            Intent(Settings.ACTION_SETTINGS)
        )
        for (i in intents) {
            try { startActivity(i); return } catch (e: Exception) { }
        }
        setStatus("Open phone Settings → Hotspot & tethering → turn on Wi-Fi hotspot")
    }

    private fun renderSlots(slots: List<SlotState>) {
        val grid = slotGrid ?: return
        val joined = slots.count { it.status != SlotStatus.EMPTY && it.status != SlotStatus.DISCONNECTED }
        radarView?.searching = joined < 15 && !playing
        grid.removeAllViews()
        for (r in 0 until 5) {
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            for (c in 0 until 3) {
                val slot = slots[r * 3 + c]
                val color = when (slot.status) {
                    SlotStatus.EMPTY -> Theme.CARD
                    SlotStatus.CONNECTED -> Theme.CARD2
                    SlotStatus.DOWNLOADING -> Theme.WARN
                    SlotStatus.READY -> Theme.ACCENT
                    SlotStatus.PLAYING -> Theme.ACCENT2
                    SlotStatus.DISCONNECTED -> Theme.BAD
                }
                val tv = TextView(this).apply {
                    text = slot.label(); textSize = 12f
                    setTextColor(if (slot.status == SlotStatus.DOWNLOADING) android.graphics.Color.BLACK else Theme.TEXT)
                    gravity = Gravity.CENTER
                    background = cardBg(color, 10f, this@MainActivity)
                    setPadding(dp(4), dp(8), dp(4), dp(8))
                    layoutParams = LinearLayout.LayoutParams(0, dp(64), 1f).apply {
                        leftMargin = dp(3); rightMargin = dp(3); topMargin = dp(3); bottomMargin = dp(3)
                    }
                }
                row.addView(tv)
                // Pop-in animation when someone joins / becomes ready.
                val prev = prevSlotStatus[slot.slot]
                if (prev != null && prev != slot.status &&
                    (slot.status == SlotStatus.CONNECTED || slot.status == SlotStatus.READY)) {
                    tv.scaleX = 0.6f; tv.scaleY = 0.6f; tv.alpha = 0f
                    tv.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(380).start()
                }
                prevSlotStatus[slot.slot] = slot.status
            }
            grid.addView(row)
        }
    }

    private fun hostPlay() {
        val engine = hostEngine ?: return
        if (!player.prepared) { setStatus("Pick a song first, then press Play"); return }
        var pos = player.positionMs
        if (pos >= player.durationMs - 500) pos = 0
        val startAt = System.currentTimeMillis() + 1500
        playing = true; baseHostTimeMs = startAt; basePositionMs = pos
        engine.broadcastPlay(startAt, pos)
        player.playAt(startAt, pos)
        val ready = engine.readyCount(); val total = engine.clientCount()
        setStatus("▶ Playing together — $ready of $total friends were Ready")
    }

    private fun hostPause() {
        val engine = hostEngine ?: return
        if (!player.prepared) return
        val pauseAt = System.currentTimeMillis() + 700
        val posAtPause = if (player.isPlaying) player.positionMs + 700 else player.positionMs
        playing = false; baseHostTimeMs = pauseAt; basePositionMs = posAtPause
        engine.broadcastPause(pauseAt, posAtPause)
        player.pauseAt(pauseAt)
        setStatus("⏸ Paused for everyone")
    }

    private fun hostSeek(positionMs: Long) {
        val engine = hostEngine ?: return
        if (!player.prepared) return
        val at = System.currentTimeMillis() + 1200
        val wasPlaying = player.isPlaying || playing
        baseHostTimeMs = at; basePositionMs = positionMs; playing = wasPlaying
        engine.broadcastSeek(at, positionMs, wasPlaying)
        if (wasPlaying) player.playAt(at, positionMs) else player.seekTo(positionMs)
    }

    @Deprecated("SAF picker result")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 43) {
            val text = data?.getStringExtra(ScannerActivity.EXTRA_RESULT)
            val info = text?.let { Protocol.parseJoinLink(it) }
            if (resultCode == RESULT_OK && info != null) {
                setStatus("QR scanned ✓ Connecting…")
                startJoinFlow(info, pendingName)
            } else if (resultCode == RESULT_OK) {
                setStatus("⚠ That QR code is not a SyncMusic party. Scan the QR on the Host's SyncMusic screen.")
            } else {
                setStatus("Scan cancelled. You can also tap the party above or type IP + code below.")
            }
            return
        }
        if (requestCode == 55) {
            val info = pendingJoin ?: return
            // Give Wi-Fi a moment to connect, then join the party.
            setStatus("Wi-Fi step done — connecting to the party…")
            setSteps(1)
            handler.postDelayed({
                if (inSession && !isHost) joinParty(info.ip, info.port, info.code, pendingName)
            }, 2500)
            return
        }
        if (requestCode != 42 || resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        setStatus("Preparing the song…")
        thread {
            try {
                val name = queryDisplayName(uri) ?: "song.audio"
                val dest = File(cacheDir, "host_song.audio")
                contentResolver.openInputStream(uri)?.use { input ->
                    dest.outputStream().use { input.copyTo(it) }
                } ?: throw Exception("Could not read the file")
                val hash = NetUtil.sha256(dest)
                var duration = 0L
                try {
                    val mmr = MediaMetadataRetriever()
                    mmr.setDataSource(this, uri)
                    duration = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0
                    mmr.release()
                } catch (e: Exception) {}
                handler.post {
                    player.prepareFile(dest) { ok ->
                        if (ok) {
                            if (duration == 0L) duration = player.durationMs
                            val meta = FileMeta(name, dest.length(), hash, duration)
                            hostEngine?.setFile(dest, meta)
                            fileView?.text = "🎵 $name (${dest.length() / 1024} KB, ${fmtTime(duration)})"
                            setStatus("Song sent to friends. When they show green \"Ready\", press Play.")
                        } else {
                            setStatus("⚠ This audio file can't be played — pick another file (MP3 works best)")
                        }
                    }
                }
            } catch (e: Exception) {
                setStatus("⚠ Problem loading the song: ${e.message}")
            }
        }
    }

    private fun queryDisplayName(uri: Uri): String? {
        return try {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        } catch (e: Exception) { null }
    }

    // ---------- listener ----------

    private fun showListenerScreen(prefill: Protocol.JoinInfo?) {
        cleanupSession()
        isHost = false
        inSession = true
        val (scroll, col) = rootScroll()
        col.addView(title("🎧 Join Party"))
        stepCard(col, listOf(
            "Connect this phone to the Host's hotspot (or the same Wi-Fi as the Host).",
            "Tap your friend's party below when it appears — that's it.",
            "No party shown? Scan the Host's QR code with your phone camera, or type the Host IP + party code below."
        ))

        val nameInput = input("Your name", Build.MODEL ?: "Listener")
        col.addView(nameInput)
        col.addView(bigButton("📷  Scan Host QR Code").apply {
            setOnClickListener {
                pendingName = nameInput.text.toString()
                if (hasPerm(Manifest.permission.CAMERA)) {
                    startActivityForResult(Intent(this@MainActivity, ScannerActivity::class.java), 43)
                } else {
                    requestPerms(arrayOf(Manifest.permission.CAMERA), 44)
                    setStatus("Allow camera permission, then tap Scan again. The camera is only used to read the QR code.")
                }
            }
        })
        stepsView = label("", Theme.ACCENT, 15f)
        col.addView(stepsView)

        radarView = RadarView(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(84), dp(84)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
            }
        }
        col.addView(radarView)
        val searchLabel = label("Searching for nearby parties…", Theme.WARN, 15f)
            .apply { gravity = Gravity.CENTER }
        col.addView(searchLabel)
        val foundBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(foundBox)

        statusView = label("Not joined yet", Theme.WARN, 15f)
        col.addView(statusView)
        fileView = label("")
        col.addView(fileView)
        downloadBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100; progress = 0; visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(14)
            ).apply { topMargin = dp(4); bottomMargin = dp(4) }
        }
        col.addView(downloadBar)

        // Manual fallback (gateway IP prefilled: on a hotspot that IS the host)
        col.addView(label("Join by typing (only if the party does not appear above)", Theme.TEXT, 15f))
        val gateway = NetUtil.gatewayIp(this)
        val ipInput = input("Host IP (e.g. 192.168.43.1)", prefill?.ip ?: gateway ?: "")
        val codeInput = input("Party code (4 digits)", prefill?.code ?: "").apply {
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
        }
        col.addView(ipInput); col.addView(codeInput)
        col.addView(bigButton("Join with IP + code", Theme.ACCENT2).apply {
            setOnClickListener {
                val ip = ipInput.text.toString().trim()
                val code = codeInput.text.toString().trim()
                if (ip.isEmpty() || code.isEmpty()) {
                    setStatus("Both Host IP and party code are needed")
                    return@setOnClickListener
                }
                joinParty(ip, Protocol.TCP_PORT, code, nameInput.text.toString())
            }
        })
        col.addView(bigButton("🔎  Search again", Theme.CARD2).apply {
            setOnClickListener {
                requestSessionPermissions()
                startPartySearch(foundBox, searchLabel, nameInput)
            }
        })
        col.addView(label(
            "Bluetooth helps this phone find the party nearby. The music comes through the " +
            "hotspot/Wi-Fi — Bluetooth alone is too slow to send a song to 15 phones, so keep Wi-Fi on."
        ))

        lyricCardView(col)
        playerControls(col, hostControls = false)

        col.addView(label("Fine-tune sync (only for your phone)", Theme.TEXT, 15f))
        val offsetLabel = label("Offset: ${manualOffsetMs}ms")
        col.addView(offsetLabel)
        val offsetBar = SeekBar(this).apply {
            max = 100
            progress = ((manualOffsetMs / 10) + 50).toInt().coerceIn(0, 100)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                    manualOffsetMs = (p - 50) * 10L
                    offsetLabel.text = "Offset: ${manualOffsetMs}ms" +
                        if (manualOffsetMs > 0) " (you play a bit early)" else if (manualOffsetMs < 0) " (you play a bit late)" else ""
                    getSharedPreferences("syncmusic", MODE_PRIVATE).edit().putLong("offsetMs", manualOffsetMs).apply()
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
        }
        col.addView(offsetBar)
        col.addView(label("If you hear an echo, move the slider slowly until the sound becomes one."))

        col.addView(bigButton("Leave party", Theme.BAD).apply {
            setOnClickListener { showRolePicker() }
        })
        showScreen(scroll)

        startPartySearch(foundBox, searchLabel, nameInput)
        if (prefill != null) {
            startJoinFlow(prefill, nameInput.text.toString())
        }
    }

    private fun startPartySearch(foundBox: LinearLayout, searchLabel: TextView, nameInput: EditText) {
        val seen = mutableSetOf<String>()
        fun addParty(name: String, ip: String, port: Int, code: String, via: String) {
            handler.post {
                if (!inSession || isHost) return@post
                if (seen.add("$ip:$port:$code")) {
                    searchLabel.text = "Tap the party to join 👇"
                    val btn = bigButton("🎉  $name\n$via  •  tap to join", Theme.ACCENT)
                    btn.setOnClickListener {
                        if (code.isEmpty()) {
                            setStatus("Party found at $ip — now type the party code below and tap Join")
                        } else {
                            joinParty(ip, port, code, nameInput.text.toString())
                        }
                    }
                    btn.alpha = 0f; btn.scaleX = 0.85f; btn.scaleY = 0.85f
                    foundBox.addView(btn)
                    btn.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(350).start()
                }
            }
        }
        // Wi-Fi / hotspot discovery (mDNS)
        if (nsd == null) nsd = NsdHelper(this)
        nsd?.discover { party -> addParty(party.name, party.ip, party.port, party.code, "Wi-Fi") }
        // Bluetooth LE discovery (works even before joining the hotspot)
        if (ble == null) ble = BleHelper(this)
        val bleStarted = try {
            ble?.startScanning { party ->
                addParty("SyncMusic Party ${party.code}", party.ip, party.port, party.code, "Bluetooth")
            } ?: false
        } catch (e: Exception) { false }
        if (!bleStarted) {
            handler.post {
                if (seen.isEmpty()) searchLabel.text =
                    "Searching on Wi-Fi… (Bluetooth search unavailable — check Bluetooth is ON and permission allowed)"
            }
        }
        handler.postDelayed({
            if (inSession && !isHost && seen.isEmpty() && listenerEngine == null) {
                searchLabel.text = "No party found yet. Check: 1) Host created the party, " +
                    "2) you joined the Host's hotspot, 3) Bluetooth/Wi-Fi ON. Then tap Search again, " +
                    "or type the Host IP + code below."
            }
        }, 12000)
    }

    private fun setSteps(step: Int) {
        val steps = listOf("Joining Wi-Fi", "Connecting to party", "Downloading song", "Ready — playing together")
        handler.post {
            stepsView?.text = steps.mapIndexed { i, t ->
                when {
                    i < step -> "✅ $t"
                    i == step -> "⏳ $t…"
                    else -> "⬜ $t"
                }
            }.joinToString("\n")
        }
    }

    /** QR / deep-link join: join hotspot Wi-Fi first (if needed), then the party. */
    private fun startJoinFlow(info: Protocol.JoinInfo, rawName: String) {
        pendingJoin = info
        pendingName = rawName
        val gateway = NetUtil.gatewayIp(this)
        val alreadyThere = gateway == info.ip
        if (info.ssid.isBlank() || alreadyThere || Build.VERSION.SDK_INT < 30) {
            if (info.ssid.isNotBlank() && !alreadyThere && Build.VERSION.SDK_INT < 30) {
                setStatus("First connect this phone to hotspot \"${info.ssid}\" in Wi-Fi settings, then the party connects.")
            }
            setSteps(1)
            joinParty(info.ip, info.port, info.code, rawName)
            return
        }
        setSteps(0)
        setStatus("Joining hotspot \"${info.ssid}\"… approve the Android Wi-Fi prompt.")
        try {
            val suggestion = android.net.wifi.WifiNetworkSuggestion.Builder()
                .setSsid(info.ssid)
                .apply { if (info.pass.isNotBlank()) setWpa2Passphrase(info.pass) }
                .build()
            val intent = Intent(Settings.ACTION_WIFI_ADD_NETWORKS).apply {
                putParcelableArrayListExtra(Settings.EXTRA_WIFI_NETWORK_LIST, arrayListOf(suggestion))
            }
            startActivityForResult(intent, 55)
        } catch (e: Exception) {
            setStatus("Connect to hotspot \"${info.ssid}\" in Wi-Fi settings (password on Host screen), then tap Join below.")
            setSteps(1)
            joinParty(info.ip, info.port, info.code, rawName)
        }
    }

    private fun joinParty(ip: String, port: Int, code: String, rawName: String) {
        listenerEngine?.disconnect()
        nsd?.stopDiscovery()
        try { ble?.stopScanning() } catch (e: Exception) {}
        radarView?.searching = false
        startService()
        setStatus("Connecting to the party…")
        val engine = ListenerEngine(ip, port, code,
            rawName.trim().ifEmpty { "Listener" },
            File(cacheDir, "songs").apply { mkdirs() },
            object : ListenerCallbacks {
                override fun onStatus(text: String) = setStatus(text)
                override fun onConnected(slot: Int) {
                    setSteps(2)
                    setStatus("Joined ✓ You are in slot $slot. The song downloads when the Host picks it — stay on this screen.")
                }
                override fun onDownloadProgress(pct: Int) {
                    handler.post {
                        downloadBar?.visibility = if (pct in 1..99) View.VISIBLE else View.GONE
                        downloadBar?.progress = pct
                    }
                    if (pct < 100) setStatus("Downloading song… $pct%")
                }
                override fun onFileReady(file: File, meta: FileMeta) {
                    handler.post {
                        player.prepareFile(file) { ok ->
                            if (ok) {
                                fileView?.text = "🎵 ${meta.name} (${fmtTime(meta.durationMs)})"
                                setSteps(3)
                                setStatus("Ready ✓ The song will play together when the Host presses Play.")
                                listenerEngine?.sendReady()
                            } else {
                                setStatus("⚠ Song can't be played on this phone — ask the Host for another file (MP3)")
                            }
                        }
                    }
                }
                override fun onPlayAt(hostTimeMs: Long, positionMs: Long) {
                    val le = listenerEngine ?: return
                    playing = true; baseHostTimeMs = hostTimeMs; basePositionMs = positionMs
                    handler.post {
                        player.playAt(le.clock.toLocalTimeMs(hostTimeMs), positionMs + manualOffsetMs)
                        setSteps(3)
                        setStatus("▶ Playing together")
                    }
                }
                override fun onPauseAt(hostTimeMs: Long, positionMs: Long) {
                    val le = listenerEngine ?: return
                    playing = false; baseHostTimeMs = hostTimeMs; basePositionMs = positionMs
                    handler.post {
                        player.pauseAt(le.clock.toLocalTimeMs(hostTimeMs))
                        setStatus("⏸ Paused by Host")
                    }
                }
                override fun onSeek(hostTimeMs: Long, positionMs: Long, isPlaying: Boolean) {
                    val le = listenerEngine ?: return
                    playing = isPlaying; baseHostTimeMs = hostTimeMs; basePositionMs = positionMs
                    handler.post {
                        if (isPlaying) player.playAt(le.clock.toLocalTimeMs(hostTimeMs), positionMs + manualOffsetMs)
                        else player.seekTo(positionMs)
                    }
                }
                override fun onCards(newCards: List<LyricCard>) {
                    cards = newCards; shownCardText = null
                }
                override fun onDisconnected(reason: String) {
                    playing = false
                    handler.post {
                        if (player.isPlaying) player.pauseAt(System.currentTimeMillis())
                        downloadBar?.visibility = View.GONE
                        setStatus("⚠ $reason")
                    }
                }
            })
        listenerEngine = engine
        engine.connect()
    }
}
