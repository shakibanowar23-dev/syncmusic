package com.anowar.syncmusic.network

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * mDNS/NSD advertise (host) and discover (listener).
 * The party code travels in a TXT record so a Listener can join with one tap
 * (anyone already on the same hotspot/Wi-Fi could read it off the Host screen
 * anyway; the hotspot password is the real gate). Manual IP/code and the QR
 * link remain as fallbacks because some hotspots block multicast.
 */
class NsdHelper(context: Context) {
    private val nsd = context.getSystemService(Context.NSD_SERVICE) as NsdManager
    private val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
    private var multicastLock: WifiManager.MulticastLock? = null
    private var registrationListener: NsdManager.RegistrationListener? = null
    private var discoveryListener: NsdManager.DiscoveryListener? = null
    // Android resolves only one service at a time before API 34; queue them.
    private val resolveQueue = Executors.newSingleThreadExecutor()

    data class FoundParty(val name: String, val ip: String, val port: Int, val code: String)

    private fun acquireLock() {
        try {
            if (multicastLock == null) {
                multicastLock = wifi.createMulticastLock("syncmusic").apply { setReferenceCounted(true) }
            }
            if (multicastLock?.isHeld != true) multicastLock?.acquire()
        } catch (e: Exception) { }
    }

    private fun releaseLock() {
        try { if (multicastLock?.isHeld == true) multicastLock?.release() } catch (e: Exception) {}
    }

    fun register(partyName: String, port: Int, code: String) {
        acquireLock()
        val info = NsdServiceInfo().apply {
            serviceName = partyName
            serviceType = Protocol.SERVICE_TYPE
            setPort(port)
            setAttribute("code", code)
            setAttribute("app", "syncmusic")
        }
        registrationListener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(s: NsdServiceInfo) {}
            override fun onRegistrationFailed(s: NsdServiceInfo, e: Int) {}
            override fun onServiceUnregistered(s: NsdServiceInfo) {}
            override fun onUnregistrationFailed(s: NsdServiceInfo, e: Int) {}
        }
        try { nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, registrationListener) } catch (e: Exception) {}
    }

    fun discover(onFound: (FoundParty) -> Unit) {
        acquireLock()
        stopDiscovery()
        discoveryListener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(t: String) {}
            override fun onDiscoveryStopped(t: String) {}
            override fun onStartDiscoveryFailed(t: String, e: Int) {}
            override fun onStopDiscoveryFailed(t: String, e: Int) {}
            override fun onServiceLost(s: NsdServiceInfo) {}
            override fun onServiceFound(s: NsdServiceInfo) {
                if (!s.serviceType.contains("syncmusic")) return
                resolveQueue.execute {
                    val latch = CountDownLatch(1)
                    try {
                        @Suppress("DEPRECATION")
                        nsd.resolveService(s, object : NsdManager.ResolveListener {
                            override fun onResolveFailed(si: NsdServiceInfo, e: Int) { latch.countDown() }
                            override fun onServiceResolved(si: NsdServiceInfo) {
                                try {
                                    val ip = if (Build.VERSION.SDK_INT >= 34)
                                        si.hostAddresses.firstOrNull { it is java.net.Inet4Address }?.hostAddress
                                    else @Suppress("DEPRECATION") si.host?.hostAddress
                                    val code = si.attributes["code"]?.let { String(it, Charsets.UTF_8) } ?: ""
                                    if (ip != null) onFound(FoundParty(si.serviceName, ip, si.port, code))
                                } catch (e: Exception) { }
                                latch.countDown()
                            }
                        })
                        latch.await(4, TimeUnit.SECONDS)
                    } catch (e: Exception) { }
                }
            }
        }
        try { nsd.discoverServices(Protocol.SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, discoveryListener) } catch (e: Exception) {}
    }

    fun stopDiscovery() {
        try { discoveryListener?.let { nsd.stopServiceDiscovery(it) } } catch (e: Exception) {}
        discoveryListener = null
    }

    fun shutdown() {
        stopDiscovery()
        try { registrationListener?.let { nsd.unregisterService(it) } } catch (e: Exception) {}
        registrationListener = null
        resolveQueue.shutdownNow()
        releaseLock()
    }
}
