package com.anowar.syncmusic.network

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.BluetoothLeAdvertiser
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.ParcelUuid
import java.util.UUID

/**
 * Runtime permissions the caller must request before using [BleHelper].
 *
 * The matching manifest entries still have to be declared by the app, e.g.:
 * ```
 * <uses-feature android:name="android.hardware.bluetooth_le" android:required="false" />
 * <uses-permission android:name="android.permission.BLUETOOTH" android:maxSdkVersion="30" />
 * <uses-permission android:name="android.permission.BLUETOOTH_ADMIN" android:maxSdkVersion="30" />
 * <uses-permission android:name="android.permission.ACCESS_FINE_LOCATION" android:maxSdkVersion="30" />
 * <uses-permission android:name="android.permission.BLUETOOTH_SCAN"
 *     android:usesPermissionFlags="neverForLocation" />
 * <uses-permission android:name="android.permission.BLUETOOTH_ADVERTISE" />
 * <uses-permission android:name="android.permission.BLUETOOTH_CONNECT" />
 * ```
 * (`neverForLocation` is only honest because SyncMusic never derives a
 * location from a scan; it only reads the party payload described below.)
 */
object BlePermissions {
    /** Runtime permissions to request on the current SDK level. */
    fun required(): Array<String> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            // Android 12+ (API 31+): dedicated Bluetooth runtime permissions.
            arrayOf(
                Manifest.permission.BLUETOOTH_SCAN,
                Manifest.permission.BLUETOOTH_ADVERTISE,
                Manifest.permission.BLUETOOTH_CONNECT
            )
        } else {
            // API 26-30: BLE scan results were gated behind location permission
            // (and, on many phones, the system Location toggle being on).
            arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
        }
}

/**
 * Best-effort Bluetooth LE *discovery* for SyncMusic. No music ever goes over
 * Bluetooth: the host only advertises where its Wi-Fi/hotspot party can be
 * reached, and the listener hands that address to the normal Wi-Fi join flow.
 *
 * Wire format
 * -----------
 * Service UUID: [SERVICE_UUID] (`a7c9e2b4-3f6d-4a8e-b1c2-5d6e7f8091a2`),
 * a custom 128-bit UUID invented for SyncMusic.
 *
 * A legacy advertisement is only 31 bytes, and a 128-bit service UUID alone
 * takes 18 of them, so the payload cannot also live in the primary packet.
 * Instead:
 *  - primary advertisement: flags + the 128-bit service UUID (nothing else,
 *    no device name, no TX power);
 *  - scan response: manufacturer-specific data under company id `0xFFFF`
 *    (the Bluetooth SIG id reserved for testing/internal use; the magic byte
 *    below is what actually identifies SyncMusic) carrying the payload.
 * The host advertises non-connectable but scannable, so an active scanner
 * receives both packets merged into one `ScanRecord`. If that first attempt
 * fails asynchronously (data too large / internal error / unsupported), we
 * retry once with a manufacturer-data-only primary advertisement (no service
 * UUID) — the scanner's second filter matches that form too.
 *
 * Payload (8 + codeLength bytes, max 16):
 * ```
 * byte 0      magic/version: 0x51 (high nibble 0x5 = SyncMusic, low = v1)
 * byte 1      code length in bytes, 0..8
 * bytes 2..5  host IPv4 address, one octet per byte
 * bytes 6..7  host TCP port, big-endian
 * bytes 8..   party code, printable ASCII, codeLength bytes
 * ```
 *
 * Everything is defensive: missing permissions, Bluetooth off, no BLE
 * hardware, or a phone that cannot advertise all yield `false`/no-op rather
 * than a crash. Callbacks arrive on binder threads; [BleParty] delivery is
 * not posted to the main thread, so the caller must hop threads itself if it
 * touches UI. The same party is reported repeatedly while scanning — dedupe
 * by ip+code in the caller.
 */
class BleHelper(context: Context) {

    /** One nearby party as decoded from a BLE advertisement. */
    data class BleParty(val ip: String, val port: Int, val code: String, val rssi: Int)

    private val appContext: Context = context.applicationContext
    private val lock = Any()

    // Host state (guarded by lock).
    private var advertiser: BluetoothLeAdvertiser? = null
    private var advertiseCallback: AdvertiseCallback? = null
    private var advertiseAttempt = ATTEMPT_NONE
    private var pendingPayload: ByteArray? = null

    // Listener state (guarded by lock).
    private var scanner: BluetoothLeScanner? = null
    private var scanCallback: ScanCallback? = null
    private var scanFiltered = false
    private var onFound: ((BleParty) -> Unit)? = null

    /** True when the device has BLE hardware and a Bluetooth adapter exists. */
    fun isSupported(): Boolean {
        return try {
            appContext.packageManager.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH_LE) &&
                adapter() != null
        } catch (e: Exception) {
            false
        }
    }

    /** True when Bluetooth is currently switched on. */
    fun isBluetoothOn(): Boolean {
        return try {
            adapter()?.isEnabled == true
        } catch (e: SecurityException) {
            false
        } catch (e: Exception) {
            false
        }
    }

    /**
     * Host side: start advertising [ip]:[port] plus the party [code]
     * (printable ASCII, at most 8 characters; empty is allowed).
     *
     * Returns false — without throwing — if BLE is unsupported, Bluetooth is
     * off, the phone cannot advertise, permission is missing, or the
     * ip/port/code cannot be encoded. A true return means advertising was
     * *requested*; a later asynchronous failure triggers one internal retry
     * in the manufacturer-only form and is otherwise silent, so treat BLE as
     * a hint and keep the manual/NSD join paths available.
     */
    fun startAdvertising(ip: String, port: Int, code: String): Boolean {
        val payload = encodePayload(ip, port, code) ?: return false
        synchronized(lock) {
            stopAdvertisingLocked()
            val adapter = adapter() ?: return false
            if (!isSupported() || !isBluetoothOn()) return false
            val adv = try {
                adapter.bluetoothLeAdvertiser
            } catch (e: Exception) {
                null
            } ?: return false // e.g. multiple advertisement not supported
            advertiser = adv
            pendingPayload = payload
            return startAdvertisingAttemptLocked(ATTEMPT_UUID_PLUS_SCAN_RESPONSE)
        }
    }

    /** Stop host advertising. Safe to call when not advertising. */
    fun stopAdvertising() {
        synchronized(lock) { stopAdvertisingLocked() }
    }

    /**
     * Listener side: scan for nearby SyncMusic parties. [onFound] may be
     * called repeatedly (roughly once per advertisement) on a binder thread.
     * Returns false — without throwing — if BLE is unsupported, Bluetooth is
     * off, or permission is missing. Replaces any scan already running.
     *
     * Note Android throttles scan starts (about 5 per 30 s per app); do not
     * toggle scanning rapidly or results silently stop arriving.
     */
    fun startScanning(onFound: (BleParty) -> Unit): Boolean {
        synchronized(lock) {
            stopScanningLocked()
            val adapter = adapter() ?: return false
            if (!isSupported() || !isBluetoothOn()) return false
            val sc = try {
                adapter.bluetoothLeScanner
            } catch (e: Exception) {
                null
            } ?: return false
            scanner = sc
            this.onFound = onFound
            return startScanAttemptLocked(filtered = true)
        }
    }

    /** Stop scanning. Safe to call when not scanning. */
    fun stopScanning() {
        synchronized(lock) { stopScanningLocked() }
    }

    /** Stop advertising and scanning and drop callbacks. */
    fun shutdown() {
        synchronized(lock) {
            stopAdvertisingLocked()
            stopScanningLocked()
        }
    }

    // ------------------------------------------------------------------ host

    /** Caller must hold [lock]. */
    private fun startAdvertisingAttemptLocked(attempt: Int): Boolean {
        val adv = advertiser ?: return false
        val payload = pendingPayload ?: return false
        val settings = AdvertiseSettings.Builder()
            .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY)
            .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_HIGH) // max range/speed for discovery
            .setConnectable(false) // scannable, not connectable: discovery only
            .setTimeout(0) // advertise until stopped
            .build()
        val callback = object : AdvertiseCallback() {
            override fun onStartSuccess(settingsInEffect: AdvertiseSettings?) {}

            override fun onStartFailure(errorCode: Int) {
                synchronized(lock) {
                    if (advertiseCallback !== this) return // stale / stopped
                    val canFallback = advertiseAttempt == ATTEMPT_UUID_PLUS_SCAN_RESPONSE &&
                        (errorCode == ADVERTISE_FAILED_DATA_TOO_LARGE ||
                            errorCode == ADVERTISE_FAILED_INTERNAL_ERROR ||
                            errorCode == ADVERTISE_FAILED_FEATURE_UNSUPPORTED)
                    if (canFallback) {
                        // Same payload, manufacturer data only in the primary
                        // packet; the scanner filter matches this form too.
                        if (startAdvertisingAttemptLocked(ATTEMPT_MANUFACTURER_ONLY)) return
                    }
                    advertiseCallback = null
                    advertiseAttempt = ATTEMPT_NONE
                    pendingPayload = null
                }
            }
        }
        // Publish before starting so an immediate failure callback is not
        // mistaken for a stale one.
        advertiseCallback = callback
        advertiseAttempt = attempt
        return try {
            when (attempt) {
                ATTEMPT_UUID_PLUS_SCAN_RESPONSE -> {
                    val primary = AdvertiseData.Builder()
                        .setIncludeDeviceName(false)
                        .setIncludeTxPowerLevel(false)
                        .addServiceUuid(ParcelUuid(SERVICE_UUID))
                        .build()
                    val scanResponse = AdvertiseData.Builder()
                        .setIncludeDeviceName(false)
                        .setIncludeTxPowerLevel(false)
                        .addManufacturerData(COMPANY_ID, payload)
                        .build()
                    adv.startAdvertising(settings, primary, scanResponse, callback)
                }
                else -> {
                    val primary = AdvertiseData.Builder()
                        .setIncludeDeviceName(false)
                        .setIncludeTxPowerLevel(false)
                        .addManufacturerData(COMPANY_ID, payload)
                        .build()
                    adv.startAdvertising(settings, primary, callback)
                }
            }
            true
        } catch (e: SecurityException) {
            if (advertiseCallback === callback) {
                advertiseCallback = null
                advertiseAttempt = ATTEMPT_NONE
            }
            false // BLUETOOTH_ADVERTISE not granted
        } catch (e: Exception) {
            if (advertiseCallback === callback) {
                advertiseCallback = null
                advertiseAttempt = ATTEMPT_NONE
            }
            false
        }
    }

    /** Caller must hold [lock]. */
    private fun stopAdvertisingLocked() {
        val callback = advertiseCallback
        advertiseCallback = null
        advertiseAttempt = ATTEMPT_NONE
        pendingPayload = null
        if (callback != null) {
            try {
                advertiser?.stopAdvertising(callback)
            } catch (e: Exception) {
                // Missing permission / adapter gone: nothing left to stop.
            }
        }
        advertiser = null
    }

    // -------------------------------------------------------------- listener

    /** Caller must hold [lock]. */
    private fun startScanAttemptLocked(filtered: Boolean): Boolean {
        val sc = scanner ?: return false
        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .setCallbackType(ScanSettings.CALLBACK_TYPE_ALL_MATCHES)
            .setMatchMode(ScanSettings.MATCH_MODE_AGGRESSIVE)
            .setNumOfMatches(ScanSettings.MATCH_NUM_MAX_ADVERTISEMENT)
            .setReportDelay(0)
            .setLegacy(false) // listen on all PHYs incl. 2M where supported
            .build()
        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult?) {
                handleScanResult(result)
            }

            override fun onBatchScanResults(results: MutableList<ScanResult>?) {
                results?.forEach { handleScanResult(it) }
            }

            override fun onScanFailed(errorCode: Int) {
                synchronized(lock) {
                    if (scanCallback !== this) return // stale / stopped
                    // Some stacks reject hardware filters; retry once without.
                    // (Not on SCAN_FAILED_SCANNING_TOO_FREQUENTLY: restarting
                    // immediately would only make the throttling worse.)
                    val canFallback = scanFiltered &&
                        (errorCode == SCAN_FAILED_FEATURE_UNSUPPORTED ||
                            errorCode == SCAN_FAILED_INTERNAL_ERROR)
                    if (canFallback && startScanAttemptLocked(filtered = false)) return
                    scanCallback = null
                    onFound = null
                }
            }
        }
        // Publish before starting so an immediate failure callback is not
        // mistaken for a stale one.
        scanCallback = callback
        scanFiltered = filtered
        return try {
            if (filtered) {
                // Filters are OR-ed: the first matches the normal form
                // (service UUID in the primary packet), the second matches
                // the manufacturer-only fallback form via the magic byte.
                val filters = listOf(
                    ScanFilter.Builder()
                        .setServiceUuid(ParcelUuid(SERVICE_UUID))
                        .build(),
                    ScanFilter.Builder()
                        .setManufacturerData(
                            COMPANY_ID,
                            byteArrayOf(MAGIC_VERSION),
                            byteArrayOf(0xFF.toByte())
                        )
                        .build()
                )
                sc.startScan(filters, settings, callback)
            } else {
                sc.startScan(null, settings, callback)
            }
            true
        } catch (e: SecurityException) {
            if (scanCallback === callback) scanCallback = null
            false // BLUETOOTH_SCAN (31+) / ACCESS_FINE_LOCATION (<31) missing
        } catch (e: Exception) {
            if (scanCallback === callback) scanCallback = null
            false
        }
    }

    private fun handleScanResult(result: ScanResult?) {
        if (result == null) return
        val party = try {
            parseParty(result)
        } catch (e: Exception) {
            null
        } ?: return
        val callback = synchronized(lock) { onFound } ?: return
        try {
            callback(party)
        } catch (e: Exception) {
            // A throwing caller callback must not kill the scanner.
        }
    }

    /** Caller must hold [lock]. */
    private fun stopScanningLocked() {
        val callback = scanCallback
        scanCallback = null
        onFound = null
        if (callback != null) {
            try {
                scanner?.stopScan(callback)
            } catch (e: Exception) {
                // Missing permission / adapter gone: nothing left to stop.
            }
        }
        scanner = null
    }

    // ------------------------------------------------------------ encode/parse

    private fun encodePayload(ip: String, port: Int, code: String): ByteArray? {
        if (port !in 1..65535) return null
        if (code.length > MAX_CODE_LENGTH) return null
        if (code.any { it.code < 0x20 || it.code > 0x7E }) return null
        val octets = parseIpv4(ip) ?: return null
        val payload = ByteArray(HEADER_SIZE + code.length)
        payload[0] = MAGIC_VERSION
        payload[1] = code.length.toByte()
        for (i in 0..3) payload[2 + i] = octets[i].toByte()
        payload[6] = (port ushr 8).toByte() // big-endian
        payload[7] = port.toByte()
        for (i in code.indices) payload[HEADER_SIZE + i] = code[i].code.toByte()
        return payload
    }

    /** Strict dotted-quad parse: four decimal octets, each 0..255. */
    private fun parseIpv4(ip: String): IntArray? {
        val parts = ip.trim().split('.')
        if (parts.size != 4) return null
        val octets = IntArray(4)
        for (i in 0..3) {
            val part = parts[i]
            if (part.isEmpty() || part.length > 3 || part.any { !it.isDigit() }) return null
            val value = part.toIntOrNull() ?: return null
            if (value !in 0..255) return null
            octets[i] = value
        }
        if (octets.all { it == 0 } || octets.all { it == 255 }) return null
        return octets
    }

    private fun parseParty(result: ScanResult): BleParty? {
        val record = result.scanRecord ?: return null
        // In the normal form the payload arrives in the scan response and is
        // merged into the record; an early result without it simply fails to
        // parse here and the next advertisement (~100 ms later) succeeds.
        val payload = record.getManufacturerSpecificData(COMPANY_ID) ?: return null
        if (payload.size < HEADER_SIZE) return null
        if (payload[0] != MAGIC_VERSION) return null
        val codeLength = payload[1].toInt() and 0xFF
        if (codeLength > MAX_CODE_LENGTH) return null
        if (payload.size != HEADER_SIZE + codeLength) return null
        val octets = IntArray(4) { payload[2 + it].toInt() and 0xFF }
        if (octets.all { it == 0 } || octets.all { it == 255 }) return null
        val port = ((payload[6].toInt() and 0xFF) shl 8) or (payload[7].toInt() and 0xFF)
        if (port !in 1..65535) return null
        val codeChars = CharArray(codeLength)
        for (i in 0 until codeLength) {
            val c = payload[HEADER_SIZE + i].toInt() and 0xFF
            if (c < 0x20 || c > 0x7E) return null
            codeChars[i] = c.toChar()
        }
        return BleParty(
            ip = octets.joinToString("."),
            port = port,
            code = String(codeChars),
            rssi = result.rssi
        )
    }

    private fun adapter(): BluetoothAdapter? {
        return try {
            val manager =
                appContext.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
            manager?.adapter
        } catch (e: Exception) {
            null
        }
    }

    companion object {
        /** Custom 128-bit service UUID identifying a SyncMusic party. */
        val SERVICE_UUID: UUID = UUID.fromString("a7c9e2b4-3f6d-4a8e-b1c2-5d6e7f8091a2")

        /** Bluetooth SIG company id reserved for testing/internal use. */
        private const val COMPANY_ID = 0xFFFF

        /** Payload byte 0: high nibble 0x5 = SyncMusic magic, low nibble = version 1. */
        private const val MAGIC_VERSION: Byte = 0x51

        private const val HEADER_SIZE = 8
        private const val MAX_CODE_LENGTH = 8

        private const val ATTEMPT_NONE = 0
        private const val ATTEMPT_UUID_PLUS_SCAN_RESPONSE = 1
        private const val ATTEMPT_MANUFACTURER_ONLY = 2
    }
}
