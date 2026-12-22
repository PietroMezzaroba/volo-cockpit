package com.pietro.cockpit.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.drawable.BitmapDrawable
import android.view.MotionEvent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.pietro.cockpit.sensors.CellularUiState
import com.pietro.cockpit.ui.theme.CockpitTokens
import com.pietro.cockpit.ui.theme.VoloIcons
import org.osmdroid.config.Configuration
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Overlay
import org.osmdroid.views.overlay.Polygon
import org.osmdroid.views.overlay.Polyline
import uniffi.cockpit_core.cellTechLabel
import java.io.File
import kotlin.math.roundToInt

private const val MAX_MAP_TOWERS = 60

fun initOsmdroidConfig(context: Context) {
    val appCtx = context.applicationContext
    val cfg = Configuration.getInstance()
    cfg.load(appCtx, appCtx.getSharedPreferences("osmdroid_prefs", Context.MODE_PRIVATE))
    cfg.userAgentValue = "VoloCockpitRS/1.0 (Android; osmdroid)"
    cfg.tileDownloadThreads = 2
    cfg.tileDownloadMaxQueueSize = 40
    val base = File(appCtx.cacheDir, "osmdroid")
    val tiles = File(base, "tiles")
    base.mkdirs()
    tiles.mkdirs()
    cfg.osmdroidBasePath = base
    cfg.osmdroidTileCache = tiles
}

/** The dark map of both pages, on [center] or on the middle of the north of Italy. */
fun darkMap(context: Context, zoom: Double, center: GeoPoint?): MapView = MapView(context).apply {
    setTileSource(TileSourceFactory.MAPNIK)
    setUseDataConnection(true)
    setMultiTouchControls(true)
    zoomController.setVisibility(org.osmdroid.views.CustomZoomButtonsController.Visibility.NEVER)
    isTilesScaledToDpi = true
    minZoomLevel = 3.0
    maxZoomLevel = 19.0
    overlayManager.tilesOverlay.setColorFilter(createDarkOledTileFilter())
    // These become dark through the filter
    overlayManager.tilesOverlay.loadingBackgroundColor = Color(0xFFF5F4F1).toArgb()
    overlayManager.tilesOverlay.loadingLineColor = Color(0xFFE6E4E0).toArgb()
    controller.setZoom(zoom)
    controller.setCenter(center ?: GeoPoint(45.4642, 9.1900))
}

@Composable
fun CellularMapView(
    state: CellularUiState,
    onClearTrail: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    remember {
        initOsmdroidConfig(context)
        true
    }

    val userDrawable = remember(context) {
        createDotDrawable(
            context = context,
            fillArgb = Color.White.toArgb(),
            strokeArgb = CockpitTokens.Night.toArgb(),
            radiusDp = 7f,
        )
    }
    val servingTowerDrawable = remember(context) {
        createTowerDrawable(
            context = context,
            fillArgb = CockpitTokens.AccentSky.toArgb(),
            strokeArgb = CockpitTokens.BgDeep.toArgb(),
            radiusDp = 9f,
        )
    }
    val cachedTowerDrawable = remember(context) {
        createTowerDrawable(
            context = context,
            fillArgb = CockpitTokens.InkSecondary.toArgb(),
            strokeArgb = CockpitTokens.BgDeep.toArgb(),
            radiusDp = 6.5f,
        )
    }

    var mapViewRef by remember { mutableStateOf<MapView?>(null) }
    var hasCenteredOnce by remember { mutableStateOf(false) }
    var autoFollow by remember { mutableStateOf(true) }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> mapViewRef?.onResume()
                Lifecycle.Event.ON_PAUSE -> mapViewRef?.onPause()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    Box(
        modifier = modifier
            .clipToBounds()
            .background(CockpitTokens.BgDeep),
    ) {
        AndroidView(
            modifier = Modifier
                .fillMaxSize()
                .clipToBounds(),
            factory = { ctx ->
                val here = if (state.userLat != null && state.userLon != null) GeoPoint(state.userLat, state.userLon) else null
                darkMap(ctx, 15.0, here).apply {
                    setOnTouchListener { _, ev ->
                        if (ev.action == MotionEvent.ACTION_MOVE) {
                            autoFollow = false
                        }
                        false
                    }
                    onResume()
                    mapViewRef = this
                }
            },
            update = { mv ->
                mv.overlays.clear()

                val userPoint = if (state.userLat != null && state.userLon != null) {
                    GeoPoint(state.userLat, state.userLon)
                } else {
                    null
                }

                // 1. Dashed TA radius circle around user
                val taRadiusM = state.serving?.taDistanceM
                if (userPoint != null && taRadiusM != null && taRadiusM > 0) {
                    val circle = Polygon().apply {
                        infoWindow = null
                        points = Polygon.pointsAsCircle(userPoint, taRadiusM.toDouble())
                        fillPaint.color = Color.White.copy(alpha = 0.06f).toArgb()
                        outlinePaint.color = Color.White.copy(alpha = 0.7f).toArgb()
                        outlinePaint.strokeWidth = 3.2f
                        outlinePaint.pathEffect = DashPathEffect(floatArrayOf(16f, 12f), 0f)
                        outlinePaint.isAntiAlias = true
                        title = "Raggio TA: ~$taRadiusM m"
                    }
                    mv.overlays.add(circle)
                }

                // 2. RSRP-colored trail polylines (grouped by consecutive color bucket)
                val trail = state.trail
                if (trail.size >= 2) {
                    // In steps of 8 dB: with every shade the path would be one line per point
                    fun step(dbm: Int?) = rsrpColor(dbm?.let { Math.floorDiv(it, 8) * 8 + 4 }).toArgb()
                    var segColor = step(trail[1].rsrpDbm)
                    var segPoints = mutableListOf(
                        GeoPoint(trail[0].lat, trail[0].lon),
                        GeoPoint(trail[1].lat, trail[1].lon),
                    )
                    for (i in 2 until trail.size) {
                        val pt = GeoPoint(trail[i].lat, trail[i].lon)
                        val c = step(trail[i].rsrpDbm)
                        if (c == segColor) {
                            segPoints.add(pt)
                        } else {
                            mv.overlays.add(buildTrailPolyline(mv, segPoints, segColor))
                            segColor = c
                            segPoints = mutableListOf(
                                GeoPoint(trail[i - 1].lat, trail[i - 1].lon),
                                pt,
                            )
                        }
                    }
                    mv.overlays.add(buildTrailPolyline(mv, segPoints, segColor))
                }

                // 3. Serving beam line (user -> serving tower)
                val servingTower = state.servingTower
                if (userPoint != null && servingTower != null) {
                    val towerPt = GeoPoint(servingTower.lat, servingTower.lon)
                    val beam = Polyline().apply {
                        infoWindow = null
                        setPoints(listOf(userPoint, towerPt))
                        outlinePaint.color = CockpitTokens.AccentSky.copy(alpha = 0.9f).toArgb()
                        outlinePaint.strokeWidth = 4.5f
                        outlinePaint.pathEffect = DashPathEffect(floatArrayOf(14f, 8f), 0f)
                        outlinePaint.isAntiAlias = true
                    }
                    mv.overlays.add(beam)
                }

                // 4. Cached tower markers + user GPS dot via lightweight Canvas Overlay
                // (avoids osmdroid Marker/BasicInfoWindow MapViewRepository NPE on Android 15/16)
                val towersToShow = buildList {
                    if (servingTower != null) add(servingTower)
                    for (t in state.towers) {
                        if (size >= MAX_MAP_TOWERS) break
                        if (servingTower == null || t.key != servingTower.key) {
                            add(t)
                        }
                    }
                }
                val dotsOverlay = object : Overlay() {
                    private val pt = android.graphics.Point()
                    override fun draw(canvas: Canvas, mapView: MapView, shadow: Boolean) {
                        if (shadow) return
                        val proj = mapView.projection
                        for (tower in towersToShow) {
                            val isServing = servingTower != null && tower.key == servingTower.key
                            val drawable = if (isServing) servingTowerDrawable else cachedTowerDrawable
                            proj.toPixels(GeoPoint(tower.lat, tower.lon), pt)
                            val hw = drawable.intrinsicWidth / 2
                            val hh = drawable.intrinsicHeight / 2
                            drawable.setBounds(pt.x - hw, pt.y - hh, pt.x + hw, pt.y + hh)
                            drawable.draw(canvas)
                        }
                        if (userPoint != null) {
                            proj.toPixels(userPoint, pt)
                            val hw = userDrawable.intrinsicWidth / 2
                            val hh = userDrawable.intrinsicHeight / 2
                            userDrawable.setBounds(pt.x - hw, pt.y - hh, pt.x + hw, pt.y + hh)
                            userDrawable.draw(canvas)
                        }
                    }
                }
                mv.overlays.add(dotsOverlay)

                // 5. Auto-center camera on user or serving tower (avoid animateTo spam that cancels tile downloads)
                if (userPoint != null) {
                    if (!hasCenteredOnce) {
                        mv.controller.setCenter(userPoint)
                        hasCenteredOnce = true
                    } else if (autoFollow) {
                        val center = mv.mapCenter
                        val dLat = (userPoint.latitude - center.latitude) * 111_320.0
                        val dLon = (userPoint.longitude - center.longitude) * 111_320.0 *
                            kotlin.math.cos(Math.toRadians(userPoint.latitude))
                        if (kotlin.math.hypot(dLat, dLon) > 15.0) {
                            mv.controller.setCenter(userPoint)
                        }
                    }
                } else if (!hasCenteredOnce && servingTower != null) {
                    mv.controller.setCenter(GeoPoint(servingTower.lat, servingTower.lon))
                    hasCenteredOnce = true
                }

                mv.invalidate()
            },
            onRelease = { mv ->
                mv.onPause()
                mv.onDetach()
                if (mapViewRef === mv) mapViewRef = null
            },
        )

        MapSummary(state, Modifier.align(Alignment.TopCenter).fillMaxWidth().padding(horizontal = 12.dp))

        Column(
            Modifier.align(Alignment.BottomEnd).navigationBarsPadding().padding(end = 16.dp, bottom = NAV_BAR_SPACE + 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (state.trail.isNotEmpty()) RoundAction(VoloIcons.Clear, "Pulisci il percorso", click = onClearTrail)
            RoundAction(
                VoloIcons.Target, if (autoFollow) "La mappa segue la posizione" else "Torna alla posizione",
                if (autoFollow) CockpitTokens.Surface2 else Color.White, if (autoFollow) Color.White else CockpitTokens.Night,
            ) {
                autoFollow = true
                val target = when {
                    state.userLat != null && state.userLon != null -> GeoPoint(state.userLat, state.userLon)
                    state.servingTower != null -> GeoPoint(state.servingTower.lat, state.servingTower.lon)
                    else -> null
                }
                if (target != null) mapViewRef?.controller?.animateTo(target)
            }
        }
        // The colours of the path, from weak to strong
        Row(
            Modifier.align(Alignment.BottomStart).navigationBarsPadding().padding(start = 16.dp, bottom = NAV_BAR_SPACE + 8.dp)
                .clip(CircleShape).background(CockpitTokens.Surface1.copy(alpha = 0.94f)).padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp),
        ) {
            Text("−115", style = MaterialTheme.typography.labelMedium)
            Box(
                Modifier.size(72.dp, 8.dp).background(
                    Brush.horizontalGradient(listOf(-115, -103, -92, -80).map { rsrpColor(it) }), CircleShape,
                )
            )
            Text("−80", style = MaterialTheme.typography.labelMedium)
        }
    }
}

/** Signal and distances, over the map. */
@Composable
private fun MapSummary(s: CellularUiState, modifier: Modifier) {
    val cell = s.serving
    Row(
        modifier.clip(RoundedCornerShape(28.dp)).background(CockpitTokens.Surface1.copy(alpha = 0.94f)).padding(horizontal = 20.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(
            cell?.rsrpDbm?.toString()?.replace('-', '−') ?: "—", color = rsrpColor(cell?.rsrpDbm), style = MaterialTheme.typography.headlineMedium,
        )
        Column(Modifier.weight(1f)) {
            Text(
                listOfNotNull(cellTechLabel(s.displayTech), cell?.band, cell?.taDistanceM?.let { "TA ~${metres(it)}" }).joinToString(" · "),
                style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            val tower = s.towerDistanceM?.let { "Antenna a ${metres(it)}" + (s.towerBearingDeg?.let { b -> " ${compass(b.toFloat())}" } ?: "") } ?: "Antenna non trovata"
            Text(
                "$tower · ${s.towers.size} note · ${number(s.trail.size)} punti", color = CockpitTokens.InkSecondary, style = MaterialTheme.typography.bodyMedium,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

private fun buildTrailPolyline(
    mapView: MapView,
    points: List<GeoPoint>,
    colorArgb: Int,
): Polyline = Polyline().apply {
    infoWindow = null
    setPoints(points)
    outlinePaint.color = colorArgb
    outlinePaint.strokeWidth = 5f * mapView.resources.displayMetrics.density
    outlinePaint.strokeCap = Paint.Cap.ROUND
    outlinePaint.strokeJoin = Paint.Join.ROUND
    outlinePaint.isAntiAlias = true
}

/**
 * Aviation OLED dark-inverted tile matrix for OpenStreetMap MAPNIK tiles.
 */
private fun createDarkOledTileFilter(): ColorMatrixColorFilter {
    val invert = ColorMatrix(
        floatArrayOf(
            -0.88f, 0f, 0f, 0f, 232f,
            0f, -0.88f, 0f, 0f, 234f,
            0f, 0f, -0.82f, 0f, 238f,
            0f, 0f, 0f, 1f, 0f,
        ),
    )
    val desaturate = ColorMatrix().apply { setSaturation(0.35f) }
    invert.postConcat(desaturate)
    return ColorMatrixColorFilter(invert)
}

private fun createDotDrawable(
    context: Context,
    fillArgb: Int,
    strokeArgb: Int,
    radiusDp: Float,
): BitmapDrawable {
    val density = context.resources.displayMetrics.density
    val r = radiusDp * density
    val size = (r * 2.8f).roundToInt().coerceAtLeast(16)
    val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bmp)
    val cx = size / 2f
    val cy = size / 2f

    val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = fillArgb
        alpha = 70
        style = Paint.Style.FILL
    }
    canvas.drawCircle(cx, cy, r * 1.32f, haloPaint)

    val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = fillArgb
        style = Paint.Style.FILL
    }
    canvas.drawCircle(cx, cy, r, fillPaint)

    val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = strokeArgb
        strokeWidth = 2f * density
        style = Paint.Style.STROKE
    }
    canvas.drawCircle(cx, cy, r, strokePaint)
    return BitmapDrawable(context.resources, bmp)
}

private fun createTowerDrawable(
    context: Context,
    fillArgb: Int,
    strokeArgb: Int,
    radiusDp: Float,
): BitmapDrawable {
    val density = context.resources.displayMetrics.density
    val r = radiusDp * density
    val size = (r * 2.6f).roundToInt().coerceAtLeast(16)
    val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bmp)
    val cx = size / 2f
    val cy = size / 2f

    val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = fillArgb
        alpha = 95
        strokeWidth = 1.6f * density
        style = Paint.Style.STROKE
    }
    canvas.drawCircle(cx, cy, r * 1.15f, ringPaint)

    val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = fillArgb
        style = Paint.Style.FILL
    }
    canvas.drawCircle(cx, cy, r * 0.72f, fillPaint)

    val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = strokeArgb
        strokeWidth = 1.5f * density
        style = Paint.Style.STROKE
    }
    canvas.drawCircle(cx, cy, r * 0.72f, strokePaint)
    return BitmapDrawable(context.resources, bmp)
}
