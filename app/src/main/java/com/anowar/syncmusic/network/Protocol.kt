package com.anowar.syncmusic.network

import com.anowar.syncmusic.data.FileMeta
import com.anowar.syncmusic.data.LyricCard
import org.json.JSONArray
import org.json.JSONObject
import android.content.Context
import android.net.ConnectivityManager
import android.net.wifi.WifiManager
import java.io.File
import java.net.Inet4Address
import java.net.NetworkInterface
import java.security.MessageDigest

object Protocol {
    const val TCP_PORT = 47821
    const val UDP_PORT = 47822
    const val SERVICE_TYPE = "_syncmusic._tcp."

    fun msg(type: String): JSONObject = JSONObject().put("type", type)

    fun fileMetaJson(m: FileMeta): JSONObject = msg("FILE_META")
        .put("name", m.name).put("size", m.size).put("sha256", m.sha256).put("durationMs", m.durationMs)

    fun parseFileMeta(o: JSONObject): FileMeta =
        FileMeta(o.optString("name", "song"), o.optLong("size"), o.optString("sha256"), o.optLong("durationMs"))

    fun cardsJson(cards: List<LyricCard>): JSONObject {
        val arr = JSONArray()
        cards.forEach { arr.put(JSONObject().put("atMs", it.atMs).put("text", it.text)) }
        return msg("CARDS").put("cards", arr)
    }

    /**
     * One-scan join link, also the QR payload:
     * syncmusic://join?ip=192.168.43.1&port=47821&code=1234&name=..&ssid=..&pass=..
     * ssid/pass let the Listener join the Host hotspot automatically.
     */
    fun joinLink(ip: String, port: Int, code: String,
                 hostName: String = "", ssid: String = "", pass: String = ""): String {
        fun enc(v: String) = java.net.URLEncoder.encode(v, "UTF-8")
        val sb = StringBuilder("syncmusic://join?ip=$ip&port=$port&code=$code")
        if (hostName.isNotBlank()) sb.append("&name=").append(enc(hostName))
        if (ssid.isNotBlank()) sb.append("&ssid=").append(enc(ssid))
        if (pass.isNotBlank()) sb.append("&pass=").append(enc(pass))
        return sb.toString()
    }

    data class JoinInfo(val ip: String, val port: Int, val code: String,
                        val hostName: String = "", val ssid: String = "", val pass: String = "")

    fun parseJoinLink(text: String): JoinInfo? {
        val t = text.trim()
        if (!t.startsWith("syncmusic://join")) return null
        fun dec(v: String) = try { java.net.URLDecoder.decode(v, "UTF-8") } catch (e: Exception) { v }
        val params = t.substringAfter('?', "").split('&')
            .mapNotNull { it.split('=', limit = 2).takeIf { p -> p.size == 2 }?.let { p -> p[0] to dec(p[1]) } }
            .toMap()
        val ip = params["ip"]?.takeIf { it.isNotBlank() } ?: return null
        val code = params["code"]?.takeIf { it.isNotBlank() } ?: return null
        return JoinInfo(ip, params["port"]?.toIntOrNull() ?: TCP_PORT, code,
            params["name"] ?: "", params["ssid"] ?: "", params["pass"] ?: "")
    }

    fun parseCards(o: JSONObject): List<LyricCard> {
        val arr = o.optJSONArray("cards") ?: return emptyList()
        return (0 until arr.length()).map {
            val c = arr.getJSONObject(it)
            LyricCard(c.optLong("atMs"), c.optString("text"))
        }.sortedBy { it.atMs }
    }
}

object NetUtil {
    private fun isPrivateLan(ip: String): Boolean {
        val p = ip.split(".").mapNotNull { it.toIntOrNull() }
        if (p.size != 4) return false
        return p[0] == 192 && p[1] == 168 || p[0] == 10 || p[0] == 172 && p[1] in 16..31
    }

    /**
     * Local IPv4 addresses a Listener can actually reach: private LAN only
     * (mobile-data / CGNAT addresses are useless and only confuse people),
     * hotspot/Wi-Fi interfaces first, gateway-style .1 addresses first.
     */
    fun localIps(): List<String> {
        val scored = mutableListOf<Pair<Int, String>>()
        try {
            val ifaces = NetworkInterface.getNetworkInterfaces()
            while (ifaces.hasMoreElements()) {
                val ni = ifaces.nextElement()
                if (!ni.isUp || ni.isLoopback) continue
                val name = ni.name.lowercase()
                if (name.startsWith("rmnet") || name.startsWith("ccmni") || name.startsWith("tun") ||
                    name.startsWith("dummy") || name.startsWith("p2p")) continue
                var score = when {
                    name.startsWith("ap") || name.contains("swlan") || name.startsWith("wlan1") -> 0 // hotspot AP
                    name.startsWith("wlan") -> 1 // Wi-Fi station
                    name.startsWith("eth") -> 2
                    else -> 3
                }
                val addrs = ni.inetAddresses
                while (addrs.hasMoreElements()) {
                    val a = addrs.nextElement()
                    if (a is Inet4Address && !a.isLoopbackAddress) {
                        val ip = a.hostAddress ?: continue
                        if (!isPrivateLan(ip)) continue
                        scored.add((score * 10 + if (ip.endsWith(".1")) 0 else 1) to ip)
                    }
                }
            }
        } catch (e: Exception) { }
        return scored.sortedBy { it.first }.map { it.second }.distinct()
    }

    /**
     * The Wi-Fi gateway IP. When the Listener is connected to the Host's
     * hotspot, the gateway IS the Host phone — prefill it so joining is one tap.
     */
    fun gatewayIp(context: Context): String? {
        try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val network = cm.activeNetwork
            val lp = if (network != null) cm.getLinkProperties(network) else null
            lp?.routes?.firstOrNull { it.isDefaultRoute && it.gateway is Inet4Address }
                ?.gateway?.hostAddress?.let { if (isPrivateLan(it)) return it }
        } catch (e: Exception) { }
        try {
            @Suppress("DEPRECATION")
            val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            @Suppress("DEPRECATION")
            val gw = wifi.dhcpInfo?.gateway ?: 0
            if (gw != 0) {
                val ip = "${gw and 0xff}.${gw shr 8 and 0xff}.${gw shr 16 and 0xff}.${gw shr 24 and 0xff}"
                if (isPrivateLan(ip)) return ip
            }
        } catch (e: Exception) { }
        return null
    }

    fun sha256(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }
}
