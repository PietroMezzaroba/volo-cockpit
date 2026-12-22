package com.pietro.cockpit.sensors

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.os.Build
import android.telephony.CellIdentityGsm
import android.telephony.CellIdentityLte
import android.telephony.CellIdentityNr
import android.telephony.CellIdentityWcdma
import android.telephony.CellInfo
import android.telephony.CellInfoGsm
import android.telephony.CellInfoLte
import android.telephony.CellInfoNr
import android.telephony.CellInfoWcdma
import android.telephony.CellSignalStrengthGsm
import android.telephony.CellSignalStrengthLte
import android.telephony.CellSignalStrengthNr
import android.telephony.CellSignalStrengthWcdma
import android.telephony.TelephonyCallback
import android.telephony.TelephonyDisplayInfo
import android.telephony.TelephonyManager
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import uniffi.cockpit_core.CellSnapshot
import uniffi.cockpit_core.CellTech
import uniffi.cockpit_core.ImsiAssessment
import uniffi.cockpit_core.ImsiDetectorEngine
import uniffi.cockpit_core.SecurityEvent
import uniffi.cockpit_core.bearingDeg
import uniffi.cockpit_core.formatCellCsvHeader
import uniffi.cockpit_core.formatCellCsvRow
import uniffi.cockpit_core.haversineMeters
import uniffi.cockpit_core.lookupLteEarfcn
import uniffi.cockpit_core.lookupNrArfcn
import uniffi.cockpit_core.timingAdvanceDistance
import java.io.BufferedWriter
import java.io.File
import java.io.FileWriter
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executor
import kotlin.coroutines.resume
import kotlin.math.abs

data class SignalPoint(
    val timestampMs: Long,
    val rsrpDbm: Int,
    val sinrDb: Int?,
)

data class TrailPoint(
    val lat: Double,
    val lon: Double,
    val rsrpDbm: Int?,
    val timestampMs: Long,
)

data class TowerFix(
    val key: String,
    val radio: String,
    val mcc: Int,
    val mnc: Int,
    val lac: Int,
    val cid: Long,
    val lat: Double,
    val lon: Double,
    val accuracyM: Int,
    val updatedAtMs: Long,
    val isSisterSector: Boolean = false,
)

data class CellularUiState(
    val serving: CellSnapshot? = null,
    val secondaryNr: CellSnapshot? = null,
    val neighbors: List<CellSnapshot> = emptyList(),
    val displayTech: CellTech = CellTech.UNKNOWN,
    val operatorName: String = "",
    val isRoaming: Boolean = false,
    val assessment: ImsiAssessment? = null,
    val history: List<SignalPoint> = emptyList(),
    val trail: List<TrailPoint> = emptyList(),
    val towers: List<TowerFix> = emptyList(),
    val servingTower: TowerFix? = null,
    val towerDistanceM: Int? = null,
    val towerBearingDeg: Double? = null,
    val userLat: Double? = null,
    val userLon: Double? = null,
    val userSpeedKmh: Float? = null,
    val recording: Boolean = false,
    val recordedRows: Int = 0,
    val lastLogFile: File? = null,
    val lastExportedPath: String? = null,
    val events: List<SecurityEvent> = emptyList(),
    val hasLocationPermission: Boolean = false,
    val hasPhonePermission: Boolean = false,
    val lastUpdateMs: Long = 0L,
)

/**
 * Bridge Android TelephonyManager / LocationManager <-> Rust ImsiDetectorEngine + BeaconDB + CSV logger.
 */
class CellularSensorBridge(context: Context) {

    private val appContext = context.applicationContext
    private val telephony = appContext.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
    private val locationManager = appContext.getSystemService(Context.LOCATION_SERVICE) as? LocationManager

    private val imsiEngine = ImsiDetectorEngine()
    private val engineLock = Any()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var pollJob: Job? = null

    private val _state = MutableStateFlow(CellularUiState())
    val state: StateFlow<CellularUiState> = _state.asStateFlow()

    @Volatile
    private var overrideNetworkType: Int = 0

    private var telephonyCallback: Any? = null

    // Rolling buffers
    private val historyBuf = ArrayDeque<SignalPoint>(MAX_HISTORY)
    private val trailBuf = ArrayDeque<TrailPoint>(MAX_TRAIL)
    private val eventsBuf = ArrayDeque<SecurityEvent>(MAX_EVENTS)

    // Previous GPS fix for speed fallback
    private var prevLocLat: Double? = null
    private var prevLocLon: Double? = null
    private var prevLocTimeMs: Long = 0L

    // BeaconDB TowerLocator cache & cooldowns
    private val towerCacheFile = File(appContext.filesDir, "cellular_towers_cache.json")
    private val towerCache = ConcurrentHashMap<String, TowerFix>()
    private val missCooldown = ConcurrentHashMap<String, Long>()
    private val inFlightQueries = ConcurrentHashMap.newKeySet<String>()
    @Volatile
    private var cacheLoaded = false

    // CSV Recorder
    private val csvLock = Any()
    private val recordings = Recordings(appContext, "rete")
    private var csvWriter: BufferedWriter? = null
    private var activeLogFile: File? = null
    private var lastExportedLabel: String? = null
    @Volatile
    private var isRecording = false
    @Volatile
    private var recordedRowCount = 0

    private val mainExecutor = Executor { runnable ->
        scope.launch(Dispatchers.Default) { runnable.run() }
    }

    fun start() {
        if (pollJob?.isActive == true) return

        if (!cacheLoaded) {
            scope.launch(Dispatchers.IO) {
                loadTowerCache()
                cacheLoaded = true
                _state.value = _state.value.copy(
                    towers = towerCache.values.sortedByDescending { it.updatedAtMs }
                )
            }
        }

        registerDisplayInfoCallback()

        pollJob = scope.launch {
            while (isActive) {
                try {
                    pollOnce()
                } catch (_: Throwable) {
                    // Never crash the polling loop on OEM telephony quirks
                }
                delay(POLL_INTERVAL_MS)
            }
        }
    }

    fun stop() {
        pollJob?.cancel()
        pollJob = null
        unregisterDisplayInfoCallback()
    }

    fun close() {
        stop()
        stopRecordingInternal()
        scope.cancel()
        synchronized(engineLock) {
            try {
                imsiEngine.close()
            } catch (_: Throwable) {
            }
        }
    }

    fun toggleRecording() {
        synchronized(csvLock) {
            if (isRecording) {
                stopRecordingInternal()
            } else {
                startRecordingInternal()
            }
        }
        _state.value = _state.value.copy(
            recording = isRecording,
            recordedRows = recordedRowCount,
            lastLogFile = activeLogFile ?: _state.value.lastLogFile,
            lastExportedPath = lastExportedLabel ?: _state.value.lastExportedPath,
        )
    }

    fun shareLastLog(context: Context) {
        val file = synchronized(csvLock) {
            try {
                csvWriter?.flush()
            } catch (_: Throwable) {
            }
            activeLogFile ?: _state.value.lastLogFile
        } ?: return
        if (!file.exists()) return

        try {
            val uri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                file,
            )
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "text/csv"
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_SUBJECT, "Log rete cellulare — ${file.name}")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                if (context !is android.app.Activity) {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            }
            context.startActivity(Intent.createChooser(intent, "Condividi log CSV"))
        } catch (_: Throwable) {
        }
    }

    fun clearTrail() {
        synchronized(trailBuf) {
            trailBuf.clear()
        }
        _state.value = _state.value.copy(trail = emptyList())
    }

    fun resetDetector() {
        synchronized(engineLock) {
            try {
                imsiEngine.reset()
            } catch (_: Throwable) {
            }
        }
        synchronized(eventsBuf) {
            eventsBuf.clear()
        }
        _state.value = _state.value.copy(
            assessment = null,
            events = emptyList(),
        )
    }

    private fun startRecordingInternal() {
        try {
            val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
            val file = recordings.file("rete-$stamp.csv")
            val writer = BufferedWriter(FileWriter(file, false))
            writer.write(formatCellCsvHeader())
            writer.newLine()
            writer.flush()
            csvWriter = writer
            activeLogFile = file
            lastExportedLabel = "In registrazione: ${file.name}"
            recordedRowCount = 0
            isRecording = true
        } catch (_: Throwable) {
            isRecording = false
            csvWriter = null
        }
    }

    private fun stopRecordingInternal() {
        try {
            csvWriter?.flush()
            csvWriter?.close()
        } catch (_: Throwable) {
        }
        csvWriter = null
        isRecording = false
        val finished = activeLogFile
        if (finished != null && finished.exists()) {
            lastExportedLabel = recordings.export(finished)
                ?: "App/files/rete/${finished.name}"
        }
    }

    private fun hasPermission(permission: String): Boolean =
        ContextCompat.checkSelfPermission(appContext, permission) == PackageManager.PERMISSION_GRANTED

    private fun registerDisplayInfoCallback() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        val tm = telephony ?: return
        if (!hasPermission(Manifest.permission.READ_PHONE_STATE)) return
        if (telephonyCallback != null) return

        try {
            val cb = object : TelephonyCallback(), TelephonyCallback.DisplayInfoListener {
                override fun onDisplayInfoChanged(telephonyDisplayInfo: TelephonyDisplayInfo) {
                    overrideNetworkType = telephonyDisplayInfo.overrideNetworkType
                }
            }
            tm.registerTelephonyCallback(mainExecutor, cb)
            telephonyCallback = cb
        } catch (_: Throwable) {
        }
    }

    private fun unregisterDisplayInfoCallback() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        val tm = telephony ?: return
        val cb = telephonyCallback as? TelephonyCallback ?: return
        try {
            tm.unregisterTelephonyCallback(cb)
        } catch (_: Throwable) {
        }
        telephonyCallback = null
    }

    private suspend fun pollOnce() {
        val nowMs = System.currentTimeMillis()
        val hasFineLoc = hasPermission(Manifest.permission.ACCESS_FINE_LOCATION)
        val hasCoarseLoc = hasPermission(Manifest.permission.ACCESS_COARSE_LOCATION)
        val hasPhone = hasPermission(Manifest.permission.READ_PHONE_STATE)

        // 1. Read last known location
        val loc = if (hasFineLoc || hasCoarseLoc) getBestLastLocation() else null
        val userLat = loc?.latitude
        val userLon = loc?.longitude
        val userSpeedKmh = computeSpeedKmh(loc, nowMs)

        // 2. Operator & roaming info
        val tm = telephony
        val operatorName = try {
            tm?.networkOperatorName?.takeIf { it.isNotBlank() }
                ?: tm?.simOperatorName?.takeIf { it.isNotBlank() }
                ?: ""
        } catch (_: Throwable) {
            ""
        }
        val isRoaming = try {
            tm?.isNetworkRoaming ?: false
        } catch (_: Throwable) {
            false
        }

        // 3. Poll allCellInfo (requires ACCESS_FINE_LOCATION)
        val rawCells = if (hasFineLoc && tm != null) {
            fetchAllCellInfo(tm)
        } else {
            emptyList()
        }

        // 4. Map to Rust CellSnapshot
        val mapped = rawCells.mapNotNull { mapCellInfo(it, operatorName) }
        val registeredCells = mapped.filter { it.registered }
        val unregisteredCells = mapped.filter { !it.registered }

        val serving: CellSnapshot? = when {
            registeredCells.isEmpty() -> null
            registeredCells.size == 1 -> registeredCells.first()
            else -> {
                // In EN-DC (5G NSA), Android may report both LTE and NR as registered;
                // keep LTE as anchor serving and NR as secondaryNr, unless only NR is registered.
                registeredCells.firstOrNull { it.tech == CellTech.LTE || it.tech == CellTech.LTE_CA }
                    ?: registeredCells.firstOrNull { it.tech == CellTech.NR_SA || it.tech == CellTech.NR_NSA }
                    ?: registeredCells.first()
            }
        }

        val secondaryNr: CellSnapshot? = if (serving != null && (serving.tech == CellTech.LTE || serving.tech == CellTech.LTE_CA)) {
            val nrReg = registeredCells.firstOrNull { it !== serving && (it.tech == CellTech.NR_SA || it.tech == CellTech.NR_NSA) }
            val nrOther = unregisteredCells
                .filter { it.tech == CellTech.NR_SA || it.tech == CellTech.NR_NSA }
                .maxByOrNull { it.rsrpDbm ?: Int.MIN_VALUE }
            (nrReg ?: nrOther)?.copy(tech = CellTech.NR_NSA)
        } else {
            null
        }

        val neighbors = mapped
            .filter { it !== serving && it !== secondaryNr }
            .sortedByDescending { it.rsrpDbm ?: Int.MIN_VALUE }

        val displayTech = resolveDisplayTech(serving, secondaryNr)
        val effectiveServing = serving?.let {
            if (secondaryNr != null || displayTech == CellTech.NR_NSA) {
                it.copy(isEndcAvailable = true)
            } else {
                it
            }
        }

        // 5. BeaconDB Tower lookup
        val servingTower = effectiveServing?.let { resolveOrQueryTower(it) }
        val towerDistanceM: Int?
        val towerBearingDeg: Double?
        if (userLat != null && userLon != null && servingTower != null) {
            towerDistanceM = haversineMeters(userLat, userLon, servingTower.lat, servingTower.lon).toInt()
            towerBearingDeg = bearingDeg(userLat, userLon, servingTower.lat, servingTower.lon)
        } else {
            towerDistanceM = null
            towerBearingDeg = null
        }

        // 6. Rust IMSI-catcher detector evaluation
        val assessment: ImsiAssessment? = synchronized(engineLock) {
            try {
                imsiEngine.evaluate(
                    nowMs = nowMs,
                    serving = effectiveServing,
                    displayTech = displayTech,
                    neighborCount = neighbors.size.toUInt(),
                    userSpeedKmh = userSpeedKmh,
                    towerDistanceM = towerDistanceM,
                    isRoaming = isRoaming,
                )
            } catch (_: Throwable) {
                null
            }
        }

        // 7. Update rolling events (newest first, max 80)
        val eventsSnapshot = synchronized(eventsBuf) {
            if (assessment != null && assessment.newEvents.isNotEmpty()) {
                for (ev in assessment.newEvents) {
                    eventsBuf.addFirst(ev)
                    while (eventsBuf.size > MAX_EVENTS) {
                        eventsBuf.removeLast()
                    }
                }
            }
            eventsBuf.toList()
        }

        // 8. Update RSRP/SINR history (max 180)
        val historySnapshot = synchronized(historyBuf) {
            val rsrp = effectiveServing?.rsrpDbm
            if (rsrp != null) {
                historyBuf.addLast(SignalPoint(nowMs, rsrp, effectiveServing.sinrDb))
                while (historyBuf.size > MAX_HISTORY) {
                    historyBuf.removeFirst()
                }
            }
            historyBuf.toList()
        }

        // 9. Update GPS trail (max 1200)
        val trailSnapshot = synchronized(trailBuf) {
            if (userLat != null && userLon != null) {
                val last = trailBuf.lastOrNull()
                val shouldAdd = if (last == null) {
                    true
                } else {
                    val movedM = haversineMeters(last.lat, last.lon, userLat, userLon)
                    val rsrpChanged = last.rsrpDbm != effectiveServing?.rsrpDbm &&
                        abs((last.rsrpDbm ?: 0) - (effectiveServing?.rsrpDbm ?: 0)) >= 4
                    movedM >= 3.0 || (rsrpChanged && nowMs - last.timestampMs >= 4000L)
                }
                if (shouldAdd) {
                    trailBuf.addLast(TrailPoint(userLat, userLon, effectiveServing?.rsrpDbm, nowMs))
                    while (trailBuf.size > MAX_TRAIL) {
                        trailBuf.removeFirst()
                    }
                }
            }
            trailBuf.toList()
        }

        // 10. CSV recording
        if (isRecording && effectiveServing != null && assessment != null) {
            synchronized(csvLock) {
                val writer = csvWriter
                if (isRecording && writer != null) {
                    try {
                        val row = formatCellCsvRow(
                            timestampMs = nowMs,
                            lat = userLat,
                            lon = userLon,
                            speedKmh = userSpeedKmh,
                            cell = effectiveServing,
                            neighborCount = neighbors.size.toUInt(),
                            imsiScore = assessment.score,
                            imsiLevel = assessment.level,
                        )
                        writer.write(row)
                        writer.newLine()
                        recordedRowCount++
                        if (recordedRowCount % 5 == 0) {
                            writer.flush()
                        }
                    } catch (_: Throwable) {
                    }
                }
            }
        }

        // 11. Emit state
        _state.value = CellularUiState(
            serving = effectiveServing,
            secondaryNr = secondaryNr,
            neighbors = neighbors,
            displayTech = displayTech,
            operatorName = operatorName.ifBlank { effectiveServing?.operatorName.orEmpty() },
            isRoaming = isRoaming,
            assessment = assessment,
            history = historySnapshot,
            trail = trailSnapshot,
            towers = towerCache.values.sortedByDescending { it.updatedAtMs },
            servingTower = servingTower,
            towerDistanceM = towerDistanceM,
            towerBearingDeg = towerBearingDeg,
            userLat = userLat,
            userLon = userLon,
            userSpeedKmh = userSpeedKmh,
            recording = isRecording,
            recordedRows = recordedRowCount,
            lastLogFile = activeLogFile ?: _state.value.lastLogFile,
            lastExportedPath = lastExportedLabel ?: _state.value.lastExportedPath,
            events = eventsSnapshot,
            hasLocationPermission = hasFineLoc,
            hasPhonePermission = hasPhone,
            lastUpdateMs = nowMs,
        )
    }

    @SuppressLint("MissingPermission")
    private suspend fun fetchAllCellInfo(tm: TelephonyManager): List<CellInfo> {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val fresh = withTimeoutOrNull(1500L) {
                suspendCancellableCoroutine<List<CellInfo>?> { cont ->
                    try {
                        tm.requestCellInfoUpdate(
                            mainExecutor,
                            object : TelephonyManager.CellInfoCallback() {
                                override fun onCellInfo(cellInfo: MutableList<CellInfo>) {
                                    if (cont.isActive) cont.resume(cellInfo)
                                }

                                override fun onError(errorCode: Int, detail: Throwable?) {
                                    if (cont.isActive) cont.resume(null)
                                }
                            },
                        )
                    } catch (_: Throwable) {
                        if (cont.isActive) cont.resume(null)
                    }
                }
            }
            if (!fresh.isNullOrEmpty()) return fresh
        }

        return try {
            tm.allCellInfo ?: emptyList()
        } catch (_: Throwable) {
            emptyList()
        }
    }

    @SuppressLint("MissingPermission")
    private fun getBestLastLocation(): Location? {
        val lm = locationManager ?: return null
        val providers = buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                add(LocationManager.FUSED_PROVIDER)
            }
            add(LocationManager.GPS_PROVIDER)
            add(LocationManager.NETWORK_PROVIDER)
        }
        var best: Location? = null
        for (p in providers) {
            val loc = try {
                lm.getLastKnownLocation(p)
            } catch (_: Throwable) {
                null
            } ?: continue
            if (best == null || loc.time > best.time) {
                best = loc
            }
        }
        return best
    }

    private fun computeSpeedKmh(loc: Location?, nowMs: Long): Float? {
        if (loc == null) return null
        if (loc.hasSpeed() && loc.speed >= 0f) {
            prevLocLat = loc.latitude
            prevLocLon = loc.longitude
            prevLocTimeMs = loc.time.takeIf { it > 0L } ?: nowMs
            return loc.speed * 3.6f
        }
        val pLat = prevLocLat
        val pLon = prevLocLon
        val pTime = prevLocTimeMs
        val curTime = loc.time.takeIf { it > 0L } ?: nowMs
        prevLocLat = loc.latitude
        prevLocLon = loc.longitude
        prevLocTimeMs = curTime
        if (pLat != null && pLon != null && curTime > pTime) {
            val dtSec = (curTime - pTime) / 1000.0
            if (dtSec in 1.0..60.0) {
                val distM = haversineMeters(pLat, pLon, loc.latitude, loc.longitude)
                return ((distM / dtSec) * 3.6).toFloat()
            }
        }
        return null
    }

    private fun resolveDisplayTech(serving: CellSnapshot?, secondaryNr: CellSnapshot?): CellTech {
        if (serving == null) return CellTech.UNKNOWN
        if (serving.tech == CellTech.NR_SA) return CellTech.NR_SA
        if (secondaryNr != null) return CellTech.NR_NSA

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            when (overrideNetworkType) {
                TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_NR_NSA,
                TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_NR_ADVANCED -> {
                    if (serving.tech == CellTech.LTE || serving.tech == CellTech.LTE_CA) {
                        return CellTech.NR_NSA
                    }
                }
                TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_LTE_CA,
                TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_LTE_ADVANCED_PRO -> {
                    if (serving.tech == CellTech.LTE) {
                        return CellTech.LTE_CA
                    }
                }
            }
        }
        return serving.tech
    }

    @Suppress("DEPRECATION")
    private fun mapCellInfo(info: CellInfo, fallbackOperator: String): CellSnapshot? {
        return when {
            info is CellInfoLte -> {
                val id: CellIdentityLte = info.cellIdentity
                val ss: CellSignalStrengthLte = info.cellSignalStrength
                val mcc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) id.mccString else id.mcc.validInt()?.toString()
                val mnc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) id.mncString else id.mnc.validInt()?.toString()
                val ci = id.ci.validInt()?.toLong()
                val nodeId = ci?.let { it shr 8 }
                val sectorId = ci?.let { (it and 0xFFL).toInt() }
                val pci = id.pci.validInt()
                val tac = id.tac.validInt()
                val earfcn = id.earfcn.validInt()
                val bwKhz = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) id.bandwidth.validInt() else null
                val bandInfo = earfcn?.let { lookupLteEarfcn(it) }
                val rsrp = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) ss.rsrp.validSignal() else ss.dbm.validSignal()
                val rsrq = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) ss.rsrq.validSignedInt()?.takeIf { it in -40..0 } else null
                val sinr = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) ss.rssnr.validSignedInt()?.takeIf { it in -30..40 } else null
                val cqi = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) ss.cqi.validInt()?.takeIf { it in 0..15 } else null
                val ta = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) ss.timingAdvance.validInt()?.takeIf { it in 0..1282 } else null
                val taDist = ta?.let { timingAdvanceDistance(CellTech.LTE, it) }
                val op = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    id.operatorAlphaShort?.toString()?.takeIf { it.isNotBlank() }
                        ?: id.operatorAlphaLong?.toString()?.takeIf { it.isNotBlank() }
                        ?: fallbackOperator
                } else {
                    fallbackOperator
                }

                CellSnapshot(
                    key = "LTE:${mcc ?: "?"}-${mnc ?: "?"}:${tac ?: -1}:${ci ?: -1}:${pci ?: -1}",
                    tech = CellTech.LTE,
                    registered = info.isRegistered,
                    operatorName = op,
                    mcc = mcc,
                    mnc = mnc,
                    cellId = ci,
                    nodeId = nodeId,
                    sectorId = sectorId,
                    pci = pci,
                    tac = tac,
                    arfcn = earfcn,
                    bandwidthKhz = bwKhz,
                    rsrpDbm = rsrp,
                    rsrqDb = rsrq,
                    sinrDb = sinr,
                    cqi = cqi,
                    timingAdvance = ta,
                    taDistanceM = taDist?.distanceM,
                    taUncertaintyM = taDist?.uncertaintyM,
                    band = bandInfo?.band,
                    freqMhz = bandInfo?.freqMhz,
                    level = ss.level,
                    isEndcAvailable = false,
                )
            }

            Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && info is CellInfoNr -> {
                val id = info.cellIdentity as? CellIdentityNr ?: return null
                val ss = info.cellSignalStrength as? CellSignalStrengthNr ?: return null
                val mcc = id.mccString
                val mnc = id.mncString
                val nci = id.nci.validLong()
                val nodeId = nci?.let { it shr 14 }
                val sectorId = nci?.let { (it and 0x3FFFL).toInt() }
                val pci = id.pci.validInt()
                val tac = id.tac.validInt()
                val nrarfcn = id.nrarfcn.validInt()
                val reportedBand = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    id.bands.firstOrNull()?.let { "n$it" }
                } else {
                    null
                }
                val bandInfo = nrarfcn?.let { lookupNrArfcn(it, reportedBand) }
                val rsrp = ss.ssRsrp.validSignal() ?: ss.csiRsrp.validSignal()
                val rsrq = ss.ssRsrq.validSignedInt()?.takeIf { it in -43..20 }
                    ?: ss.csiRsrq.validSignedInt()?.takeIf { it in -43..20 }
                val sinr = ss.ssSinr.validSignedInt()?.takeIf { it in -23..40 }
                    ?: ss.csiSinr.validSignedInt()?.takeIf { it in -23..40 }
                val ta = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    ss.timingAdvanceMicros.validInt()?.takeIf { it >= 0 }
                } else {
                    null
                }
                val tech = if (info.isRegistered) CellTech.NR_SA else CellTech.NR_NSA
                val taDist = ta?.let { timingAdvanceDistance(tech, it) }
                val op = id.operatorAlphaShort?.toString()?.takeIf { it.isNotBlank() }
                    ?: id.operatorAlphaLong?.toString()?.takeIf { it.isNotBlank() }
                    ?: fallbackOperator

                CellSnapshot(
                    key = "NR:${mcc ?: "?"}-${mnc ?: "?"}:${tac ?: -1}:${nci ?: -1}:${pci ?: -1}",
                    tech = tech,
                    registered = info.isRegistered,
                    operatorName = op,
                    mcc = mcc,
                    mnc = mnc,
                    cellId = nci,
                    nodeId = nodeId,
                    sectorId = sectorId,
                    pci = pci,
                    tac = tac,
                    arfcn = nrarfcn,
                    bandwidthKhz = null,
                    rsrpDbm = rsrp,
                    rsrqDb = rsrq,
                    sinrDb = sinr,
                    cqi = null,
                    timingAdvance = ta,
                    taDistanceM = taDist?.distanceM,
                    taUncertaintyM = taDist?.uncertaintyM,
                    band = bandInfo?.band ?: reportedBand,
                    freqMhz = bandInfo?.freqMhz,
                    level = ss.level,
                    isEndcAvailable = true,
                )
            }

            info is CellInfoWcdma -> {
                val id: CellIdentityWcdma = info.cellIdentity
                val ss: CellSignalStrengthWcdma = info.cellSignalStrength
                val mcc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) id.mccString else id.mcc.validInt()?.toString()
                val mnc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) id.mncString else id.mnc.validInt()?.toString()
                val cid = id.cid.validInt()?.toLong()
                val nodeId = cid?.let { it shr 16 }
                val sectorId = cid?.let { (it and 0xFFFFL).toInt() }
                val psc = id.psc.validInt()
                val lac = id.lac.validInt()
                val uarfcn = id.uarfcn.validInt()
                val op = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    id.operatorAlphaShort?.toString()?.takeIf { it.isNotBlank() } ?: fallbackOperator
                } else {
                    fallbackOperator
                }

                CellSnapshot(
                    key = "WCDMA:${mcc ?: "?"}-${mnc ?: "?"}:${lac ?: -1}:${cid ?: -1}:${psc ?: -1}",
                    tech = CellTech.WCDMA,
                    registered = info.isRegistered,
                    operatorName = op,
                    mcc = mcc,
                    mnc = mnc,
                    cellId = cid,
                    nodeId = nodeId,
                    sectorId = sectorId,
                    pci = psc,
                    tac = lac,
                    arfcn = uarfcn,
                    bandwidthKhz = 5000,
                    rsrpDbm = ss.dbm.validSignal(),
                    rsrqDb = null,
                    sinrDb = null,
                    cqi = null,
                    timingAdvance = null,
                    taDistanceM = null,
                    taUncertaintyM = null,
                    band = null,
                    freqMhz = null,
                    level = ss.level,
                    isEndcAvailable = false,
                )
            }

            info is CellInfoGsm -> {
                val id: CellIdentityGsm = info.cellIdentity
                val ss: CellSignalStrengthGsm = info.cellSignalStrength
                val mcc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) id.mccString else id.mcc.validInt()?.toString()
                val mnc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) id.mncString else id.mnc.validInt()?.toString()
                val cid = id.cid.validInt()?.toLong()
                val lac = id.lac.validInt()
                val bsic = id.bsic.validInt()
                val arfcn = id.arfcn.validInt()
                val ta = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) ss.timingAdvance.validInt()?.takeIf { it in 0..63 } else null
                val taDist = ta?.let { timingAdvanceDistance(CellTech.GSM, it) }
                val op = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    id.operatorAlphaShort?.toString()?.takeIf { it.isNotBlank() } ?: fallbackOperator
                } else {
                    fallbackOperator
                }

                CellSnapshot(
                    key = "GSM:${mcc ?: "?"}-${mnc ?: "?"}:${lac ?: -1}:${cid ?: -1}",
                    tech = CellTech.GSM,
                    registered = info.isRegistered,
                    operatorName = op,
                    mcc = mcc,
                    mnc = mnc,
                    cellId = cid,
                    nodeId = null,
                    sectorId = null,
                    pci = bsic,
                    tac = lac,
                    arfcn = arfcn,
                    bandwidthKhz = 200,
                    rsrpDbm = ss.dbm.validSignal(),
                    rsrqDb = null,
                    sinrDb = null,
                    cqi = null,
                    timingAdvance = ta,
                    taDistanceM = taDist?.distanceM,
                    taUncertaintyM = taDist?.uncertaintyM,
                    band = null,
                    freqMhz = null,
                    level = ss.level,
                    isEndcAvailable = false,
                )
            }

            else -> null
        }
    }

    // -------------------------------------------------------------------------
    // Built-in BeaconDB TowerLocator (POST https://api.beacondb.net/v1/geolocate)
    // -------------------------------------------------------------------------

    private fun resolveOrQueryTower(cell: CellSnapshot): TowerFix? {
        val mcc = cell.mcc?.toIntOrNull() ?: return null
        val mnc = cell.mnc?.toIntOrNull() ?: return null
        val lac = cell.tac ?: return null
        val cid = cell.cellId ?: return null
        if (cid <= 0L || lac < 0) return null

        val radio = when (cell.tech) {
            CellTech.NR_SA, CellTech.NR_NSA -> "nr"
            CellTech.LTE, CellTech.LTE_CA -> "lte"
            CellTech.WCDMA -> "wcdma"
            CellTech.GSM -> "gsm"
            CellTech.UNKNOWN -> return null
        }
        val key = "$radio:$mcc:$mnc:$lac:$cid"

        // 1. Exact cache hit
        towerCache[key]?.let { return it }

        // 2. LTE sister-sector local cache hit (same eNB)
        if (radio == "lte") {
            val enb = cid shr 8
            val sister = towerCache.values.firstOrNull {
                it.radio == "lte" && it.mcc == mcc && it.mnc == mnc && (it.cid shr 8) == enb
            }
            if (sister != null) {
                return sister.copy(key = key, cid = cid, isSisterSector = true)
            }
        }

        // 3. Check miss cooldown (10 min) & in-flight deduplication
        val now = System.currentTimeMillis()
        val lastMiss = missCooldown[key]
        if (lastMiss != null && now - lastMiss < MISS_COOLDOWN_MS) {
            return null
        }
        if (!inFlightQueries.add(key)) {
            return null
        }

        scope.launch(Dispatchers.IO) {
            try {
                var fix = queryBeaconDb(radio, mcc, mnc, lac, cid, key, isSister = false)
                if (fix == null && radio == "lte") {
                    // Sister-sector fallback on same eNB
                    val base = cid and 0xFFFFFF00L
                    val currentSec = (cid and 0xFFL).toInt()
                    val candidates = listOf(0, 1, 2, 11, 12, 13, 21, 22, 23, 31, 32, 33)
                        .filter { it != currentSec }
                        .take(3)
                    for (sec in candidates) {
                        val altCid = base or sec.toLong()
                        val altFix = queryBeaconDb(radio, mcc, mnc, lac, altCid, key, isSister = true)
                        if (altFix != null) {
                            fix = altFix
                            break
                        }
                    }
                }

                if (fix != null) {
                    towerCache[key] = fix
                    trimAndPersistTowerCache()
                    _state.value = _state.value.copy(
                        towers = towerCache.values.sortedByDescending { it.updatedAtMs },
                    )
                } else {
                    missCooldown[key] = System.currentTimeMillis()
                }
            } finally {
                inFlightQueries.remove(key)
            }
        }
        return null
    }

    private fun queryBeaconDb(
        radio: String,
        mcc: Int,
        mnc: Int,
        lac: Int,
        cid: Long,
        cacheKey: String,
        isSister: Boolean,
    ): TowerFix? {
        var conn: HttpURLConnection? = null
        return try {
            val payload = JSONObject().apply {
                // Otherwise an unknown antenna is answered with the town of the internet connection
                put("considerIp", false)
                put(
                    "cellTowers",
                    JSONArray().put(
                        JSONObject().apply {
                            put("radioType", radio)
                            put("mobileCountryCode", mcc)
                            put("mobileNetworkCode", mnc)
                            put("locationAreaCode", lac)
                            put("cellId", cid)
                        },
                    ),
                )
            }
            conn = (URL(BEACONDB_URL).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = BEACONDB_TIMEOUT_MS
                readTimeout = BEACONDB_TIMEOUT_MS
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                setRequestProperty("Accept", "application/json")
                setRequestProperty("User-Agent", "VoloCockpit/2.0 (Android)")
            }
            conn.outputStream.use { os ->
                os.write(payload.toString().toByteArray(Charsets.UTF_8))
            }
            if (conn.responseCode !in 200..299) return null
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            val json = JSONObject(body)
            val locObj = json.optJSONObject("location") ?: return null
            val lat = locObj.optDouble("lat", Double.NaN)
            val lon = locObj.optDouble("lng", Double.NaN)
            if (lat.isNaN() || lon.isNaN()) return null
            val acc = json.optDouble("accuracy", 500.0).toInt().coerceAtLeast(10)
            if (acc >= IP_ACCURACY_M || json.optString("fallback") == "ipf") return null

            TowerFix(
                key = cacheKey,
                radio = radio,
                mcc = mcc,
                mnc = mnc,
                lac = lac,
                cid = cid,
                lat = lat,
                lon = lon,
                accuracyM = acc,
                updatedAtMs = System.currentTimeMillis(),
                isSisterSector = isSister,
            )
        } catch (_: Throwable) {
            null
        } finally {
            try {
                conn?.disconnect()
            } catch (_: Throwable) {
            }
        }
    }

    private fun loadTowerCache() {
        if (!towerCacheFile.exists()) return
        try {
            val arr = JSONArray(towerCacheFile.readText())
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val key = o.optString("key", "")
                if (key.isBlank()) continue
                // Saved by older versions: not an antenna, but the town of the internet connection
                if (o.optInt("accuracyM", 500) >= IP_ACCURACY_M) continue
                towerCache[key] = TowerFix(
                    key = key,
                    radio = o.optString("radio", "lte"),
                    mcc = o.optInt("mcc", 0),
                    mnc = o.optInt("mnc", 0),
                    lac = o.optInt("lac", 0),
                    cid = o.optLong("cid", 0L),
                    lat = o.optDouble("lat", 0.0),
                    lon = o.optDouble("lon", 0.0),
                    accuracyM = o.optInt("accuracyM", 500),
                    updatedAtMs = o.optLong("updatedAtMs", 0L),
                    isSisterSector = o.optBoolean("isSisterSector", false),
                )
            }
        } catch (_: Throwable) {
        }
    }

    private fun trimAndPersistTowerCache() {
        try {
            val sorted = towerCache.values.sortedByDescending { it.updatedAtMs }
            if (sorted.size > MAX_CACHED_TOWERS) {
                sorted.drop(MAX_CACHED_TOWERS).forEach { towerCache.remove(it.key) }
            }
            val arr = JSONArray()
            towerCache.values
                .sortedByDescending { it.updatedAtMs }
                .take(MAX_CACHED_TOWERS)
                .forEach { t ->
                    arr.put(
                        JSONObject().apply {
                            put("key", t.key)
                            put("radio", t.radio)
                            put("mcc", t.mcc)
                            put("mnc", t.mnc)
                            put("lac", t.lac)
                            put("cid", t.cid)
                            put("lat", t.lat)
                            put("lon", t.lon)
                            put("accuracyM", t.accuracyM)
                            put("updatedAtMs", t.updatedAtMs)
                            put("isSisterSector", t.isSisterSector)
                        },
                    )
                }
            towerCacheFile.writeText(arr.toString())
        } catch (_: Throwable) {
        }
    }

    private fun Int.validInt(): Int? =
        if (this == Int.MAX_VALUE || this == Int.MIN_VALUE || this < 0) null else this

    private fun Int.validSignedInt(): Int? =
        if (this == Int.MAX_VALUE || this == Int.MIN_VALUE) null else this

    private fun Long.validLong(): Long? =
        if (this == Long.MAX_VALUE || this < 0L) null else this

    private fun Int.validSignal(): Int? =
        if (this == Int.MAX_VALUE || this == Int.MIN_VALUE || this !in -155..-25) null else this

    companion object {
        private const val POLL_INTERVAL_MS = 2000L
        private const val MAX_HISTORY = 180
        private const val MAX_TRAIL = 1200
        private const val MAX_EVENTS = 80
        private const val MAX_CACHED_TOWERS = 250
        private const val MISS_COOLDOWN_MS = 10 * 60 * 1000L
        private const val BEACONDB_TIMEOUT_MS = 6000

        /** BeaconDB gives this accuracy to a position taken from the internet address. */
        private const val IP_ACCURACY_M = 25_000
        private const val BEACONDB_URL = "https://api.beacondb.net/v1/geolocate"
    }
}
