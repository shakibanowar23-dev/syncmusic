package com.anowar.syncmusic.data

data class FileMeta(val name: String, val size: Long, val sha256: String, val durationMs: Long)

data class LyricCard(val atMs: Long, val text: String)

enum class SlotStatus { EMPTY, CONNECTED, DOWNLOADING, READY, PLAYING, DISCONNECTED }

data class SlotState(
    val slot: Int,
    var name: String = "",
    var status: SlotStatus = SlotStatus.EMPTY,
    var downloadPct: Int = 0
) {
    fun label(): String = when (status) {
        SlotStatus.EMPTY -> "$slot\nEmpty"
        SlotStatus.CONNECTED -> "$slot\n$name\nConnected"
        SlotStatus.DOWNLOADING -> "$slot\n$name\nDownloading $downloadPct%"
        SlotStatus.READY -> "$slot\n$name\nReady ✓"
        SlotStatus.PLAYING -> "$slot\n$name\nPlaying ▶"
        SlotStatus.DISCONNECTED -> "$slot\n$name\nDisconnected"
    }
}
