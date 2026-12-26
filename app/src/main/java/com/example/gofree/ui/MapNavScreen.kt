package com.example.gofree.ui

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.BitmapDrawable
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Looper
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.gofree.data.RoutePlanner
import com.example.gofree.model.LatLngPoint
import com.example.gofree.model.PoiItem
import com.example.gofree.model.RouteData
import com.example.gofree.model.RouteSegment
import com.example.gofree.model.SegmentKind
import kotlinx.coroutines.launch
import org.osmdroid.config.Configuration
import org.osmdroid.tileprovider.tilesource.OnlineTileSourceBase
import org.osmdroid.util.BoundingBox
import org.osmdroid.util.GeoPoint
import org.osmdroid.util.MapTileIndex
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Polyline

private enum class PoiCategory(val label: String) {
    ALL("全部"),
    PARK("公園"),
    TOILET("廁所"),
    BUS("公車站"),
    SHOP("商店")
}

private data class GpsFix(
    val point: LatLngPoint,
    val accuracyMeters: Float,
    val provider: String
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MapNavScreen(
    routes: List<RouteData>,
    pois: List<PoiItem>,
    roadSegments: List<RouteSegment> = emptyList(),
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()

    var avoidStairs by remember { mutableStateOf(true) }
    var gentleSlope by remember { mutableStateOf(true) }
    var selectedCategory by remember { mutableStateOf(PoiCategory.ALL) }
    var searchQuery by remember { mutableStateOf("") }

    // GPS 現在地（取得できたら青マーカー表示）
    var gpsFix by remember { mutableStateOf<GpsFix?>(null) }
    var gpsEnabled by remember { mutableStateOf(isGpsEnabled(context)) }
    var locationPermissionGranted by remember {
        mutableStateOf(hasLocationPermission(context))
    }

    // ユーザーが明示的に設定した起點（null なら GPS現在地 -> 愛心家園 の順で使用）
    var customStartPoint by remember { mutableStateOf<LatLngPoint?>(null) }
    var customStartLabel by remember { mutableStateOf<String?>(null) }

    val effectiveStartPoint = customStartPoint ?: gpsFix?.point ?: RoutePlanner.DEFAULT_START
    val effectiveStartLabel = when {
        customStartPoint != null -> customStartLabel ?: "自訂起點"
        gpsFix != null -> "GPS 目前位置"
        else -> "愛心家園（預設）"
    }

    var activeRoute by remember { mutableStateOf<RouteData?>(null) }
    var activeSegments by remember { mutableStateOf<List<RouteSegment>>(emptyList()) }
    var isRouting by remember { mutableStateOf(false) }
    var routeStatusNote by remember { mutableStateOf<String?>(null) }

    var selectedPoi by remember { mutableStateOf<PoiItem?>(null) }
    var sheetPoi by remember { mutableStateOf<PoiItem?>(null) }
    var mapViewRef by remember { mutableStateOf<MapView?>(null) }
    var hasCenteredInitial by remember { mutableStateOf(false) }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        val granted = grants[Manifest.permission.ACCESS_FINE_LOCATION] == true
        locationPermissionGranted = granted
        gpsEnabled = isGpsEnabled(context)
        if (!granted) {
            routeStatusNote = "未授予精準 GPS 權限，目前以愛心家園為預設起點"
        }
    }

    LaunchedEffect(Unit) {
        if (!locationPermissionGranted) {
            permissionLauncher.launch(
                arrayOf(
                    Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION
                )
            )
        }
    }

    DisposableEffect(locationPermissionGranted, lifecycleOwner) {
        if (!locationPermissionGranted) {
            onDispose {}
        } else {
            val stopUpdates = startRealtimeGpsUpdates(
                context = context,
                onProviderStateChanged = { enabled -> gpsEnabled = enabled },
                onFix = { fix -> gpsFix = fix }
            )
            onDispose { stopUpdates() }
        }
    }

    val filteredPois = remember(pois, selectedCategory, searchQuery) {
        val q = searchQuery.trim()
        pois.filter { poi ->
            val matchesCat = when (selectedCategory) {
                PoiCategory.ALL -> true
                PoiCategory.PARK -> poi.note.contains("公園") || poi.title.contains("公園") || poi.title.contains("園道")
                PoiCategory.TOILET -> poi.note.contains("廁所") || poi.title.contains("廁所")
                PoiCategory.BUS -> poi.note.contains("公車站")
                PoiCategory.SHOP -> !poi.note.contains("公園") && !poi.note.contains("廁所") && !poi.note.contains("公車站")
            }
            val matchesQuery = q.isEmpty() ||
                    poi.title.contains(q, ignoreCase = true) ||
                    poi.note.contains(q, ignoreCase = true)
            matchesCat && matchesQuery
        }
    }

    // 選択条件に応じた背景道路セグメント
    val visibleBackgroundSegments = remember(roadSegments, avoidStairs, gentleSlope) {
        roadSegments.filter { seg ->
            val okStairs = !avoidStairs || !seg.hasStairs
            val okSlope = !gentleSlope || seg.isGentleSlope || seg.kind == SegmentKind.GENTLE_SLOPE
            if (!avoidStairs && !gentleSlope) true
            else if (avoidStairs && gentleSlope) okStairs && okSlope
            else if (avoidStairs) okStairs
            else okSlope
        }
    }

    val primaryRoute = activeRoute
    val totalMeters = remember(primaryRoute) {
        primaryRoute?.let { RoutePlanner.estimateMeters(it.points) } ?: 0
    }
    val walkMinutes = remember(totalMeters) {
        maxOf(1, (totalMeters / 65.0).toInt())
    }

    val tileSource = remember {
        object : OnlineTileSourceBase(
            "ArcGISWorldStreet",
            0,
            19,
            256,
            ".png",
            arrayOf("https://server.arcgisonline.com/ArcGIS/rest/services/World_Street_Map/MapServer/tile/")
        ) {
            override fun getTileURLString(pMapTileIndex: Long): String {
                val z = MapTileIndex.getZoom(pMapTileIndex)
                val x = MapTileIndex.getX(pMapTileIndex)
                val y = MapTileIndex.getY(pMapTileIndex)
                return "$baseUrl$z/$y/$x"
            }
        }
    }

    val blueDotDrawable = remember(context) {
        createBlueLocationDrawable(context)
    }

    fun navigateToPoi(destination: PoiItem) {
        selectedPoi = destination
        sheetPoi = null
        val origin = effectiveStartPoint
        val originLabel = effectiveStartLabel

        scope.launch {
            isRouting = true
            val result = RoutePlanner.fetchAccessibleWalkingRoute(
                start = origin,
                destination = destination,
                avoidStairs = avoidStairs,
                gentleSlope = gentleSlope,
                roadSegments = roadSegments
            )
            activeRoute = result.route
            activeSegments = result.segments
            isRouting = false

            val fallbackNote = if (result.usedFallbackSegments) "・含其他道補完" else ""
            val realtimeText = if (result.usedRealtimeObstacles) {
                "即時階梯偵測：附近 ${result.avoidedStepsCount} 處"
            } else {
                "離線/備援條件模式"
            }
            routeStatusNote = "$originLabel → ${destination.title}（$realtimeText$fallbackNote）"

            mapViewRef?.let { mv ->
                val pts = result.route.points.map { GeoPoint(it.lat, it.lng) } + GeoPoint(origin.lat, origin.lng)
                if (pts.size >= 2) {
                    mv.post { mv.zoomToBoundingBox(BoundingBox.fromGeoPoints(pts), true, 120) }
                }
            }
        }
    }

    DisposableEffect(lifecycleOwner, mapViewRef) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> {
                    gpsEnabled = isGpsEnabled(context)
                    mapViewRef?.onResume()
                }
                Lifecycle.Event.ON_PAUSE -> mapViewRef?.onPause()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(12.dp)
    ) {
        Text("無障礙路線導航（GoFree）", fontSize = 18.sp, fontWeight = FontWeight.Bold)
        Spacer(modifier = Modifier.height(6.dp))

        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            FilterChip(
                selected = avoidStairs,
                onClick = { avoidStairs = !avoidStairs },
                label = { Text("避開樓梯") }
            )
            FilterChip(
                selected = gentleSlope,
                onClick = { gentleSlope = !gentleSlope },
                label = { Text("平緩路線") }
            )
            if (customStartPoint != null) {
                AssistChip(
                    onClick = {
                        customStartPoint = null
                        customStartLabel = null
                        routeStatusNote = "已清除自訂起點，改回 GPS／愛心家園"
                    },
                    label = { Text("重設起點") }
                )
            }
        }

        Spacer(modifier = Modifier.height(6.dp))

        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            PoiCategory.entries.forEach { cat ->
                FilterChip(
                    selected = selectedCategory == cat,
                    onClick = { selectedCategory = cat },
                    label = { Text(cat.label) }
                )
            }
        }

        Spacer(modifier = Modifier.height(6.dp))

        OutlinedTextField(
            value = searchQuery,
            onValueChange = { searchQuery = it },
            singleLine = true,
            placeholder = { Text("搜尋景點／公車站／廁所...") },
            modifier = Modifier.fillMaxWidth()
        )

        Spacer(modifier = Modifier.height(8.dp))

        val gpsBadgeText = when {
            !locationPermissionGranted -> "GPS 未授權"
            !gpsEnabled -> "GPS 已關閉"
            gpsFix != null -> "GPS ±${gpsFix!!.accuracyMeters.toInt()}m"
            else -> "等待 GPS..."
        }

        Surface(
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.secondaryContainer,
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (isRouting) "正在規劃無障礙路線..." else (primaryRoute?.name ?: "起點：$effectiveStartLabel"),
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 13.sp
                    )
                    Text(
                        text = routeStatusNote ?: "設施 ${filteredPois.size}/${pois.size} 處 ・ $gpsBadgeText",
                        fontSize = 11.sp
                    )
                }
                if (totalMeters > 0) {
                    Text("約 ${totalMeters}m / ${walkMinutes}分", fontWeight = FontWeight.Bold, fontSize = 12.sp)
                }
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        Card(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            shape = RoundedCornerShape(16.dp)
        ) {
            Box(modifier = Modifier.fillMaxSize()) {
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { ctx ->
                        Configuration.getInstance().apply {
                            load(ctx, ctx.getSharedPreferences("osmdroid", Context.MODE_PRIVATE))
                            userAgentValue = "GoFreeApp/1.0 (${ctx.packageName})"
                        }
                        MapView(ctx).apply {
                            setTileSource(tileSource)
                            setMultiTouchControls(true)
                            setBuiltInZoomControls(false)
                            controller.setZoom(16.8)
                            controller.setCenter(
                                GeoPoint(RoutePlanner.DEFAULT_START.lat, RoutePlanner.DEFAULT_START.lng)
                            )
                            mapViewRef = this
                        }
                    },
                    update = { mapView ->
                        mapViewRef = mapView
                        mapView.overlays.clear()

                        // 背景道路セグメント（ルート未選択時は強調、選択時は薄く表示）
                        val bgAlpha = if (activeSegments.isNotEmpty()) 85 else 190
                        visibleBackgroundSegments.forEach { seg ->
                            val pts = seg.points.map { GeoPoint(it.lat, it.lng) }
                            if (pts.size >= 2) {
                                mapView.overlays.add(
                                    Polyline().apply {
                                        setPoints(pts)
                                        outlinePaint.color = segmentColor(seg.kind, alpha = bgAlpha)
                                        outlinePaint.strokeWidth = 8f
                                    }
                                )
                            }
                        }

                        // 選択中ルートのセグメント別色分け描画
                        if (activeSegments.isNotEmpty()) {
                            activeSegments.forEach { seg ->
                                val pts = seg.points.map { GeoPoint(it.lat, it.lng) }
                                if (pts.size >= 2) {
                                    mapView.overlays.add(
                                        Polyline().apply {
                                            setPoints(pts)
                                            outlinePaint.color = segmentColor(seg.kind, alpha = 255)
                                            outlinePaint.strokeWidth = 18f
                                        }
                                    )
                                }
                            }
                        } else {
                            primaryRoute?.let { route ->
                                val pts = route.points.map { GeoPoint(it.lat, it.lng) }
                                if (pts.size >= 2) {
                                    mapView.overlays.add(
                                        Polyline().apply {
                                            setPoints(pts)
                                            outlinePaint.color = Color.parseColor("#1565C0")
                                            outlinePaint.strokeWidth = 18f
                                        }
                                    )
                                }
                            }
                        }

                        // GPS 現在地（青マーク）
                        gpsFix?.let { fix ->
                            mapView.overlays.add(
                                Marker(mapView).apply {
                                    position = GeoPoint(fix.point.lat, fix.point.lng)
                                    title = "GPS 目前位置"
                                    snippet = "精度約 ±${fix.accuracyMeters.toInt()}m"
                                    icon = blueDotDrawable
                                    setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
                                }
                            )
                        }

                        // 自訂起點
                        customStartPoint?.let { cStart ->
                            mapView.overlays.add(
                                Marker(mapView).apply {
                                    position = GeoPoint(cStart.lat, cStart.lng)
                                    title = "起點"
                                    snippet = customStartLabel ?: "自訂起點"
                                    setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
                                }
                            )
                        }

                        // POI マーカー
                        filteredPois.forEach { poi ->
                            mapView.overlays.add(
                                Marker(mapView).apply {
                                    position = GeoPoint(poi.lat, poi.lng)
                                    title = poi.title
                                    snippet = poi.note
                                    setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM)
                                    setOnMarkerClickListener { _, _ ->
                                        selectedPoi = poi
                                        sheetPoi = poi
                                        showInfoWindow()
                                        true
                                    }
                                }
                            )
                        }

                        if (!hasCenteredInitial) {
                            hasCenteredInitial = true
                            mapView.post {
                                mapView.controller.setZoom(16.8)
                                mapView.controller.setCenter(
                                    GeoPoint(RoutePlanner.DEFAULT_START.lat, RoutePlanner.DEFAULT_START.lng)
                                )
                            }
                        }

                        mapView.invalidate()
                    }
                )

                // 凡例（避開樓梯 / 平緩路線 / 其他道）
                Row(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(10.dp)
                        .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.92f), RoundedCornerShape(8.dp))
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    LegendDot(Color.parseColor("#1565C0"), "避梯")
                    LegendDot(Color.parseColor("#2E7D32"), "平緩")
                    LegendDot(Color.parseColor("#EF6C00"), "其他")
                }

                Column(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    SmallFloatingActionButton(
                        onClick = {
                            if (!locationPermissionGranted) {
                                permissionLauncher.launch(
                                    arrayOf(
                                        Manifest.permission.ACCESS_FINE_LOCATION,
                                        Manifest.permission.ACCESS_COARSE_LOCATION
                                    )
                                )
                                return@SmallFloatingActionButton
                            }
                            gpsEnabled = isGpsEnabled(context)
                            val fix = gpsFix
                            if (fix != null) {
                                mapViewRef?.controller?.animateTo(GeoPoint(fix.point.lat, fix.point.lng))
                                mapViewRef?.controller?.setZoom(17.2)
                            } else {
                                requestSingleGpsFix(context) { freshFix ->
                                    if (freshFix != null) {
                                        gpsFix = freshFix
                                        mapViewRef?.controller?.animateTo(
                                            GeoPoint(freshFix.point.lat, freshFix.point.lng)
                                        )
                                        mapViewRef?.controller?.setZoom(17.2)
                                    } else {
                                        routeStatusNote = if (!gpsEnabled) {
                                            "GPS 已關閉，請至系統設定開啟定位"
                                        } else {
                                            "尚未收到 GPS 訊號，請在空曠處或模擬器傳送座標"
                                        }
                                    }
                                }
                            }
                        }
                    ) {
                        Text("現位", fontSize = 11.sp)
                    }

                    SmallFloatingActionButton(
                        onClick = {
                            mapViewRef?.controller?.animateTo(
                                GeoPoint(RoutePlanner.DEFAULT_START.lat, RoutePlanner.DEFAULT_START.lng)
                            )
                            mapViewRef?.controller?.setZoom(16.8)
                        }
                    ) {
                        Text("愛心", fontSize = 11.sp)
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        (selectedPoi ?: filteredPois.firstOrNull() ?: pois.firstOrNull())?.let { poi ->
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(poi.title, fontWeight = FontWeight.Bold)
                        Text(poi.note, fontSize = 12.sp)
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Button(
                        onClick = { navigateToPoi(poi) },
                        enabled = !isRouting
                    ) {
                        Text("到這裡去")
                    }
                }
            }
        }
    }

    sheetPoi?.let { poi ->
        val drawableId = remember(poi.imageName) {
            if (poi.imageName.isBlank()) 0
            else context.resources.getIdentifier(poi.imageName, "drawable", context.packageName)
        }
        val hasDrawable = drawableId != 0 && ContextCompat.getDrawable(context, drawableId) != null

        ModalBottomSheet(onDismissRequest = { sheetPoi = null }) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 12.dp)
            ) {
                Text(poi.title, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                Spacer(modifier = Modifier.height(6.dp))
                Text(poi.note, fontSize = 15.sp)
                Spacer(modifier = Modifier.height(10.dp))
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(110.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Text(
                            text = if (hasDrawable) "實景素材已就緒：${poi.imageName}" else "尚未放入實景圖（代號：${poi.imageName.ifBlank { "無" }}）",
                            fontSize = 13.sp
                        )
                    }
                }
                Spacer(modifier = Modifier.height(14.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { navigateToPoi(poi) }) {
                        Text("到這裡去")
                    }
                    OutlinedButton(
                        onClick = {
                            customStartPoint = LatLngPoint(poi.lat, poi.lng)
                            customStartLabel = poi.title
                            sheetPoi = null
                            routeStatusNote = "已將起點設為：${poi.title}"
                        }
                    ) {
                        Text("設為起點")
                    }
                    TextButton(onClick = { sheetPoi = null }) {
                        Text("關閉")
                    }
                }
                Spacer(modifier = Modifier.height(16.dp))
            }
        }
    }
}

private fun segmentColor(kind: SegmentKind, alpha: Int): Int {
    val base = when (kind) {
        SegmentKind.STAIR_FREE -> Color.parseColor("#1565C0")
        SegmentKind.GENTLE_SLOPE -> Color.parseColor("#2E7D32")
        SegmentKind.OTHER -> Color.parseColor("#EF6C00")
    }
    return Color.argb(alpha, Color.red(base), Color.green(base), Color.blue(base))
}

private fun hasLocationPermission(context: Context): Boolean {
    return ContextCompat.checkSelfPermission(
        context,
        Manifest.permission.ACCESS_FINE_LOCATION
    ) == PackageManager.PERMISSION_GRANTED
}

private fun isGpsEnabled(context: Context): Boolean {
    val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return false
    return runCatching { lm.isProviderEnabled(LocationManager.GPS_PROVIDER) }.getOrDefault(false)
}

@SuppressLint("MissingPermission")
private fun startRealtimeGpsUpdates(
    context: Context,
    onProviderStateChanged: (Boolean) -> Unit,
    onFix: (GpsFix) -> Unit
): () -> Unit {
    if (!hasLocationPermission(context)) return {}
    val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return {}

    val enabledNow = runCatching { lm.isProviderEnabled(LocationManager.GPS_PROVIDER) }.getOrDefault(false)
    onProviderStateChanged(enabledNow)

    runCatching { lm.getLastKnownLocation(LocationManager.GPS_PROVIDER) }
        .getOrNull()
        ?.let { loc ->
            onFix(
                GpsFix(
                    point = LatLngPoint(loc.latitude, loc.longitude),
                    accuracyMeters = if (loc.hasAccuracy()) loc.accuracy else 30f,
                    provider = LocationManager.GPS_PROVIDER
                )
            )
        }

    val listener = object : LocationListener {
        override fun onLocationChanged(location: Location) {
            onFix(
                GpsFix(
                    point = LatLngPoint(location.latitude, location.longitude),
                    accuracyMeters = if (location.hasAccuracy()) location.accuracy else 15f,
                    provider = location.provider ?: LocationManager.GPS_PROVIDER
                )
            )
        }

        @Deprecated("Deprecated in Android API")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
        override fun onProviderEnabled(provider: String) {
            if (provider == LocationManager.GPS_PROVIDER) onProviderStateChanged(true)
        }
        override fun onProviderDisabled(provider: String) {
            if (provider == LocationManager.GPS_PROVIDER) onProviderStateChanged(false)
        }
    }

    runCatching {
        lm.requestLocationUpdates(
            LocationManager.GPS_PROVIDER,
            1000L,
            1f,
            listener,
            Looper.getMainLooper()
        )
    }

    return {
        runCatching { lm.removeUpdates(listener) }
    }
}

@SuppressLint("MissingPermission")
private fun requestSingleGpsFix(
    context: Context,
    onResult: (GpsFix?) -> Unit
) {
    if (!hasLocationPermission(context)) {
        onResult(null)
        return
    }
    val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: run {
        onResult(null)
        return
    }
    if (!runCatching { lm.isProviderEnabled(LocationManager.GPS_PROVIDER) }.getOrDefault(false)) {
        onResult(null)
        return
    }

    var done = false
    val handler = android.os.Handler(Looper.getMainLooper())
    val listener = object : LocationListener {
        override fun onLocationChanged(location: Location) {
            if (done) return
            done = true
            handler.removeCallbacksAndMessages(null)
            runCatching { lm.removeUpdates(this) }
            onResult(
                GpsFix(
                    point = LatLngPoint(location.latitude, location.longitude),
                    accuracyMeters = if (location.hasAccuracy()) location.accuracy else 15f,
                    provider = LocationManager.GPS_PROVIDER
                )
            )
        }

        @Deprecated("Deprecated in Android API")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
        override fun onProviderEnabled(provider: String) = Unit
        override fun onProviderDisabled(provider: String) = Unit
    }

    runCatching {
        lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 0L, 0f, listener, Looper.getMainLooper())
    }
    handler.postDelayed({
        if (!done) {
            done = true
            runCatching { lm.removeUpdates(listener) }
            onResult(null)
        }
    }, 6000L)
}

private fun createBlueLocationDrawable(context: Context): BitmapDrawable {
    val size = 56
    val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bmp)
    canvas.drawCircle(
        size / 2f,
        size / 2f,
        size / 2.2f,
        Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#331E88E5") }
    )
    canvas.drawCircle(
        size / 2f,
        size / 2f,
        size / 3.4f,
        Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    )
    canvas.drawCircle(
        size / 2f,
        size / 2f,
        size / 4.2f,
        Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#1E88E5") }
    )
    return BitmapDrawable(context.resources, bmp)
}

@Composable
private fun LegendDot(color: Int, label: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Box(
            modifier = Modifier
                .size(10.dp)
                .background(androidx.compose.ui.graphics.Color(color), RoundedCornerShape(50))
        )
        Text(text = label, fontSize = 11.sp)
    }
}