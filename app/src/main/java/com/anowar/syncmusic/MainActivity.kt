package com.anowar.syncmusic

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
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
import android.view.MotionEvent
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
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
import com.anowar.syncmusic.player.AmpPresets
import com.anowar.syncmusic.player.AmpSettings
import com.anowar.syncmusic.player.Amplifier
import com.anowar.syncmusic.player.AudioLatency
import com.anowar.syncmusic.player.PlayerController
import com.anowar.syncmusic.service.PartyState
import com.anowar.syncmusic.service.PlaybackService
import com.anowar.syncmusic.service.SyncWidgetProvider
import com.anowar.syncmusic.sync.Drift
import com.anowar.syncmusic.sync.DriftAction
import com.anowar.syncmusic.sync.TimingBalance
import com.anowar.syncmusic.ui.EqualizerView
import com.anowar.syncmusic.ui.PageNav
import com.anowar.syncmusic.ui.QrCode
import com.anowar.syncmusic.ui.RadarView
import com.anowar.syncmusic.ui.Theme
import com.anowar.syncmusic.ui.bigButton
import com.anowar.syncmusic.ui.card
import com.anowar.syncmusic.ui.cardBg
import com.anowar.syncmusic.ui.colouredGlow
import com.anowar.syncmusic.ui.gradientBg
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
    // Timing balance: auto output-latency compensation (default ON) +
    // manual early/late adjustment. See TimingBalance for sign rules.
    private var autoBalance = true
    @Volatile private var outputLatencyMs: Long = 50
    @Volatile private var outputRouteName: String = "Speaker"
    private var balanceReadout: TextView? = null
    private var balanceSlider: SeekBar? = null
    private var autoBalanceButton: TextView? = null
    private val audioDeviceCallback = object : android.media.AudioDeviceCallback() {
        override fun onAudioDevicesAdded(added: Array<out android.media.AudioDeviceInfo>?) {
            handler.post { refreshOutputLatency(routeChange = true) }
        }
        override fun onAudioDevicesRemoved(removed: Array<out android.media.AudioDeviceInfo>?) {
            handler.post { refreshOutputLatency(routeChange = true) }
        }
    }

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
    // Page navigation state (pages built once per shell, never rebuilt on switch)
    private var pages: List<View> = emptyList()
    private var navItems: List<LinearLayout> = emptyList()
    private var pagerBox: FrameLayout? = null
    private var currentPage = PageNav.HOME
    private var pageAnimating = false
    private var cardsListView: TextView? = null
    private var touchDownX = 0f
    private var touchDownY = 0f
    private var touchDownTime = 0L
    private var touchOnSeekBar = false
    private var fabButton: TextView? = null
    // Ready-gating: never play before the full song is downloaded+loaded.
    @Volatile private var listenerSongReady = false
    private var pendingPlay: Pair<Long, Long>? = null // hostTime, position
    private var lastPlayStartedLocalMs = 0L
    private var playButton: TextView? = null
    // Drift correction restraint (stutter fix)
    private var playStartedLocalMs = 0L
    private var lastDriftSeekMs = 0L
    private var bigDriftStreak = 0
    private val amplifier = Amplifier()
    private var lastDriftMs = 0L
    private val ampSliders = mutableListOf<SeekBar>()
    private var wifiLock: android.net.wifi.WifiManager.WifiLock? = null
    private var currentSongName: String = "No song yet"
    private var lastPartyStateKey: String = ""
    private val controlReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(ctx: android.content.Context?, intent: Intent?) {
            when (intent?.getStringExtra(PartyState.EXTRA_ACTION)) {
                PartyState.ACT_PLAY_PAUSE -> if (isHost && inSession) {
                    if (playing) hostPause() else hostPlay()
                }
                PartyState.ACT_LEAVE -> if (inSession) {
                    cleanupSession(); showRolePicker()
                }
            }
        }
    }

    private val ticker = object : Runnable {
        override fun run() {
            tick()
            handler.postDelayed(this, 500)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        player = PlayerController(this)
        loadAmpSettings()
        player.onSessionReady = { session -> amplifier.attach(session) }
        val prefs0 = getSharedPreferences("syncmusic", MODE_PRIVATE)
        manualOffsetMs = TimingBalance.snapManual(prefs0.getLong("offsetMs", 0))
        autoBalance = prefs0.getBoolean("autoBalance", true)
        refreshOutputLatency(routeChange = false)
        try {
            (getSystemService(Context.AUDIO_SERVICE) as? android.media.AudioManager)
                ?.registerAudioDeviceCallback(audioDeviceCallback, handler)
        } catch (e: Exception) {}
        player.onCompletion = { playing = false }
        val join = intent?.dataString?.let { Protocol.parseJoinLink(it) }
        if (join != null) {
            showListenerScreen(join)
        } else {
            showRolePicker()
        }
        handler.post(ticker)
        try {
            val filter = android.content.IntentFilter(PartyState.ACTION_CONTROL)
            if (android.os.Build.VERSION.SDK_INT >= 33) {
                registerReceiver(controlReceiver, filter, RECEIVER_NOT_EXPORTED)
            } else {
                @Suppress("UnspecifiedRegisterReceiverFlag") registerReceiver(controlReceiver, filter)
            }
        } catch (e: Exception) {}
    }

    /** Push song/status to media notification + home-screen widget. */
    private fun updatePartyState() {
        if (!inSession) return
        val members = if (isHost) (hostEngine?.clientCount() ?: 0) + 1 else 0
        val status = when {
            playing -> "Playing together" + if (members > 0) " • $members people" else ""
            isHost -> "Party open" + if (members > 1) " • $members people" else " • waiting for friends"
            listenerSongReady -> "Ready ✓ waiting for Host"
            else -> "Loading song…"
        }
        val key = "$currentSongName|$status|$playing|$isHost|$members"
        if (key == lastPartyStateKey) return
        lastPartyStateKey = key
        PartyState.save(this, currentSongName, status, playing, isHost, members)
        SyncWidgetProvider.refresh(this)
        try {
            startForegroundService(Intent(this, PlaybackService::class.java)
                .putExtra("song", currentSongName).putExtra("status", status)
                .putExtra("playing", playing).putExtra("isHost", isHost))
        } catch (e: Exception) {}
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val join = intent.dataString?.let { Protocol.parseJoinLink(it) }
        if (join != null) showListenerScreen(join)
    }

    override fun onDestroy() {
        try {
            (getSystemService(Context.AUDIO_SERVICE) as? android.media.AudioManager)
                ?.unregisterAudioDeviceCallback(audioDeviceCallback)
        } catch (e: Exception) {}
        try { unregisterReceiver(controlReceiver) } catch (e: Exception) {}
        handler.removeCallbacks(ticker)
        cleanupSession()
        if (::player.isInitialized) player.release()
        super.onDestroy()
    }

    @Deprecated("Back: Home page first, then leave session")
    override fun onBackPressed() {
        when (PageNav.backAction(currentPage, inSession)) {
            "home" -> selectPage(PageNav.HOME)
            "leave" -> showRolePicker()
            else -> super.onBackPressed()
        }
    }

    // ---------- common ----------

    // ---------- page shell: swipe pages + bottom navigation ----------

    private fun pageScroll(): Pair<ScrollView, LinearLayout> {
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(16))
            setBackgroundColor(Theme.BG)
        }
        val scroll = ScrollView(this).apply {
            setBackgroundColor(Theme.BG)
            isFillViewport = true
            addView(col)
        }
        return scroll to col
    }

    private fun placeholderPage(tab: String, text: String): View {
        val (scroll, col) = pageScroll()
        col.addView(title(tab))
        val box = card()
        box.addView(label(text, Theme.TEXT, 16f))
        col.addView(box)
        col.addView(bigButton("Go to Home", Theme.ACCENT2).apply {
            setOnClickListener { selectPage(PageNav.HOME) }
        })
        return scroll
    }

    private fun buildShell(pageViews: List<View>, startPage: Int, initialStatus: String) {
        pages = pageViews
        currentPage = PageNav.clamp(startPage)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Theme.BG)
        }
        // Persistent status banner above the bottom bar (visible on every page)
        statusView = TextView(this).apply {
            text = initialStatus
            textSize = 14f
            setTextColor(Theme.WARN)
            background = cardBg(Theme.CARD, 0f, this@MainActivity)
            setPadding(dp(16), dp(8), dp(16), dp(8))
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        root.addView(statusView)

        pagerBox = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
            )
        }
        pageViews.forEachIndexed { i, page ->
            page.layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
            page.visibility = if (i == currentPage) View.VISIBLE else View.GONE
            pagerBox!!.addView(page)
        }
        root.addView(pagerBox)

        // Bottom navigation bar (like the DMP app): icon + label, pill highlight
        val nav = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(Theme.CARD)
            setPadding(dp(8), dp(6), dp(8), dp(8))
        }
        val icons = listOf("ic_nav_home", "ic_nav_party", "ic_nav_player", "ic_nav_lyrics")
            .map { resources.getIdentifier(it, "drawable", packageName) }
        navItems = PageNav.TABS.mapIndexed { i, tab ->
            val item = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(dp(4), dp(6), dp(4), dp(4))
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                    .apply { leftMargin = dp(3); rightMargin = dp(3) }
                isClickable = true
                isFocusable = true
                setOnClickListener { selectPage(i) }
            }
            item.addView(ImageView(this).apply {
                setImageResource(icons[i])
                layoutParams = LinearLayout.LayoutParams(dp(24), dp(24))
            })
            item.addView(TextView(this).apply {
                text = tab; textSize = 12f; gravity = Gravity.CENTER
                setTextColor(Theme.TEXT)
            })
            nav.addView(item)
            item
        }
        root.addView(nav)
        updateNav()
        val frame = FrameLayout(this).apply { setBackgroundColor(Theme.BG); addView(root) }
        fabButton = TextView(this).apply {
            text = "+"; textSize = 30f; gravity = Gravity.CENTER
            setTextColor(android.graphics.Color.WHITE)
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            background = gradientBg(Theme.ACCENT2, 28f, this@MainActivity)
            colouredGlow(Theme.ACCENT2)
            layoutParams = FrameLayout.LayoutParams(dp(56), dp(56)).apply {
                gravity = Gravity.BOTTOM or Gravity.END
                rightMargin = dp(18); bottomMargin = dp(96)
            }
            isClickable = true
        }
        frame.addView(fabButton)
        frame.alpha = 0f
        setContentView(frame)
        frame.animate().alpha(1f).setDuration(240).start()
    }

    private fun updateNav() {
        navItems.forEachIndexed { i, item ->
            val selected = i == currentPage
            item.background = if (selected) cardBg(Theme.ACCENT, 18f, this) else null
            val icon = item.getChildAt(0) as ImageView
            val text = item.getChildAt(1) as TextView
            icon.setColorFilter(if (selected) android.graphics.Color.WHITE else Theme.MUTED)
            text.setTextColor(if (selected) android.graphics.Color.WHITE else Theme.MUTED)
            text.typeface = if (selected) android.graphics.Typeface.DEFAULT_BOLD
                else android.graphics.Typeface.DEFAULT
            if (selected) {
                item.scaleX = 0.92f; item.scaleY = 0.92f
                item.animate().scaleX(1f).scaleY(1f).setDuration(220).start()
            }
        }
    }

    private fun selectPage(index: Int) {
        val target = PageNav.clamp(index)
        if (target == currentPage || pages.isEmpty() || pageAnimating) return
        val dir = PageNav.direction(currentPage, target)
        val oldPage = pages[currentPage]
        val newPage = pages[target]
        currentPage = target
        updateNav()
        val width = (pagerBox?.width ?: 0).takeIf { it > 0 } ?: dp(380)
        pageAnimating = true
        newPage.visibility = View.VISIBLE
        newPage.translationX = dir * width.toFloat()
        newPage.animate().translationX(0f).setDuration(270)
            .setInterpolator(android.view.animation.DecelerateInterpolator())
            .withEndAction { pageAnimating = false }
            .start()
        oldPage.animate().translationX(-dir * width.toFloat()).setDuration(270)
            .setInterpolator(android.view.animation.DecelerateInterpolator())
            .withEndAction {
                oldPage.visibility = View.GONE
                oldPage.translationX = 0f
            }
            .start()
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                touchDownX = ev.rawX; touchDownY = ev.rawY
                touchDownTime = ev.eventTime
                touchOnSeekBar = isTouchOnSeekBar(ev)
            }
            MotionEvent.ACTION_UP -> {
                if (!touchOnSeekBar && pages.isNotEmpty()) {
                    val target = PageNav.swipeTarget(
                        currentPage, ev.rawX - touchDownX, ev.rawY - touchDownY,
                        ev.eventTime - touchDownTime
                    )
                    if (target != null) {
                        selectPage(target)
                        return true
                    }
                }
            }
        }
        return super.dispatchTouchEvent(ev)
    }

    private fun isTouchOnSeekBar(ev: MotionEvent): Boolean {
        val sb = seekBar ?: return false
        if (!sb.isShown) return false
        val loc = IntArray(2)
        sb.getLocationOnScreen(loc)
        return ev.rawX >= loc[0] && ev.rawX <= loc[0] + sb.width &&
            ev.rawY >= loc[1] - dp(14) && ev.rawY <= loc[1] + sb.height + dp(14)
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
        // Max-performance Wi-Fi during the party: low-latency lock stops
        // the radio dozing between packets (a stutter source). Band/speed
        // itself is phone hardware — 5GHz hotspot tip is shown to host.
        try {
            if (wifiLock == null) {
                val wifi = applicationContext.getSystemService(android.net.wifi.WifiManager::class.java)
                val mode = if (android.os.Build.VERSION.SDK_INT >= 29)
                    android.net.wifi.WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                else android.net.wifi.WifiManager.WIFI_MODE_FULL_HIGH_PERF
                wifiLock = wifi?.createWifiLock(mode, "syncmusic-party")?.apply {
                    setReferenceCounted(false); acquire()
                }
            }
        } catch (e: Exception) {}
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
        try { wifiLock?.release() } catch (e: Exception) {}
        wifiLock = null
        stopService()
    }

    /** Total shift: this phone's player runs this far ahead so the heard sound aligns. */
    private fun balanceShiftMs(): Long =
        TimingBalance.totalShiftMs(autoBalance, outputLatencyMs, manualOffsetMs)

    private fun autoLatencyMs(): Long = if (autoBalance) outputLatencyMs else 0L

    /**
     * Re-measure this phone's output delay (speaker/Bluetooth/...).
     * Called on start, on route change, and periodically while playing.
     */
    private fun refreshOutputLatency(routeChange: Boolean) {
        val oldShift = balanceShiftMs()
        val est = AudioLatency.estimate(this, player.routedDeviceType())
        var latency = est.latencyMs
        // While playing, refine with the player's render timestamp.
        player.measuredLatencyMs()?.let { measured ->
            latency = TimingBalance.smoothLatency(outputLatencyMs, measured)
        }
        outputLatencyMs = TimingBalance.clampAutoLatency(latency)
        outputRouteName = est.routeName
        val delta = balanceShiftMs() - oldShift
        if (routeChange && playing && player.isPlaying && kotlin.math.abs(delta) >= 20) {
            // Headphones/Bluetooth (dis)connected mid-song: jump the player
            // by the delay difference so the heard sound stays in place.
            player.seekTo(player.positionMs + delta)
            setStatus("🎧 Sound output changed ($outputRouteName) — timing auto-balanced ✓")
        }
        updateBalanceUi()
    }

    private fun setManualOffset(newMs: Long) {
        val snapped = TimingBalance.snapManual(newMs)
        val delta = snapped - manualOffsetMs
        if (delta == 0L) { updateBalanceUi(); return }
        manualOffsetMs = snapped
        getSharedPreferences("syncmusic", MODE_PRIVATE).edit()
            .putLong("offsetMs", manualOffsetMs).apply()
        // Apply at once (10ms steps are inaudible as jumps, and waiting for
        // drift correction would leave small balances unapplied).
        if (playing && player.isPlaying) player.seekTo(player.positionMs + delta)
        updateBalanceUi()
    }

    private fun setAutoBalance(on: Boolean) {
        if (on == autoBalance) return
        val oldShift = balanceShiftMs()
        autoBalance = on
        getSharedPreferences("syncmusic", MODE_PRIVATE).edit()
            .putBoolean("autoBalance", on).apply()
        val delta = balanceShiftMs() - oldShift
        if (playing && player.isPlaying && delta != 0L) {
            player.seekTo(player.positionMs + delta)
        }
        updateBalanceUi()
    }

    private fun updateBalanceUi() {
        autoBalanceButton?.let { btn ->
            btn.text = if (autoBalance) "Auto balance: ON ✓  (recommended)"
                       else "Auto balance: OFF — tap to turn on"
            btn.background = gradientBg(
                if (autoBalance) Theme.ACCENT else Theme.CARD2, 18f, this)
            btn.setTextColor(if (autoBalance) android.graphics.Color.WHITE else Theme.TEXT)
        }
        balanceSlider?.progress = ((manualOffsetMs / 10) + 50).toInt().coerceIn(0, 100)
        val le = listenerEngine
        val clockLine = if (!isHost && le != null && le.clock.sampleCount() >= 3)
            "\nClock sync with Host: ±${le.clock.jitterMs()} ms" +
                " (network ${le.clock.medianRttMs()} ms)"
        else ""
        balanceReadout?.text =
            (if (autoBalance)
                "Auto: $outputRouteName delay ~$outputLatencyMs ms — corrected by itself ✓"
             else
                "Auto is OFF. $outputRouteName delay ~$outputLatencyMs ms is NOT corrected.") +
            "\nManual: ${TimingBalance.manualLabel(manualOffsetMs)}" +
            "\nTotal shift: ${if (balanceShiftMs() >= 0) "+" else ""}${balanceShiftMs()} ms" +
            clockLine
    }

    /** Player-page card: auto balance + clear manual early/late controls. */
    private fun timingBalanceCard(col: LinearLayout) {
        val box = card()
        box.addView(label("⚖  Timing Balance — early / late fix", Theme.TEXT, 17f))
        box.addView(label(
            "Every phone's speaker/Bluetooth delays sound differently, so one " +
            "phone can sound a bit early and another a bit late. Auto balance " +
            "measures this phone's delay and corrects it by itself."))
        autoBalanceButton = bigButton("Auto balance: ON ✓  (recommended)").apply {
            textSize = 15f
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(52))
                .apply { topMargin = dp(6); bottomMargin = dp(6) }
            setOnClickListener { setAutoBalance(!autoBalance) }
        }
        box.addView(autoBalanceButton)
        balanceReadout = label("", Theme.TEXT, 14f)
        box.addView(balanceReadout)
        box.addView(label("Still hearing an echo? Adjust this phone by hand:", Theme.TEXT, 15f))
        balanceSlider = SeekBar(this).apply {
            max = 100
            progress = ((manualOffsetMs / 10) + 50).toInt().coerceIn(0, 100)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                    if (fromUser) setManualOffset((p - 50) * 10L)
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
        }
        box.addView(balanceSlider)
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row.addView(bigButton("◀ −10 ms\nSounds early", Theme.ACCENT2).apply {
            textSize = 14f
            layoutParams = LinearLayout.LayoutParams(0, dp(56), 1f).apply { rightMargin = dp(4) }
            setOnClickListener { setManualOffset(manualOffsetMs - TimingBalance.MANUAL_STEP_MS) }
        })
        row.addView(bigButton("+10 ms ▶\nSounds late", Theme.ACCENT2).apply {
            textSize = 14f
            layoutParams = LinearLayout.LayoutParams(0, dp(56), 1f)
                .apply { leftMargin = dp(4); rightMargin = dp(4) }
            setOnClickListener { setManualOffset(manualOffsetMs + TimingBalance.MANUAL_STEP_MS) }
        })
        row.addView(bigButton("Reset", Theme.CARD2).apply {
            textSize = 14f; setTextColor(Theme.TEXT)
            layoutParams = LinearLayout.LayoutParams(0, dp(56), 1f).apply { leftMargin = dp(4) }
            setOnClickListener { setManualOffset(0) }
        })
        box.addView(row)
        box.addView(label(
            if (isHost) "Tip: on the Party page, tap a friend's slot to fix " +
                "their timing from here. Their slot shows ±ms timing health."
            else "Move slowly until the echo becomes one clear sound. " +
                "Your setting is remembered on this phone."))
        col.addView(box)
        updateBalanceUi()
    }

    private fun tick() {
        tickCount++
        equalizerView?.playing = playing && player.isPlaying
        // Host IP can appear/change after hotspot is switched on: keep the
        // party info, QR code and Bluetooth advert up to date automatically.
        if (isHost && inSession && tickCount % 4 == 0) refreshHostPartyInfo()
        if (tickCount % 8 == 0) refreshOutputLatency(routeChange = false)
        if (!player.prepared) return
        val pos = player.positionMs
        positionView?.text = "${fmtTime(pos)} / ${fmtTime(player.durationMs)}" +
            if (!isHost && listenerEngine != null && playing)
                if (kotlin.math.abs(lastDriftMs) <= 80) "   •   In sync ✓"
                else "   •   Syncing…"
            else ""
        if (!seeking) {
            seekBar?.let {
                it.max = (player.durationMs / 1000).toInt().coerceAtLeast(1)
                it.progress = (pos / 1000).toInt()
            }
        }
        updateLyric(pos)
        val le = listenerEngine
        // Drift check only every 2s, never in the first 4s after start,
        // hard seek only on repeated big drift with a long cooldown.
        // (Checking every 500ms with tight thresholds = constant audible
        // corrections = the "stuttering" the user heard.)
        if (!isHost && le != null && playing && player.isPlaying && tickCount % 4 == 0 &&
            System.currentTimeMillis() - playStartedLocalMs > 4000) {
            val hostNow = le.clock.hostNowMs()
            if (hostNow >= baseHostTimeMs) {
                val expected = Drift.expectedPosition(basePositionMs, baseHostTimeMs, hostNow, balanceShiftMs())
                val drift = expected - pos
                lastDriftMs = drift
                when (val action = Drift.decide(drift)) {
                    DriftAction.NONE -> { bigDriftStreak = 0; player.setSpeed(1.0f) }
                    DriftAction.SPEED_UP, DriftAction.SLOW_DOWN -> {
                        bigDriftStreak = 0; player.setSpeed(Drift.speedFor(action))
                    }
                    DriftAction.SEEK -> {
                        bigDriftStreak++
                        val now = System.currentTimeMillis()
                        if (bigDriftStreak >= 2 && now - lastDriftSeekMs > 8000) {
                            lastDriftSeekMs = now; bigDriftStreak = 0
                            player.seekTo(expected); player.setSpeed(1.0f)
                        } else {
                            // Nudge gently while confirming the drift is real.
                            player.setSpeed(if (drift > 0) 1.005f else 0.995f)
                        }
                    }
                }
            }
        }
        if (tickCount % 4 == 0) updatePartyState()
        // Host Play button shows ready count.
        if (isHost) hostEngine?.let { e ->
            val total = e.clientCount()
            playButton?.text = if (total == 0) "▶  Play"
                else "▶  Play (${e.readyCount()}/$total ready)"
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
            textSize = 22f; setTextColor(Theme.TEXT); gravity = Gravity.CENTER
            setPadding(dp(8), dp(22), dp(8), dp(22)); minHeight = dp(110)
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
        amplifierCard(col)
    }

    private fun loadAmpSettings() {
        val p = getSharedPreferences("syncmusic", MODE_PRIVATE)
        amplifier.settings = AmpSettings(
            boostDb = p.getInt("ampBoost", 0), bass = p.getInt("ampBass", 0),
            treble = p.getInt("ampTreble", 0), surround = p.getInt("ampSurround", 0),
            preset = p.getString("ampPreset", "Normal") ?: "Normal")
    }

    private fun saveAmpSettings() {
        val s = amplifier.settings
        getSharedPreferences("syncmusic", MODE_PRIVATE).edit()
            .putInt("ampBoost", s.boostDb).putInt("ampBass", s.bass)
            .putInt("ampTreble", s.treble).putInt("ampSurround", s.surround)
            .putString("ampPreset", s.preset).apply()
        amplifier.apply()
    }

    /** Sound Amplifier style controls — this phone's sound only. */
    private fun amplifierCard(col: LinearLayout) {
        col.addView(label("🔊  Amplifier — this phone's sound", Theme.TEXT, 17f))
        col.addView(label("Boost quiet sound, tune bass/treble. Each phone sets its own; timing stays together.", Theme.MUTED, 13f))
        ampSliders.clear()
        // Preset buttons, two rows of three
        AmpPresets.names.chunked(3).forEach { rowNames ->
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            rowNames.forEach { name ->
                row.addView(bigButton(name).apply {
                    layoutParams = LinearLayout.LayoutParams(0, dp(48), 1f)
                        .apply { leftMargin = dp(3); rightMargin = dp(3); topMargin = dp(4) }
                    textSize = 13f
                    setOnClickListener {
                        amplifier.settings = AmpPresets.forName(name)
                        refreshAmpSliders(); saveAmpSettings()
                        setStatus("Amplifier preset: $name")
                    }
                })
            }
            col.addView(row)
        }
        fun ampSlider(title: String, max: Int, value: Int, onChange: (Int) -> Unit) {
            col.addView(label(title))
            val sb = SeekBar(this).apply {
                this.max = max; progress = value
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                        if (fromUser) { onChange(p); saveAmpSettings() }
                    }
                    override fun onStartTrackingTouch(sb: SeekBar?) {}
                    override fun onStopTrackingTouch(sb: SeekBar?) {}
                })
            }
            ampSliders.add(sb)
            col.addView(sb)
        }
        val s = amplifier.settings
        ampSlider("Sound boost (louder than normal)", 15, s.boostDb) { amplifier.settings.boostDb = it }
        ampSlider("Bass (low sounds)", 100, s.bass) { amplifier.settings.bass = it }
        ampSlider("Treble (high sounds)", 100, s.treble + 50) { amplifier.settings.treble = it - 50 }
        ampSlider("Surround", 100, s.surround) { amplifier.settings.surround = it }
    }

    private fun refreshAmpSliders() {
        val s = amplifier.settings
        val values = listOf(s.boostDb, s.bass, s.treble + 50, s.surround)
        ampSliders.forEachIndexed { i, sb -> if (i < values.size) sb.progress = values[i] }
    }

    private fun stepCard(col: LinearLayout, steps: List<String>) {
        val box = card()
        steps.forEachIndexed { i, s ->
            box.addView(label("${i + 1}.  $s", Theme.TEXT, 15f))
        }
        col.addView(box)
    }

    // ---------- shared page pieces ----------

    private fun headerRow(col: LinearLayout, heading: String, sub: String) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        row.addView(TextView(this).apply {
            text = "♪"; textSize = 22f; gravity = Gravity.CENTER
            setTextColor(android.graphics.Color.WHITE)
            background = gradientBg(Theme.ACCENT2, 26f, this@MainActivity)
            layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
            elevation = dp(4).toFloat()
        })
        val texts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                .apply { leftMargin = dp(12) }
        }
        texts.addView(title(heading, 26f))
        texts.addView(label(sub, Theme.MUTED, 13f))
        row.addView(texts)
        row.addView(TextView(this).apply {
            text = "v0.4.1"; textSize = 12f; gravity = Gravity.CENTER
            setTextColor(Theme.MUTED)
            background = cardBg(Theme.CARD2, 16f, this@MainActivity)
            setPadding(dp(10), dp(5), dp(10), dp(5))
        })
        col.addView(row)
    }

    /** Colourful gradient tile like the reference UI, with a small badge. */
    private fun gradientTile(badge: String, big: String, caption: String, color: Int): View {
        val tile = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            background = cardBg(Theme.CARD, 20f, this@MainActivity)
            elevation = dp(5).toFloat()
            setPadding(dp(8), dp(12), dp(8), dp(12))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                .apply { leftMargin = dp(4); rightMargin = dp(4) }
        }
        tile.addView(TextView(this).apply {
            text = badge; textSize = 11f; gravity = Gravity.CENTER
            setTextColor(android.graphics.Color.WHITE)
            background = gradientBg(color, 12f, this@MainActivity)
            layoutParams = LinearLayout.LayoutParams(dp(22), dp(22))
                .apply { gravity = Gravity.START }
        })
        tile.addView(TextView(this).apply {
            text = big; textSize = 26f; gravity = Gravity.CENTER
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setTextColor(android.graphics.Color.WHITE)
            background = gradientBg(color, 18f, this@MainActivity)
            layoutParams = LinearLayout.LayoutParams(dp(64), dp(64))
                .apply { topMargin = dp(4); bottomMargin = dp(8) }
            elevation = dp(6).toFloat()
        })
        tile.addView(label(caption, Theme.TEXT, 13f).apply { gravity = Gravity.CENTER })
        return tile
    }

    private fun tilesRow(col: LinearLayout) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(8), 0, dp(8))
        }
        row.addView(gradientTile("1", "15", "Phones together", Theme.ACCENT2))
        row.addView(gradientTile("2", "QR", "Scan & join", Theme.ACCENT))
        row.addView(gradientTile("3", "♪", "Fully offline", Theme.WARN))
        col.addView(row)
    }

    private fun refreshCardsList() {
        cardsListView?.text = if (cards.isEmpty())
            "No lyric cards yet. The Host can add cards and they appear here on every phone."
        else cards.joinToString("\n") { "${fmtTime(it.atMs)}  —  ${it.text}" }
    }

    private fun lyricsPage(composer: Boolean, engine: HostEngine?): View {
        val (scroll, col) = pageScroll()
        headerRow(col, "Lyrics", "Cards appear with the song")
        lyricCardView(col)
        val listBox = card()
        listBox.addView(label("All cards", Theme.TEXT, 16f))
        cardsListView = label("")
        listBox.addView(cardsListView)
        col.addView(listBox)
        refreshCardsList()
        if (composer && engine != null) {
            val box = card()
            box.addView(label("Add a lyric / note card", Theme.TEXT, 16f))
            val lyricText = input("Type a lyric line or a short note")
            val lyricSec = input("Show at second (blank = current time)").apply {
                inputType = android.text.InputType.TYPE_CLASS_NUMBER
            }
            box.addView(lyricText); box.addView(lyricSec)
            box.addView(bigButton("Add card and send to everyone", Theme.ACCENT2).apply {
                setOnClickListener {
                    val text = lyricText.text.toString().trim()
                    if (text.isEmpty()) { setStatus("Type the card text first"); return@setOnClickListener }
                    val sec = lyricSec.text.toString().toLongOrNull()
                    val atMs = if (sec != null) sec * 1000 else player.positionMs
                    cards = (cards + LyricCard(atMs, text)).sortedBy { it.atMs }
                    engine.updateCards(cards)
                    lyricText.setText("")
                    refreshCardsList()
                    setStatus("Card sent ✓")
                }
            })
            col.addView(box)
        } else {
            col.addView(label("Only the Host adds cards. They pop up here automatically at the right second."))
        }
        return scroll
    }

    // ---------- role picker (Home) ----------

    private fun showRolePicker() {
        cleanupSession()
        player.release()
        cards = emptyList(); shownCardText = null
        val (scroll, col) = pageScroll()
        headerRow(col, "SyncMusic", "Version 0.4.0")
        tilesRow(col)
        radarView = RadarView(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(96), dp(96)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
            }
        }
        col.addView(radarView)
        col.addView(label(
            "Listen to the same song together on 15 phones — no internet needed. " +
            "One person is the Host and picks the song. Everyone else joins as a Listener.",
            Theme.MUTED, 15f
        ).apply { gravity = Gravity.CENTER })
        col.addView(bigButton("🎉  Create Party (I'm the Host)").apply {
            setOnClickListener { requestSessionPermissions(); showHostScreen() }
        })
        col.addView(bigButton("🎧  Join Party (I'm a Listener)", Theme.ACCENT2).apply {
            setOnClickListener { requestSessionPermissions(); showListenerScreen(null) }
        })
        val how = card()
        how.addView(label("How it works", Theme.TEXT, 16f))
        how.addView(label(
            "The Host turns on their phone hotspot, Listeners connect to that hotspot, " +
            "then join the party inside this app. Bluetooth helps phones find the party nearby; " +
            "the music itself travels over the hotspot/Wi-Fi, because Bluetooth is too slow for 15 phones."
        ))
        col.addView(how)
        buildShell(
            listOf(
                scroll,
                placeholderPage("Party", "Create a party or join a friend's party from Home — the party, QR code and people will appear here."),
                placeholderPage("Player", "The song controls will appear here once you are in a party."),
                placeholderPage("Lyrics", "Lyric cards will appear here once you are in a party.")
            ),
            PageNav.HOME,
            "Create a party or join a friend's party"
        )
        fabButton?.setOnClickListener { requestSessionPermissions(); showHostScreen() }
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

        // ----- Home page: setup steps -----
        val (homeScroll, home) = pageScroll()
        headerRow(home, "Your Party", "You are the Host")
        tilesRow(home)
        stepCard(home, listOf(
            "Turn ON your phone hotspot. Friends connect to it like normal Wi-Fi.",
            "Go to Player page and pick a song.",
            "Friends tap Join Party, then your party — or scan the QR on the Party page.",
            "When a friend shows green \"Ready\", press Play on the Player page."
        ))
        home.addView(bigButton("📶  Open Hotspot Settings", Theme.ACCENT2).apply {
            setOnClickListener { openHotspotSettings() }
        })
        home.addView(bigButton("Hotspot name & password (for QR auto-join)", Theme.CARD2).apply {
            setTextColor(Theme.TEXT)
            setOnClickListener { showHotspotInfoDialog() }
        })
        val tip = card()
        tip.addView(label(
            "For fastest speed: in hotspot settings choose 5 GHz band if your phone offers it, and keep phones close. " +
            "Tip: many phone hotspots allow only 8–10 people. For a full 15, use home Wi-Fi or a small router. " +
            "Bluetooth only helps friends find this party — keep the hotspot on for the music."
        ))
        home.addView(tip)
        home.addView(bigButton("End party", Theme.BAD).apply {
            setOnClickListener { showRolePicker() }
        })

        // ----- Party page: QR + people -----
        val (partyScroll, party) = pageScroll()
        headerRow(party, "Party", "Friends scan, join, listen")
        val info = card()
        val qrRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        qrView = ImageView(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(168), dp(168))
            background = cardBg(android.graphics.Color.WHITE, 16f, this@MainActivity)
            setPadding(dp(8), dp(8), dp(8), dp(8))
        }
        qrRow.addView(qrView)
        val infoCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                .apply { leftMargin = dp(14) }
        }
        partyInfoView = label("", Theme.TEXT, 16f)
        infoCol.addView(partyInfoView)
        infoCol.addView(bigButton("Share party link", Theme.ACCENT2).apply {
            textSize = 14f
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(48)
            ).apply { topMargin = dp(8); bottomMargin = dp(4) }
            setOnClickListener { shareParty() }
        })
        infoCol.addView(bigButton("Copy code", Theme.CARD2).apply {
            textSize = 14f; setTextColor(Theme.TEXT)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(48)
            ).apply { topMargin = dp(4); bottomMargin = dp(4) }
            setOnClickListener {
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("SyncMusic code", hostCode))
                setStatus("Party code copied: $hostCode")
            }
        })
        qrRow.addView(infoCol)
        info.addView(qrRow)
        info.addView(label("Friends can scan this QR code with their phone camera to join.", Theme.MUTED, 13f)
            .apply { gravity = Gravity.CENTER })
        party.addView(info)

        val people = card()
        val peopleHead = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        peopleHead.addView(label("People in the party (15 slots)", Theme.TEXT, 16f).apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        radarView = RadarView(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(44), dp(44))
        }
        peopleHead.addView(radarView)
        people.addView(peopleHead)
        slotGrid = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        people.addView(slotGrid)
        party.addView(people)

        // ----- Player page -----
        val (playerScroll, playerCol) = pageScroll()
        headerRow(playerCol, "Player", "You control play for everyone")
        val songBox = card()
        fileView = label("No song picked yet", Theme.TEXT, 16f)
        songBox.addView(fileView)
        songBox.addView(bigButton("📂  Pick a song (from this phone)").apply {
            setOnClickListener { pickSong() }
        })
        playerCol.addView(songBox)
        val controls = card()
        playerControls(controls, hostControls = true)
        playerCol.addView(controls)
        timingBalanceCard(playerCol)
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        playButton = bigButton("▶  Play").apply {
            layoutParams = LinearLayout.LayoutParams(0, dp(60), 1f).apply { rightMargin = dp(6) }
            setOnClickListener { hostPlay() }
        }
        row.addView(playButton)
        row.addView(bigButton("⏸  Pause", Theme.WARN).apply {
            layoutParams = LinearLayout.LayoutParams(0, dp(60), 1f).apply { leftMargin = dp(6) }
            setOnClickListener { hostPause() }
        })
        playerCol.addView(row)

        buildShell(
            listOf(homeScroll, partyScroll, playerScroll, lyricsPage(composer = true, engine = engine)),
            PageNav.PARTY,
            if (started) "Waiting for friends… turn on the hotspot and pick a song."
            else "⚠ Party could not start. Close other music apps and reopen SyncMusic."
        )
        fabButton?.setOnClickListener { pickSong() }
        refreshHostPartyInfo(force = true)
        renderSlots(engine.slots.map { it.copy() })
        // Gentle pulse so the QR draws the eye.
        qrView?.let { qv ->
            qrAnimator?.cancel()
            qrAnimator = android.animation.ObjectAnimator.ofFloat(qv, "scaleX", 1f, 1.03f).apply {
                duration = 900
                repeatCount = android.animation.ValueAnimator.INFINITE
                repeatMode = android.animation.ValueAnimator.REVERSE
                addUpdateListener { qv.scaleY = qv.scaleX }
                start()
            }
        }
    }

    private fun pickSong() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "audio/*"
        }
        startActivityForResult(intent, 42)
    }

    private fun showHotspotInfoDialog() {
        val prefs = getSharedPreferences("syncmusic", MODE_PRIVATE)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), dp(4))
        }
        box.addView(label(
            "Android does not let apps read these, so type them once — SyncMusic remembers them. " +
            "Find them in Settings → Hotspot & tethering → Wi-Fi hotspot. Then friends who scan the QR " +
            "join your hotspot automatically."
        ))
        val ssidInput = input("Hotspot name (SSID)", prefs.getString("hotspotSsid", "") ?: "")
        val passInput = input("Hotspot password", prefs.getString("hotspotPass", "") ?: "")
        box.addView(ssidInput); box.addView(passInput)
        AlertDialog.Builder(this)
            .setTitle("Your hotspot name & password")
            .setView(box)
            .setPositiveButton("Save into QR code") { _, _ ->
                prefs.edit()
                    .putString("hotspotSsid", ssidInput.text.toString().trim())
                    .putString("hotspotPass", passInput.text.toString())
                    .apply()
                refreshHostPartyInfo(force = true)
                setStatus("Saved ✓ The QR code now joins friends to your hotspot automatically.")
            }
            .setNegativeButton("Cancel", null)
            .show()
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
                    SlotStatus.EMPTY -> Theme.CARD2
                    SlotStatus.CONNECTED -> 0xFFDCE9FF.toInt()
                    SlotStatus.DOWNLOADING -> 0xFFFFE3C2.toInt()
                    SlotStatus.READY -> Theme.ACCENT
                    SlotStatus.PLAYING -> Theme.ACCENT2
                    SlotStatus.DISCONNECTED -> 0xFFFFD9D9.toInt()
                }
                val tv = TextView(this).apply {
                    text = slot.label(); textSize = 12f
                    setTextColor(if (slot.status == SlotStatus.READY || slot.status == SlotStatus.PLAYING) android.graphics.Color.WHITE else Theme.TEXT)
                    gravity = Gravity.CENTER
                    background = cardBg(color, 14f, this@MainActivity)
                    elevation = dp(2).toFloat()
                    setPadding(dp(4), dp(8), dp(4), dp(8))
                    layoutParams = LinearLayout.LayoutParams(0, dp(52), 1f).apply {
                        leftMargin = dp(3); rightMargin = dp(3); topMargin = dp(3); bottomMargin = dp(3)
                    }
                }
                if (slot.slot > 1 && slot.status != SlotStatus.EMPTY &&
                    slot.status != SlotStatus.DISCONNECTED) {
                    tv.setOnClickListener { showSlotBalanceDialog(slot) }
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

    /** Host taps a friend's slot: see their timing health, nudge ±10ms. */
    private fun showSlotBalanceDialog(slot: SlotState) {
        val engine = hostEngine ?: return
        val health = if (slot.syncJitterMs >= 0)
            "Clock sync: ±${slot.syncJitterMs} ms (network ${slot.syncRttMs} ms)\n" +
            "Their total balance shift: ${slot.balanceMs} ms"
        else "Timing health not reported yet — give it a few seconds."
        AlertDialog.Builder(this)
            .setTitle("⚖ ${slot.name} — timing")
            .setMessage("$health\n\nIf their phone sounds late compared to " +
                "everyone, tap +10. If it sounds early, tap −10. " +
                "Auto balance on their phone should handle most of it.")
            .setNegativeButton("◀ −10 ms (sounds early)") { _, _ ->
                engine.sendNudge(slot.slot, -TimingBalance.MANUAL_STEP_MS)
                setStatus("Sent −10 ms balance to ${slot.name}")
            }
            .setPositiveButton("+10 ms (sounds late) ▶") { _, _ ->
                engine.sendNudge(slot.slot, TimingBalance.MANUAL_STEP_MS)
                setStatus("Sent +10 ms balance to ${slot.name}")
            }
            .setNeutralButton("Close", null)
            .show()
    }

    private fun hostPlay() {
        val engine = hostEngine ?: return
        if (!player.prepared) { setStatus("Pick a song first, then press Play"); return }
        val loading = engine.loadingCount()
        if (loading > 0) {
            // Wait for everyone to fully load the song first (no stutter),
            // unless the host explicitly forces play.
            android.app.AlertDialog.Builder(this)
                .setTitle("Still loading…")
                .setMessage("$loading friend(s) are still downloading/loading the song. " +
                    "Wait until they show green \"Ready\" for clear, together playback.")
                .setNegativeButton("Wait", null)
                .setPositiveButton("Play anyway") { _, _ -> hostPlayNow() }
                .show()
            return
        }
        hostPlayNow()
    }

    private fun hostPlayNow() {
        val engine = hostEngine ?: return
        if (!player.prepared) return
        // Broadcast the AUDIBLE position; own player runs ahead by the
        // balance shift so the heard sound starts with everyone.
        var pos = (player.positionMs - autoLatencyMs()).coerceAtLeast(0)
        if (pos >= player.durationMs - 500) pos = 0
        // 2.5s pre-roll: every phone receives the start timestamp and
        // begins at the same second, together.
        val startAt = System.currentTimeMillis() + 2500
        playing = true; baseHostTimeMs = startAt; basePositionMs = pos
        engine.broadcastPlay(startAt, pos)
        player.playAt(startAt, TimingBalance.playerPositionFor(pos, balanceShiftMs()))
        val ready = engine.readyCount(); val total = engine.clientCount()
        setStatus("▶ Playing together — $ready of $total friends were Ready")
    }

    private fun hostPause() {
        val engine = hostEngine ?: return
        if (!player.prepared) return
        val pauseAt = System.currentTimeMillis() + 700
        val posAtPause = (if (player.isPlaying) player.positionMs + 700 else player.positionMs)
            .minus(autoLatencyMs()).coerceAtLeast(0)
        playing = false; baseHostTimeMs = pauseAt; basePositionMs = posAtPause
        engine.broadcastPause(pauseAt, posAtPause)
        // Pause own player early by the output delay so the heard stop aligns.
        player.pauseAt(pauseAt - autoLatencyMs())
        setStatus("⏸ Paused for everyone")
    }

    private fun hostSeek(positionMs: Long) {
        val engine = hostEngine ?: return
        if (!player.prepared) return
        val at = System.currentTimeMillis() + 1500
        val wasPlaying = player.isPlaying || playing
        baseHostTimeMs = at; basePositionMs = positionMs; playing = wasPlaying
        engine.broadcastSeek(at, positionMs, wasPlaying)
        if (wasPlaying) player.playAt(at, TimingBalance.playerPositionFor(positionMs, balanceShiftMs()))
        else player.seekTo(TimingBalance.playerPositionFor(positionMs, balanceShiftMs()))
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
                            currentSongName = name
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

        // ----- Home page: join choices -----
        val (homeScroll, home) = pageScroll()
        headerRow(home, "Join Party", "You are a Listener")
        tilesRow(home)
        stepCard(home, listOf(
            "Connect this phone to the Host's hotspot (or the same Wi-Fi).",
            "Scan the Host QR code below — or tap the party on the Party page.",
            "The song downloads, then plays together with everyone."
        ))
        val nameInput = input("Your name", Build.MODEL ?: "Listener")
        home.addView(nameInput)
        home.addView(bigButton("📷  Scan Host QR Code").apply {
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
        val bt = card()
        bt.addView(label(
            "Bluetooth helps this phone find the party nearby. The music comes through the " +
            "hotspot/Wi-Fi — Bluetooth alone is too slow to send a song to 15 phones, so keep Wi-Fi on."
        ))
        home.addView(bt)
        home.addView(bigButton("Leave party", Theme.BAD).apply {
            setOnClickListener { showRolePicker() }
        })

        // ----- Party page: search + join status -----
        val (partyScroll, party) = pageScroll()
        headerRow(party, "Party", "Nearby parties appear here")
        val joinBox = card()
        stepsView = label("", Theme.ACCENT, 15f)
        joinBox.addView(stepsView)
        radarView = RadarView(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(84), dp(84)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
            }
        }
        joinBox.addView(radarView)
        val searchLabel = label("Searching for nearby parties…", Theme.WARN, 15f)
            .apply { gravity = Gravity.CENTER }
        joinBox.addView(searchLabel)
        val foundBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        joinBox.addView(foundBox)
        downloadBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100; progress = 0; visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(14)
            ).apply { topMargin = dp(6); bottomMargin = dp(6) }
        }
        joinBox.addView(downloadBar)
        party.addView(joinBox)
        val btnRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        btnRow.addView(bigButton("🔎  Search again", Theme.ACCENT2).apply {
            textSize = 15f
            layoutParams = LinearLayout.LayoutParams(0, dp(54), 1f).apply { rightMargin = dp(6) }
            setOnClickListener {
                requestSessionPermissions()
                startPartySearch(foundBox, searchLabel, nameInput)
            }
        })
        btnRow.addView(bigButton("Type IP + code", Theme.CARD2).apply {
            textSize = 15f; setTextColor(Theme.TEXT)
            layoutParams = LinearLayout.LayoutParams(0, dp(54), 1f).apply { leftMargin = dp(6) }
            setOnClickListener { showManualJoinDialog(prefill, nameInput) }
        })
        party.addView(btnRow)

        // ----- Player page -----
        val (playerScroll, playerCol) = pageScroll()
        headerRow(playerCol, "Player", "Host controls play for everyone")
        val songBox = card()
        fileView = label("Waiting for the Host's song…", Theme.TEXT, 16f)
        songBox.addView(fileView)
        playerCol.addView(songBox)
        val controls = card()
        playerControls(controls, hostControls = false)
        playerCol.addView(controls)
        timingBalanceCard(playerCol)

        buildShell(
            listOf(homeScroll, partyScroll, playerScroll, lyricsPage(composer = false, engine = null)),
            PageNav.PARTY,
            "Not joined yet — scan the QR or tap a party"
        )
        fabButton?.setOnClickListener { selectPage(PageNav.HOME) }
        startPartySearch(foundBox, searchLabel, nameInput)
        if (prefill != null) {
            startJoinFlow(prefill, nameInput.text.toString())
        }
    }

    private fun showManualJoinDialog(prefill: Protocol.JoinInfo?, nameInput: EditText) {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), dp(4))
        }
        box.addView(label("Only needed if the party does not appear on the Party page."))
        val gateway = NetUtil.gatewayIp(this)
        val ipInput = input("Host IP (e.g. 192.168.43.1)", prefill?.ip ?: gateway ?: "")
        val codeInput = input("Party code (4 digits)", prefill?.code ?: "").apply {
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
        }
        box.addView(ipInput); box.addView(codeInput)
        AlertDialog.Builder(this)
            .setTitle("Join with IP + code")
            .setView(box)
            .setPositiveButton("Join") { _, _ ->
                val ip = ipInput.text.toString().trim()
                val code = codeInput.text.toString().trim()
                if (ip.isEmpty() || code.isEmpty()) {
                    setStatus("Both Host IP and party code are needed")
                } else {
                    joinParty(ip, Protocol.TCP_PORT, code, nameInput.text.toString())
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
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
                override fun onSongLoading(meta: FileMeta) {
                    listenerSongReady = false
                    handler.post {
                        downloadBar?.visibility = View.VISIBLE
                        downloadBar?.progress = 0
                    }
                    setStatus("Loading song… please wait")
                }
                override fun onDownloadProgress(pct: Int) {
                    handler.post {
                        downloadBar?.visibility = if (pct in 1..99) View.VISIBLE else View.GONE
                        downloadBar?.progress = pct
                    }
                    if (pct < 100) setStatus("Downloading song… $pct%")
                }
                override fun onFileReady(file: File, meta: FileMeta) {
                    // File fully downloaded + verified. Now load/prime the
                    // player; only after that are we READY.
                    setStatus("Loading song…")
                    handler.post {
                        player.prepareFile(file) { ok ->
                            if (ok) {
                                listenerSongReady = true
                                currentSongName = meta.name
                                fileView?.text = "🎵 ${meta.name} (${fmtTime(meta.durationMs)})"
                                setSteps(3)
                                downloadBar?.visibility = View.GONE
                                setStatus("Ready ✓ Song fully loaded. It will play together when the Host presses Play.")
                                listenerEngine?.sendReady()
                                // Host already pressed Play while we loaded:
                                // start now at the current position, once.
                                val pending = pendingPlay
                                pendingPlay = null
                                val le = listenerEngine
                                if (pending != null && playing && le != null) {
                                    val hostNow = le.clock.hostNowMs()
                                    val posNow = Drift.expectedPosition(
                                        pending.second, pending.first, hostNow, balanceShiftMs())
                                    playStartedLocalMs = System.currentTimeMillis()
                                    lastPlayStartedLocalMs = playStartedLocalMs
                                    player.playAt(System.currentTimeMillis() + 300, posNow)
                                    setStatus("▶ Playing together")
                                }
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
                        if (!listenerSongReady || !player.prepared) {
                            // Never start before the song is fully loaded.
                            pendingPlay = hostTimeMs to positionMs
                            setStatus("Loading song… will join as soon as it is ready")
                            return@post
                        }
                        // Ignore duplicate PLAY (e.g. host late-join resend
                        // right after our own pending start).
                        val now = System.currentTimeMillis()
                        if (player.isPlaying && now - lastPlayStartedLocalMs < 3000) return@post
                        lastPlayStartedLocalMs = now
                        playStartedLocalMs = le.clock.toLocalTimeMs(hostTimeMs)
                        player.playAt(le.clock.toLocalTimeMs(hostTimeMs), TimingBalance.playerPositionFor(positionMs, balanceShiftMs()))
                        setSteps(3)
                        setStatus("▶ Playing together")
                    }
                }
                override fun onPauseAt(hostTimeMs: Long, positionMs: Long) {
                    val le = listenerEngine ?: return
                    playing = false; pendingPlay = null
                    baseHostTimeMs = hostTimeMs; basePositionMs = positionMs
                    handler.post {
                        player.pauseAt(le.clock.toLocalTimeMs(hostTimeMs) - autoLatencyMs())
                        setStatus("⏸ Paused by Host")
                    }
                }
                override fun onSeek(hostTimeMs: Long, positionMs: Long, isPlaying: Boolean) {
                    val le = listenerEngine ?: return
                    playing = isPlaying; baseHostTimeMs = hostTimeMs; basePositionMs = positionMs
                    handler.post {
                        if (isPlaying && (!listenerSongReady || !player.prepared)) {
                            pendingPlay = hostTimeMs to positionMs
                        } else if (isPlaying) {
                            playStartedLocalMs = le.clock.toLocalTimeMs(hostTimeMs)
                            lastPlayStartedLocalMs = System.currentTimeMillis()
                            player.playAt(le.clock.toLocalTimeMs(hostTimeMs), TimingBalance.playerPositionFor(positionMs, balanceShiftMs()))
                        } else player.seekTo(TimingBalance.playerPositionFor(positionMs, balanceShiftMs()))
                    }
                }
                override fun onNudge(deltaMs: Long) {
                    handler.post {
                        setManualOffset(manualOffsetMs + deltaMs)
                        setStatus("⚖ Host adjusted your timing balance by " +
                            "${if (deltaMs >= 0) "+" else ""}$deltaMs ms " +
                            "(now ${TimingBalance.manualLabel(manualOffsetMs)})")
                    }
                }
                override fun onCards(newCards: List<LyricCard>) {
                    cards = newCards; shownCardText = null
                    handler.post { refreshCardsList() }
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
        engine.balanceMsProvider = { balanceShiftMs() }
        listenerEngine = engine
        engine.connect()
    }
}
