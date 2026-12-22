package com.pietro.cockpit.sensors

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.GnssStatus
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.location.altitude.AltitudeConverter
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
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
import uniffi.cockpit_core.Cn0DropEngine
import uniffi.cockpit_core.Cn0DropState
import uniffi.cockpit_core.DeadReckoningEstimate
import uniffi.cockpit_core.FlightGeoEngine
import uniffi.cockpit_core.FlightPhaseEngine
import uniffi.cockpit_core.FlightPhaseSnapshot
import uniffi.cockpit_core.FlightSpoofEngine
import uniffi.cockpit_core.OverflightInfo
import uniffi.cockpit_core.SatSample
import uniffi.cockpit_core.SkyAnalysis
import uniffi.cockpit_core.SpoofAssessment
import uniffi.cockpit_core.analyzeSky
import uniffi.cockpit_core.cabinDeltaPsi
import uniffi.cockpit_core.compassSector
import uniffi.cockpit_core.computeDeadReckoning
import uniffi.cockpit_core.pressureAltFt
import java.io.BufferedWriter
import java.io.Closeable
import java.io.File
import java.io.FileWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.abs

private const val MAX_HISTORY_POINTS = 120
private const val BARO_IIR_ALPHA = 0.1f
private const val DR_STALE_THRESHOLD_MS = 2_000L
private const val METERS_TO_FEET = 3.280839895013123
private const val FEET_TO_METERS = 0.3048
private const val KMH_TO_KT = 0.5399568f

data class FlightTrackPoint(
    val lat: Double,
    val lon: Double,
    val altM: Double?,
    val speedKmh: Float?,
    val utcMs: Long,
)

/** One point of the altitude profile; coarser than [FlightTrackPoint] so that a whole flight fits. */
data class AltitudePoint(val utcMs: Long, val altM: Double)

private const val PROFILE_STEP_MS = 10_000L
/** 12 hours */
private const val MAX_PROFILE_POINTS = 4_320
private const val MAX_TRACK_POINTS = 1_500
private const val GEOID_STEP_M = 20_000f

data class FlightUiState(
    val hasLocationPermission: Boolean = false,
    val hasBarometer: Boolean = false,
    val isRunning: Boolean = false,
    // GNSS & Fix / DR
    val hasLiveFix: Boolean = false,
    val fixAgeMs: Long? = null,
    val deadReckoning: DeadReckoningEstimate? = null,
    val lat: Double? = null,
    val lon: Double? = null,
    val altM: Double? = null,
    val speedKmh: Float? = null,
    val speedKt: Float? = null,
    val headingDeg: Float? = null,
    val headingCompass: String? = null,
    val hAccM: Float? = null,
    val vAccM: Float? = null,
    val gnssVsFpm: Float? = null,
    val gnssTimeOffsetS: Double? = null,
    // Barometer & Cabin
    val pressureHpa: Float? = null,
    val cabinAltFt: Float? = null,
    val cabinVsFpm: Float? = null,
    val cabinDeltaPsi: Float? = null,
    // Rust engines
    val phaseSnapshot: FlightPhaseSnapshot? = null,
    val overflight: OverflightInfo? = null,
    val geoReady: Boolean = false,
    val geoStatsSummary: String = "Caricamento DB geografico…",
    val satellites: List<SatSample> = emptyList(),
    val sky: SkyAnalysis? = null,
    val cn0Drop: Cn0DropState? = null,
    val spoof: SpoofAssessment? = null,
    // Rolling sparkline histories (up to 120 samples)
    val cabinAltHistoryFt: List<Float> = emptyList(),
    val l1Cn0History: List<Float> = emptyList(),
    val l5Cn0History: List<Float> = emptyList(),
    // CSV Recording & Track
    val track: List<FlightTrackPoint> = emptyList(),
    val profile: List<AltitudePoint> = emptyList(),
    val autoLog: Boolean = true,
    val recording: Boolean = false,
    val recordedRows: Int = 0,
    val lastLogFile: File? = null,
    val lastExportedPath: String? = null,
)

/**
 * Adattatore Android sottile per la telemetria di volo:
 * collega LocationManager, GnssStatus e Barometro ai motori Rust (UniFFI).
 */
class FlightSensorBridge(
    private val context: Context,
) : Closeable {

    private val appContext = context.applicationContext
    private val locationManager =
        appContext.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
    private val sensorManager =
        appContext.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
    private val pressureSensor: Sensor? =
        sensorManager?.getDefaultSensor(Sensor.TYPE_PRESSURE)

    private val mainHandler = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val lock = Any()

    // Rust engines (disposed in close())
    private val phaseEngine = FlightPhaseEngine()
    private val spoofEngine = FlightSpoofEngine()
    private val cn0DropEngine = Cn0DropEngine()

    // CSV flight logger & offline track
    private val csvLock = Any()
    private var csvWriter: BufferedWriter? = null
    private var activeLogFile: File? = null
    private var lastExportedLabel: String? = null
    private var isRecording = false
    private var recordedRowCount = 0
    private var lastCsvRowUtcMs = 0L
    @Volatile
    private var autoLogEnabled = true
    private var wasAirborneForAutoLog = false
    private val trackPoints = ArrayDeque<FlightTrackPoint>()
    private val recordings = Recordings(appContext, "volo")

    /** Replaced, never modified: the UI can hold on to it. */
    @Volatile
    private var profile: List<AltitudePoint> = emptyList()
    private val isoUtcFmt = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply {
        timeZone = TimeZone.getTimeZone("UTC")
    }
    @Volatile
    private var geoEngine: FlightGeoEngine? = null
    @Volatile
    private var geoStatsSummary: String = "Caricamento DB geografico…"
    @Volatile
    private var geoReady: Boolean = false
    @Volatile
    private var closed: Boolean = false

    private var running: Boolean = false
    private var locationRegistered: Boolean = false
    private var baroRegistered: Boolean = false
    private var tickerJob: Job? = null

    // Latest raw sensor readings (guarded by lock)
    private var lastFixElapsedMs: Long? = null
    private var lastLat: Double? = null
    private var lastLon: Double? = null
    private var lastAltM: Double? = null
    private var lastSpeedMs: Float? = null
    private var lastBearingDeg: Float? = null
    private var lastHAccM: Float? = null
    private var lastVAccM: Float? = null
    private var lastGnssTimeOffsetS: Double? = null

    private var filteredPressureHpa: Float? = null
    private var latestSatellites: List<SatSample> = emptyList()
    private var latestSky: SkyAnalysis? = null
    private var latestCn0Drop: Cn0DropState? = null
    private var latestOverflight: OverflightInfo? = null
    private var lastGeoLookupLat: Double? = null
    private var lastGeoLookupLon: Double? = null
    private var lastGeoLookupMs: Long = 0L

    // Rolling buffers for VS calculation & sparklines (guarded by lock)
    private val gnssAltSamples = ArrayDeque<Pair<Long, Double>>()
    private val cabinAltSamples = ArrayDeque<Pair<Long, Double>>()
    private val cabinAltHistory = ArrayDeque<Float>()
    private val l1Cn0History = ArrayDeque<Float>()
    private val l5Cn0History = ArrayDeque<Float>()

    private val _state = MutableStateFlow(
        FlightUiState(
            hasLocationPermission = hasFineLocationPermission(),
            hasBarometer = pressureSensor != null,
        )
    )
    val state: StateFlow<FlightUiState> = _state.asStateFlow()

    init {
        recoverRecordings()
        loadGeoDatabaseAsync()
    }

    /** A flight cut short by the end of the process is not lost: it goes to Download now. */
    private fun recoverRecordings() {
        val files = recordings.leftovers()
        if (files.isEmpty()) return
        scope.launch(Dispatchers.IO) {
            val label = recordings.recover(files)
            synchronized(csvLock) {
                if (activeLogFile == null) {
                    activeLogFile = files.first()
                    lastExportedLabel = label
                }
            }
        }
    }

    private fun loadGeoDatabaseAsync() {
        scope.launch(Dispatchers.IO) {
            try {
                val text = appContext.assets.open("flight_geo.txt").bufferedReader().use { it.readText() }
                val engine = FlightGeoEngine.fromText(text)
                val summary = engine.statsSummary()
                var shouldClose = false
                synchronized(lock) {
                    if (closed) {
                        shouldClose = true
                    } else {
                        geoEngine = engine
                        geoStatsSummary = summary
                        geoReady = true
                    }
                }
                if (shouldClose) {
                    engine.close()
                } else {
                    tickAndPublish(recordSparkline = false)
                }
            } catch (e: Exception) {
                synchronized(lock) {
                    geoStatsSummary = "DB geografico non disponibile"
                    geoReady = false
                }
                tickAndPublish(recordSparkline = false)
            }
        }
    }

    private val locationListener = object : LocationListener {
        override fun onLocationChanged(location: Location) {
            val nowMs = SystemClock.elapsedRealtime()
            val utcMs = System.currentTimeMillis()
            val lat = location.latitude
            val lon = location.longitude
            val altM = seaLevelAltitude(location)
            val speedMs = if (location.hasSpeed()) location.speed else null
            val bearingDeg = if (location.hasBearing()) location.bearing else null
            val hAccM = if (location.hasAccuracy()) location.accuracy else null
            val vAccM = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && location.hasVerticalAccuracy()) {
                location.verticalAccuracyMeters
            } else {
                null
            }
            val timeOffsetS = if (location.time > 0L) {
                (location.time - utcMs) / 1000.0
            } else {
                null
            }

            synchronized(lock) {
                if (closed) return
                lastFixElapsedMs = nowMs
                lastLat = lat
                lastLon = lon
                lastAltM = altM
                lastSpeedMs = speedMs
                lastBearingDeg = bearingDeg
                lastHAccM = hAccM
                lastVAccM = vAccM
                lastGnssTimeOffsetS = timeOffsetS

                if (altM != null) {
                    gnssAltSamples.addLast(nowMs to altM)
                    pruneTimeWindow(gnssAltSamples, nowMs, 60_000L)
                }

                spoofEngine.onFix(
                    elapsedMs = nowMs,
                    lat = lat,
                    lon = lon,
                    altM = altM,
                    speedMs = speedMs,
                )
            }

            tickAndPublish(recordSparkline = false)
        }

        @Deprecated("Deprecated in Android API 29")
        override fun onStatusChanged(provider: String?, status: Int, extras: android.os.Bundle?) {}

        override fun onProviderEnabled(provider: String) {}
        override fun onProviderDisabled(provider: String) {}
    }

    // GNSS altitude is measured from the ellipsoid, in Italy 40-50 m below the sea
    @Volatile
    private var geoidM: Double? = null
    private var geoidLocation: Location? = null
    private var geoidPending = false

    /** Null for the first moments, while the height of the sea in this place is read. */
    private fun seaLevelAltitude(location: Location): Double? {
        if (!location.hasAltitude()) return null
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return location.altitude
        if (location.hasMslAltitude()) return location.mslAltitudeMeters
        val from = geoidLocation
        if (!geoidPending && (from == null || from.distanceTo(location) > GEOID_STEP_M)) {
            geoidPending = true
            val copy = Location(location)
            scope.launch(Dispatchers.IO) {
                try {
                    AltitudeConverter().addMslAltitudeToLocation(appContext, copy)
                    geoidM = copy.altitude - copy.mslAltitudeMeters
                } catch (_: Exception) {
                    if (geoidM == null) geoidM = 0.0
                }
                mainHandler.post {
                    geoidLocation = copy
                    geoidPending = false
                }
            }
        }
        return geoidM?.let { location.altitude - it }
    }

    private val gnssStatusCallback = object : GnssStatus.Callback() {
        override fun onSatelliteStatusChanged(status: GnssStatus) {
            val count = status.satelliteCount
            val sats = ArrayList<SatSample>(count)
            for (i in 0 until count) {
                val freqMhz = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && status.hasCarrierFrequencyHz(i)) {
                    status.getCarrierFrequencyHz(i) / 1_000_000f
                } else {
                    null
                }
                sats.add(
                    SatSample(
                        gnssType = status.getConstellationType(i).coerceAtLeast(0).toUInt(),
                        svid = status.getSvid(i).coerceAtLeast(0).toUInt(),
                        cn0Dbhz = status.getCn0DbHz(i),
                        elevDeg = status.getElevationDegrees(i),
                        azimDeg = status.getAzimuthDegrees(i),
                        used = status.usedInFix(i),
                        carrierFreqMhz = freqMhz,
                    )
                )
            }

            synchronized(lock) {
                if (closed) return
                latestSatellites = sats
                val sky = analyzeSky(sats, lastBearingDeg)
                latestSky = sky
                val topL1 = sky.cn0Top4L1
                if (topL1 != null && topL1.isFinite() && topL1 > 0f) {
                    latestCn0Drop = cn0DropEngine.push(topL1)
                }
            }

            tickAndPublish(recordSparkline = false)
        }
    }

    private val baroListener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) {
            val rawHpa = event.values.firstOrNull() ?: return
            if (!rawHpa.isFinite() || rawHpa <= 0f) return
            val nowMs = SystemClock.elapsedRealtime()

            synchronized(lock) {
                if (closed) return
                val prev = filteredPressureHpa
                val filtered = if (prev == null) rawHpa else (prev * (1f - BARO_IIR_ALPHA) + rawHpa * BARO_IIR_ALPHA)
                filteredPressureHpa = filtered
                val cabFt = pressureAltFt(filtered.toDouble())
                cabinAltSamples.addLast(nowMs to cabFt)
                pruneTimeWindow(cabinAltSamples, nowMs, 60_000L)
            }
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
    }

    @SuppressLint("MissingPermission")
    fun start() {
        synchronized(lock) {
            if (closed) return
            running = true

            if (!baroRegistered && pressureSensor != null) {
                sensorManager?.registerListener(
                    baroListener,
                    pressureSensor,
                    SensorManager.SENSOR_DELAY_NORMAL,
                )
                baroRegistered = true
            }

            val hasPerm = hasFineLocationPermission()
            if (hasPerm && !locationRegistered && locationManager != null) {
                try {
                    if (locationManager.isProviderEnabled(LocationManager.GPS_PROVIDER) ||
                        locationManager.allProviders.contains(LocationManager.GPS_PROVIDER)
                    ) {
                        locationManager.requestLocationUpdates(
                            LocationManager.GPS_PROVIDER,
                            1_000L,
                            0f,
                            locationListener,
                            Looper.getMainLooper(),
                        )
                    }
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        locationManager.registerGnssStatusCallback(
                            appContext.mainExecutor,
                            gnssStatusCallback,
                        )
                    } else {
                        @Suppress("DEPRECATION")
                        locationManager.registerGnssStatusCallback(gnssStatusCallback, mainHandler)
                    }
                    locationRegistered = true
                } catch (_: SecurityException) {
                    dropLocation(locationManager)
                } catch (_: IllegalArgumentException) {
                    dropLocation(locationManager)
                }
            }

            if (tickerJob == null || tickerJob?.isActive != true) {
                tickerJob = scope.launch {
                    while (isActive) {
                        tickAndPublish(recordSparkline = true)
                        delay(1_000L)
                    }
                }
            }
        }
        tickAndPublish(recordSparkline = false)
    }

    /** Half a registration would keep the GPS on with nobody able to turn it off. */
    private fun dropLocation(manager: LocationManager) {
        locationRegistered = false
        try {
            manager.removeUpdates(locationListener)
        } catch (_: Exception) {
        }
    }

    fun stop() {
        synchronized(lock) {
            running = false
            tickerJob?.cancel()
            tickerJob = null

            if (locationRegistered && locationManager != null) {
                try {
                    locationManager.removeUpdates(locationListener)
                } catch (_: SecurityException) {
                }
                try {
                    locationManager.unregisterGnssStatusCallback(gnssStatusCallback)
                } catch (_: Exception) {
                }
                locationRegistered = false
            }

            if (baroRegistered) {
                sensorManager?.unregisterListener(baroListener)
                baroRegistered = false
            }
        }
        tickAndPublish(recordSparkline = false)
    }

    fun resetFlight() {
        synchronized(lock) {
            if (closed) return
            phaseEngine.reset()
            spoofEngine.reset()
            cn0DropEngine.reset()
            gnssAltSamples.clear()
            cabinAltSamples.clear()
            cabinAltHistory.clear()
            l1Cn0History.clear()
            l5Cn0History.clear()
            latestCn0Drop = null
            lastGeoLookupMs = 0L
            profile = emptyList()
            // Not a landing: a recording goes on
            wasAirborneForAutoLog = false
        }
        tickAndPublish(recordSparkline = false)
    }

    override fun close() {
        stop()
        scope.cancel()
        synchronized(lock) {
            if (closed) return
            closed = true
            try {
                phaseEngine.close()
            } catch (_: Exception) {
            }
            try {
                spoofEngine.close()
            } catch (_: Exception) {
            }
            try {
                cn0DropEngine.close()
            } catch (_: Exception) {
            }
            try {
                geoEngine?.close()
            } catch (_: Exception) {
            }
            geoEngine = null
        }
    }

    private fun tickAndPublish(recordSparkline: Boolean) {
        val nowMs = SystemClock.elapsedRealtime()
        val utcMs = System.currentTimeMillis()
        val hasPerm = hasFineLocationPermission()

        var tookOff = false
        var landed = false
        val uiState = synchronized(lock) {
            if (closed) return

            val fixAgeMs = lastFixElapsedMs?.let { (nowMs - it).coerceAtLeast(0L) }
            val hasLiveFix = fixAgeMs != null && fixAgeMs < DR_STALE_THRESHOLD_MS

            val drEstimate = if (fixAgeMs != null && fixAgeMs >= DR_STALE_THRESHOLD_MS &&
                lastLat != null && lastLon != null
            ) {
                computeDeadReckoning(
                    lastLat = lastLat!!,
                    lastLon = lastLon!!,
                    lastSpeedMs = lastSpeedMs ?: 0f,
                    lastBearingDeg = lastBearingDeg,
                    lastAccM = lastHAccM,
                    fixAgeMs = fixAgeMs,
                )
            } else {
                null
            }

            val displayLat = drEstimate?.lat ?: lastLat
            val displayLon = drEstimate?.lon ?: lastLon
            val displayAltM = lastAltM
            val speedKmh = lastSpeedMs?.let { it * 3.6f }
            val speedKt = speedKmh?.let { it * KMH_TO_KT }
            val headingDeg = lastBearingDeg
            val headingCompass = headingDeg?.let { compassSector(it.toDouble()) }

            val gnssVsFpm = computeGnssVsFpm(nowMs)
            val pressureHpa = filteredPressureHpa
            val cabinAltFt = pressureHpa?.let { pressureAltFt(it.toDouble()).toFloat() }
            val cabinVsFpm = computeCabinVsFpm(nowMs)
            val deltaPsi = if (pressureHpa != null && displayAltM != null) {
                cabinDeltaPsi(pressureHpa.toDouble(), displayAltM).toFloat()
            } else {
                null
            }

            val phaseSnapshot = phaseEngine.update(
                nowMs = nowMs,
                utcMs = utcMs,
                hasFix = hasLiveFix,
                lat = displayLat,
                lon = displayLon,
                altM = displayAltM,
                speedKmh = speedKmh,
                gnssVsFpm = gnssVsFpm,
                cabinVsFpm = cabinVsFpm,
                cabinAltFt = cabinAltFt,
            )

            tookOff = phaseSnapshot.airborne && !wasAirborneForAutoLog
            landed = !phaseSnapshot.airborne && wasAirborneForAutoLog
            wasAirborneForAutoLog = phaseSnapshot.airborne

            val usedL1Cn0 = latestSatellites
                .asSequence()
                .filter { sat ->
                    sat.used && sat.cn0Dbhz > 0f &&
                        (sat.carrierFreqMhz == null || sat.carrierFreqMhz!! >= 1500f)
                }
                .map { it.cn0Dbhz }
                .toList()

            val pressureAltM = cabinAltFt?.let { it.toDouble() * FEET_TO_METERS }
            val spoofAssessment = spoofEngine.evaluate(
                nowMs = nowMs,
                hasFix = hasLiveFix,
                altM = displayAltM,
                speedKmh = speedKmh,
                gnssTimeOffsetS = lastGnssTimeOffsetS,
                usedL1Cn0 = usedL1Cn0,
                pressureAltM = pressureAltM,
                osnmaStatus = null,
                osnmaFailedSats = 0u,
            )

            val geo = geoEngine
            if (geo != null && displayLat != null && displayLon != null) {
                val movedEnough = lastGeoLookupLat == null || lastGeoLookupLon == null ||
                    abs(displayLat - lastGeoLookupLat!!) > 0.002 ||
                    abs(displayLon - lastGeoLookupLon!!) > 0.002
                if (movedEnough || (nowMs - lastGeoLookupMs) >= 5_000L) {
                    latestOverflight = geo.lookup(displayLat, displayLon)
                    lastGeoLookupLat = displayLat
                    lastGeoLookupLon = displayLon
                    lastGeoLookupMs = nowMs
                }
            }

            if (recordSparkline) {
                cabinAltFt?.takeIf { it.isFinite() }?.let { pushHistory(cabinAltHistory, it) }
                latestSky?.cn0Top4L1?.takeIf { it.isFinite() }?.let { pushHistory(l1Cn0History, it) }
                latestSky?.cn0Top4L5?.takeIf { it.isFinite() }?.let { pushHistory(l5Cn0History, it) }
            }

            FlightUiState(
                hasLocationPermission = hasPerm,
                hasBarometer = pressureSensor != null,
                isRunning = running,
                hasLiveFix = hasLiveFix,
                fixAgeMs = fixAgeMs,
                deadReckoning = drEstimate,
                lat = displayLat,
                lon = displayLon,
                altM = displayAltM,
                speedKmh = speedKmh,
                speedKt = speedKt,
                headingDeg = headingDeg,
                headingCompass = headingCompass,
                hAccM = drEstimate?.accuracyM ?: lastHAccM,
                vAccM = lastVAccM,
                gnssVsFpm = gnssVsFpm,
                gnssTimeOffsetS = lastGnssTimeOffsetS,
                pressureHpa = pressureHpa,
                cabinAltFt = cabinAltFt,
                cabinVsFpm = cabinVsFpm,
                cabinDeltaPsi = deltaPsi,
                phaseSnapshot = phaseSnapshot,
                overflight = latestOverflight,
                geoReady = geoReady,
                geoStatsSummary = geoStatsSummary,
                satellites = latestSatellites,
                sky = latestSky,
                cn0Drop = latestCn0Drop,
                spoof = spoofAssessment,
                cabinAltHistoryFt = cabinAltHistory.toList(),
                l1Cn0History = l1Cn0History.toList(),
                l5Cn0History = l5Cn0History.toList(),
                track = synchronized(trackPoints) { trackPoints.toList() },
                autoLog = autoLogEnabled,
                recording = isRecording,
                recordedRows = recordedRowCount,
                lastLogFile = activeLogFile,
                lastExportedPath = lastExportedLabel,
            )
        }

        // Offline track append (every >= 35m or >= 15s when live fix present)
        if (uiState.hasLiveFix && uiState.lat != null && uiState.lon != null) {
            synchronized(trackPoints) {
                val last = trackPoints.lastOrNull()
                val shouldAdd = if (last == null) {
                    true
                } else {
                    val dLat = (uiState.lat - last.lat) * 111_320.0
                    val dLon = (uiState.lon - last.lon) * 111_320.0 * kotlin.math.cos(Math.toRadians(uiState.lat))
                    val distM = kotlin.math.hypot(dLat, dLon)
                    distM >= 35.0 || (utcMs - last.utcMs) >= 15_000L
                }
                if (shouldAdd) {
                    trackPoints.addLast(
                        FlightTrackPoint(
                            lat = uiState.lat,
                            lon = uiState.lon,
                            altM = uiState.altM,
                            speedKmh = uiState.speedKmh,
                            utcMs = utcMs,
                        )
                    )
                    // Thin out the old points: dropping them would lose the start of the flight
                    if (trackPoints.size > MAX_TRACK_POINTS) {
                        val recent = trackPoints.size - 300
                        val kept = trackPoints.filterIndexed { i, _ -> i % 2 == 0 || i > recent }
                        trackPoints.clear()
                        trackPoints.addAll(kept)
                    }
                }
            }
        }

        val alt = uiState.altM
        if (uiState.hasLiveFix && alt != null) {
            synchronized(lock) {
                val last = profile.lastOrNull()
                if (last == null || utcMs - last.utcMs >= PROFILE_STEP_MS) {
                    profile = (profile + AltitudePoint(utcMs, alt)).takeLast(MAX_PROFILE_POINTS)
                }
            }
        }

        // Auto-log on takeoff / stop on landing
        if (autoLogEnabled && (tookOff || landed)) {
            synchronized(csvLock) {
                if (tookOff && !isRecording) startRecordingInternal()
                if (landed && isRecording) stopRecordingInternal()
            }
        }

        appendFlightCsvRow(uiState, utcMs)
        _state.value = uiState.copy(
            track = synchronized(trackPoints) { trackPoints.toList() },
            profile = profile,
            autoLog = autoLogEnabled,
            recording = isRecording,
            recordedRows = recordedRowCount,
            lastLogFile = activeLogFile ?: uiState.lastLogFile,
            lastExportedPath = lastExportedLabel ?: uiState.lastExportedPath,
        )
    }

    fun setAutoLog(enabled: Boolean) {
        autoLogEnabled = enabled
        _state.value = _state.value.copy(autoLog = enabled)
    }

    fun clearTrack() {
        synchronized(trackPoints) { trackPoints.clear() }
        _state.value = _state.value.copy(track = emptyList())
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
                putExtra(Intent.EXTRA_SUBJECT, "Log volo GNSS — ${file.name}")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                if (context !is android.app.Activity) {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            }
            context.startActivity(Intent.createChooser(intent, "Condividi log volo CSV"))
        } catch (_: Throwable) {
        }
    }

    private fun startRecordingInternal() {
        try {
            val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
            val file = recordings.file("volo-$stamp.csv")
            val writer = BufferedWriter(FileWriter(file, false))
            writer.write(
                "epoch_ms,iso_utc,phase,has_fix,lat,lon,alt_m,speed_kmh,heading_deg,gnss_vs_fpm," +
                    "hacc_m,vacc_m,pressure_hpa,cabin_alt_ft,cabin_vs_fpm,delta_psi," +
                    "sats_used,sats_in_view,cn0_l1,cn0_l5,spoof_score,spoof_level,country,nearest_city"
            )
            writer.newLine()
            writer.flush()
            csvWriter = writer
            activeLogFile = file
            lastExportedLabel = "In registrazione: ${file.name}"
            recordedRowCount = 0
            lastCsvRowUtcMs = 0L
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
                ?: "App/files/volo/${finished.name}"
        }
    }

    private fun appendFlightCsvRow(s: FlightUiState, utcMs: Long) {
        synchronized(csvLock) {
            val writer = csvWriter ?: return
            if (!isRecording) return
            if (lastCsvRowUtcMs != 0L && utcMs - lastCsvRowUtcMs < 950L) return
            lastCsvRowUtcMs = utcMs
            try {
                fun q(v: String?): String =
                    if (v.isNullOrEmpty()) "" else "\"${v.replace("\"", "\"\"")}\""
                fun f(v: Number?, dec: Int): String =
                    v?.let { String.format(Locale.US, "%.${dec}f", it.toDouble()) } ?: ""
                val iso = isoUtcFmt.format(Date(utcMs))
                val row = listOf(
                    utcMs.toString(),
                    iso,
                    s.phaseSnapshot?.phase?.name ?: "FERMO",
                    if (s.hasLiveFix) "1" else "0",
                    f(s.lat, 6),
                    f(s.lon, 6),
                    f(s.altM, 1),
                    f(s.speedKmh, 1),
                    f(s.headingDeg, 1),
                    f(s.gnssVsFpm, 0),
                    f(s.hAccM, 1),
                    f(s.vAccM, 1),
                    f(s.pressureHpa, 2),
                    f(s.cabinAltFt, 0),
                    f(s.cabinVsFpm, 0),
                    f(s.cabinDeltaPsi, 2),
                    s.sky?.satsUsed?.toString() ?: "",
                    s.sky?.satsInView?.toString() ?: "",
                    f(s.sky?.cn0Top4L1, 1),
                    f(s.sky?.cn0Top4L5, 1),
                    s.spoof?.score?.toString() ?: "",
                    s.spoof?.level?.toString() ?: "",
                    q(s.overflight?.country ?: s.overflight?.sea),
                    q(s.overflight?.nearestCity),
                ).joinToString(",")
                writer.write(row)
                writer.newLine()
                recordedRowCount++
                if (recordedRowCount % 5 == 0) writer.flush()
            } catch (_: Throwable) {
            }
        }
    }

    private fun computeGnssVsFpm(nowMs: Long): Float? {
        pruneTimeWindow(gnssAltSamples, nowMs, 60_000L)
        if (gnssAltSamples.size < 2) return null
        val latest = gnssAltSamples.last()
        val ref = gnssAltSamples.firstOrNull { (ts, _) ->
            val dt = latest.first - ts
            dt in 15_000L..40_000L
        } ?: return null
        val dtMin = (latest.first - ref.first) / 60_000.0
        if (dtMin <= 0.0) return null
        val deltaFt = (latest.second - ref.second) * METERS_TO_FEET
        return (deltaFt / dtMin).toFloat()
    }

    private fun computeCabinVsFpm(nowMs: Long): Float? {
        pruneTimeWindow(cabinAltSamples, nowMs, 60_000L)
        if (cabinAltSamples.size < 2) return null
        val latest = cabinAltSamples.last()
        // Pick sample closest to 30s ago within [15s, 45s]
        val ref = cabinAltSamples
            .filter { (ts, _) ->
                val dt = latest.first - ts
                dt in 15_000L..45_000L
            }
            .minByOrNull { (ts, _) -> abs((latest.first - ts) - 30_000L) }
            ?: return null
        val dtMin = (latest.first - ref.first) / 60_000.0
        if (dtMin <= 0.0) return null
        val deltaFt = latest.second - ref.second
        return (deltaFt / dtMin).toFloat()
    }

    private fun pruneTimeWindow(buf: ArrayDeque<Pair<Long, Double>>, nowMs: Long, windowMs: Long) {
        while (buf.isNotEmpty() && nowMs - buf.first().first > windowMs) {
            buf.removeFirst()
        }
    }

    private fun pushHistory(buf: ArrayDeque<Float>, value: Float) {
        buf.addLast(value)
        while (buf.size > MAX_HISTORY_POINTS) {
            buf.removeFirst()
        }
    }

    /** The approximate position is not enough: without the precise one there are no satellites. */
    private fun hasFineLocationPermission(): Boolean = ContextCompat.checkSelfPermission(
        appContext,
        Manifest.permission.ACCESS_FINE_LOCATION,
    ) == PackageManager.PERMISSION_GRANTED
}
