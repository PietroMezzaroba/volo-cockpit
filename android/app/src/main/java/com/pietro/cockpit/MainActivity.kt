package com.pietro.cockpit

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Color as AndroidColor
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pietro.cockpit.sensors.CellularSensorBridge
import com.pietro.cockpit.sensors.FlightSensorBridge
import com.pietro.cockpit.sensors.ImuSensorBridge
import com.pietro.cockpit.ui.FlightHome
import com.pietro.cockpit.ui.MotionPage
import com.pietro.cockpit.ui.NavBar
import com.pietro.cockpit.ui.NetworkPage
import com.pietro.cockpit.ui.Page
import com.pietro.cockpit.ui.SettingsSheet
import com.pietro.cockpit.ui.SkyPage
import com.pietro.cockpit.ui.TrackPage
import com.pietro.cockpit.ui.shownAltitude
import com.pietro.cockpit.ui.theme.AltitudeScale
import com.pietro.cockpit.ui.theme.CockpitTheme
import com.pietro.cockpit.ui.theme.CockpitTokens

class MainActivity : ComponentActivity() {

    private val app: CockpitApplication
        get() = application as CockpitApplication

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT),
        )

        // The system's own forced dark theme would dull the colours
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) window.decorView.isForceDarkAllowed = false
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        if (hasLocationPermission()) {
            CockpitForegroundService.start(this)
        } else {
            app.startAllSensors()
        }

        setContent {
            CockpitTheme {
                var keepScreenOn by rememberSaveable { mutableStateOf(true) }
                val bgRunning by CockpitForegroundService.running.collectAsStateWithLifecycle()
                CockpitApp(
                    flightBridge = app.flightBridge,
                    imuBridge = app.imuBridge,
                    cellularBridge = app.cellularBridge,
                    keepScreenOn = keepScreenOn,
                    bgRunning = bgRunning,
                    onToggleKeepScreenOn = {
                        keepScreenOn = !keepScreenOn
                        if (keepScreenOn) {
                            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                        } else {
                            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                        }
                    },
                    onToggleBackground = {
                        if (bgRunning) {
                            CockpitForegroundService.stop(this)
                        } else {
                            CockpitForegroundService.start(this)
                        }
                    },
                    onPermissionsGranted = {
                        app.stopAllSensors()
                        if (hasLocationPermission()) {
                            CockpitForegroundService.start(this)
                        } else {
                            app.startAllSensors()
                        }
                    },
                )
            }
        }
    }

    private fun hasLocationPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED

    override fun onStart() {
        super.onStart()
        app.onScreen = true
        app.startAllSensors()
        if (app.stoppedWhenIdle && hasLocationPermission()) CockpitForegroundService.start(this)
    }

    override fun onStop() {
        app.onScreen = false
        // Keep sensors alive in background when ForegroundService is active
        if (!CockpitForegroundService.running.value) {
            app.stopAllSensors()
        }
        super.onStop()
    }
}

private val REQUIRED_PERMISSIONS: Array<String> = buildList {
    // Android 12 ignores a request for the precise position alone
    add(Manifest.permission.ACCESS_FINE_LOCATION)
    add(Manifest.permission.ACCESS_COARSE_LOCATION)
    add(Manifest.permission.READ_PHONE_STATE)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        add(Manifest.permission.POST_NOTIFICATIONS)
    }
}.toTypedArray()

private const val DARK_CABIN = "dark_cabin"

@Composable
private fun CockpitApp(
    flightBridge: FlightSensorBridge,
    imuBridge: ImuSensorBridge,
    cellularBridge: CellularSensorBridge,
    keepScreenOn: Boolean,
    bgRunning: Boolean,
    onToggleKeepScreenOn: () -> Unit,
    onToggleBackground: () -> Unit,
    onPermissionsGranted: () -> Unit,
) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("cockpit_ui", Context.MODE_PRIVATE) }
    var page by rememberSaveable { mutableStateOf(Page.FLIGHT) }
    var settings by rememberSaveable { mutableStateOf(false) }
    var dark by remember { mutableStateOf(prefs.getBoolean(DARK_CABIN, false)) }
    fun toggleDark() {
        dark = !dark
        prefs.edit().putBoolean(DARK_CABIN, dark).apply()
    }

    var missingPermissions by remember {
        mutableStateOf(
            REQUIRED_PERMISSIONS.any {
                ContextCompat.checkSelfPermission(context, it) != PackageManager.PERMISSION_GRANTED
            }
        )
    }
    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions(),
    ) { results ->
        val stillMissing = REQUIRED_PERMISSIONS.any { perm ->
            results[perm] != true &&
                ContextCompat.checkSelfPermission(context, perm) != PackageManager.PERMISSION_GRANTED
        }
        missingPermissions = stillMissing
        if (results.values.any { it }) {
            onPermissionsGranted()
        }
    }
    val askPermissions = { permissionLauncher.launch(REQUIRED_PERMISSIONS) }
    LaunchedEffect(Unit) {
        if (missingPermissions) askPermissions()
    }

    val flight by flightBridge.state.collectAsStateWithLifecycle()
    val openSettings = { settings = true }
    BackHandler(page != Page.FLIGHT) { page = Page.FLIGHT }

    CompositionLocalProvider(LocalContentColor provides Color.White) {
        Box(Modifier.fillMaxSize().background(CockpitTokens.BgDeep)) {
            Crossfade(page, Modifier.fillMaxSize(), tween(180), label = "page") { shown ->
                when (shown) {
                    Page.FLIGHT -> FlightHome(
                        flight, dark, missingPermissions, ::toggleDark, openSettings, askPermissions,
                        onRecord = flightBridge::toggleRecording, onReset = flightBridge::resetFlight, onOpenSky = { page = Page.SKY },
                    )
                    Page.SKY -> SkyPage(flight, openSettings, flightBridge::toggleRecording)
                    Page.TRACK -> TrackPage(
                        flight, openSettings, flightBridge::toggleRecording, { flightBridge.shareLastLog(context) },
                        flightBridge::setAutoLog, flightBridge::clearTrack,
                    )
                    Page.NETWORK -> NetworkPage(cellularBridge, openSettings)
                    Page.MOTION -> MotionPage(imuBridge, openSettings)
                }
            }
            NavBar(
                page, flight.shownAltitude?.let(AltitudeScale::colour) ?: Color.White, { page = it }, Modifier.align(Alignment.BottomCenter),
            )
        }
        if (settings) SettingsSheet(
            keepScreenOn, onToggleKeepScreenOn, bgRunning, onToggleBackground, dark, ::toggleDark, flight.geoStatsSummary,
        ) { settings = false }
    }
}
