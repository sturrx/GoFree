package com.example.gofree.ui

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.BitmapDrawable
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Looper
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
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
import com.example.gofree.data.LocalRoadGraphPlanner
import com.example.gofree.data.RoutePlanner
import com.example.gofree.model.LatLngPoint
import com.example.gofree.model.PoiItem
import com.example.gofree.model.RouteData
import com.example.gofree.model.RouteSegment
import com.example.gofree.model.SegmentKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.osmdroid.config.Configuration
import org.osmdroid.tileprovider.tilesource.OnlineTileSourceBase
import org.osmdroid.util.BoundingBox
import org.osmdroid.util.GeoPoint
import org.osmdroid.util.MapTileIndex
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Polyline
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlin.math.hypot
import kotlin.math.min

private enum class PoiCategory(val label: String) {
    PARK("公園"),
    TOILET("廁所"),
    BUS("公車站"),
    SHOP("商店"),
    MEDICAL("醫療"),
    ELEVATOR("電梯")
}

private enum class RoadClass {
    STAIR_FREE_ONLY, // 避開樓梯（青）
    GENTLE_ONLY,     // 平緩路線（緑）
    BOTH,            // 兩者皆可（オレンジ）
    NORMAL           // 其他（グレー）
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
    avatarUri: Uri? = null,
    guardianCode: String = "",
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()

    var avoidStairs by remember { mutableStateOf(false) }
    var gentleSlope by remember { mutableStateOf(false) }
    var selectedCategory by remember { mutableStateOf<PoiCategory?>(null) }
    var searchQuery by remember { mutableStateOf("") }

    var viewportAccessiblePois by remember { mutableStateOf<List<PoiItem>>(emptyList()) }
    var isLoadingViewportPois by remember { mutableStateOf(false) }
    var viewportPoiNote by remember { mutableStateOf<String?>(null) }

    var externalSearchPois by remember { mutableStateOf<List<PoiItem>>(emptyList()) }
    var isSearchingExternal by remember { mutableStateOf(false) }
    var searchErrorNote by remember { mutableStateOf<String?>(null) }
    var searchTrigger by remember { mutableIntStateOf(0) }

    var gpsFix by remember { mutableStateOf<GpsFix?>(null) }
    var gpsEnabled by remember { mutableStateOf(isGpsEnabled(context)) }
    var locationPermissionGranted by remember {
        mutableStateOf(hasLocationPermission(context))
    }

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

    val isRouteMode = activeRoute != null || activeSegments.isNotEmpty()

    var selectedPoi by remember { mutableStateOf<PoiItem?>(null) }
    var sheetPoi by remember { mutableStateOf<PoiItem?>(null) }
    var mapViewRef by remember { mutableStateOf<MapView?>(null) }
    var hasCenteredOnGps by remember { mutableStateOf(false) }
    var hasCenteredFallback by remember { mutableStateOf(false) }
    var skipNextConditionRecalc by remember { mutableStateOf(false) }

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

    // カテゴリ選択時に、現在表示中のマップ範囲から Overpass API で無障礙スポットを取得
    LaunchedEffect(selectedCategory) {
        val cat = selectedCategory
        if (cat == null) {
            viewportAccessiblePois = emptyList()
            viewportPoiNote = null
            return@LaunchedEffect
        }
        val box = mapViewRef?.boundingBox
        if (box == null) {
            viewportPoiNote = "尚未取得地圖範圍，先顯示本機資料"
            return@LaunchedEffect
        }
        isLoadingViewportPois = true
        viewportPoiNote = null
        val (fetched, err) = fetchViewportAccessiblePois(box, cat)
        viewportAccessiblePois = fetched
        viewportPoiNote = err
        isLoadingViewportPois = false
    }

    val mergedCategoryPois = remember(pois, viewportAccessiblePois, selectedCategory, searchQuery) {
        val cat = selectedCategory ?: return@remember emptyList()
        val q = searchQuery.trim()
        val localFiltered = pois.filter { poi ->
            val matchesCat = when (cat) {
                PoiCategory.PARK -> poi.note.contains("公園") || poi.title.contains("公園") || poi.title.contains("園道")
                PoiCategory.TOILET -> poi.note.contains("廁所") || poi.title.contains("廁所")
                PoiCategory.BUS -> poi.note.contains("公車站")
                PoiCategory.SHOP -> !poi.note.contains("公園") && !poi.note.contains("廁所") && !poi.note.contains("公車站") && !poi.note.contains("醫療") && !poi.note.contains("電梯")
                PoiCategory.MEDICAL -> poi.note.contains("醫院") || poi.note.contains("診所") || poi.note.contains("醫務") || poi.note.contains("醫療")
                PoiCategory.ELEVATOR -> poi.note.contains("電梯") || poi.note.contains("出入口") || poi.note.contains("坡道")
            }
            val matchesQuery = q.isEmpty() ||
                    poi.title.contains(q, ignoreCase = true) ||
                    poi.note.contains(q, ignoreCase = true)
            matchesCat && matchesQuery
        }
        val remoteFiltered = if (q.isEmpty()) {
            viewportAccessiblePois
        } else {
            viewportAccessiblePois.filter {
                it.title.contains(q, ignoreCase = true) || it.note.contains(q, ignoreCase = true)
            }
        }
        (remoteFiltered + localFiltered).distinctBy { "${it.title}_${it.lat}_${it.lng}" }
    }

    fun runSearchNow() {
        val q = searchQuery.trim()
        if (q.isEmpty()) {
            externalSearchPois = emptyList()
            searchErrorNote = null
            return
        }
        scope.launch {
            isSearchingExternal = true
            searchErrorNote = null
            val (results, errMsg) = searchExternalPois(q)
            externalSearchPois = results
            searchErrorNote = errMsg
            isSearchingExternal = false

            val localMatches = pois.filter {
                it.title.contains(q, ignoreCase = true) || it.note.contains(q, ignoreCase = true)
            }
            val allMatches = (localMatches + results).distinctBy { it.id }
            if (allMatches.isNotEmpty()) {
                selectedPoi = allMatches.first()
                mapViewRef?.let { mv ->
                    val pts = allMatches.map { GeoPoint(it.lat, it.lng) }
                    mv.post {
                        if (pts.size == 1) {
                            mv.controller.animateTo(pts.first())
                            mv.controller.setZoom(17.2)
                        } else {
                            mv.zoomToBoundingBox(BoundingBox.fromGeoPoints(pts), true, 140)
                        }
                    }
                }
            }
        }
    }

    LaunchedEffect(searchTrigger) {
        if (searchTrigger > 0) runSearchNow()
    }

    val combinedSearchResults = remember(externalSearchPois, searchQuery, pois) {
        val q = searchQuery.trim()
        if (q.isEmpty()) {
            emptyList()
        } else {
            val localMatches = pois.filter {
                it.title.contains(q, ignoreCase = true) || it.note.contains(q, ignoreCase = true)
            }
            val localKeys = localMatches.map { "${it.title}_${it.lat}_${it.lng}" }.toSet()
            val uniqueExternal = externalSearchPois.filter {
                "${it.title}_${it.lat}_${it.lng}" !in localKeys
            }
            localMatches + uniqueExternal
        }
    }

    // AND 条件：両方 ON のときは BOTH（オレンジ）のみ表示
    val visibleBackgroundSegments = remember(roadSegments, avoidStairs, gentleSlope) {
        if (!avoidStairs && !gentleSlope) return@remember emptyList()
        roadSegments.mapNotNull { seg ->
            val roadClass = classifyRoad(seg)
            val matches = when {
                avoidStairs && gentleSlope -> roadClass == RoadClass.BOTH
                avoidStairs && !gentleSlope -> roadClass == RoadClass.STAIR_FREE_ONLY || roadClass == RoadClass.BOTH
                !avoidStairs && gentleSlope -> roadClass == RoadClass.GENTLE_ONLY || roadClass == RoadClass.BOTH
                else -> false
            }
            if (matches) seg to roadClass else null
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

    val locationMarkerDrawable = remember(context, avatarUri) {
        createAvatarLocationDrawable(context, avatarUri)
    }

    val guardianLocation = remember(context, guardianCode, gpsFix?.point) {
        GuardianStorage.resolveDemoLocation(context, guardianCode, gpsFix?.point)
    }

    fun closeRouteMode() {
        activeRoute = null
        activeSegments = emptyList()
        selectedPoi = null
        routeStatusNote = null
    }

    fun navigateToPoi(destination: PoiItem, fitBounds: Boolean = true) {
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

            // 1. 愛心家園周辺のローカル JSON グラフで 4 分類・連続ルートを優先探索
            val localPlan = LocalRoadGraphPlanner.planConnectedRoute(
                start = origin,
                end = LatLngPoint(destination.lat, destination.lng),
                roadSegments = roadSegments,
                avoidStairs = avoidStairs,
                gentleSlope = gentleSlope
            )

            if (localPlan != null && localPlan.segments.isNotEmpty()) {
                val mergedPts = buildList {
                    localPlan.segments.forEachIndexed { idx, seg ->
                        if (idx == 0) addAll(seg.points) else addAll(seg.points.drop(1))
                    }
                }
                activeSegments = localPlan.segments
                activeRoute = result.route.copy(points = mergedPts)
                isRouting = false

                val modeText = when {
                    avoidStairs && gentleSlope -> "兩者皆可（AND）"
                    avoidStairs -> "避開樓梯"
                    gentleSlope -> "平緩路線"
                    else -> "最短路線"
                }
                val strictNote = if (localPlan.usedStrictCondition) "完全符合條件" else "含最小違反路段"
                routeStatusNote = "$originLabel → ${destination.title}（愛心家園周邊圖資・$modeText・$strictNote）"

                if (fitBounds) {
                    mapViewRef?.let { mv ->
                        val pts = mergedPts.map { GeoPoint(it.lat, it.lng) }
                        if (pts.size >= 2) {
                            mv.post { mv.zoomToBoundingBox(BoundingBox.fromGeoPoints(pts), true, 140) }
                        }
                    }
                }
                return@launch
            }

            // 2. ローカル JSON グラフ外の場合は従来のフォールバック経路を使用
            val preferredSegments = buildConditionPreferredSegments(
                origin = origin,
                destination = destination,
                fallbackRoutePoints = result.route.points,
                fallbackSegments = result.segments,
                roadSegments = roadSegments,
                avoidStairs = avoidStairs,
                gentleSlope = gentleSlope
            )

            activeRoute = result.route
            activeSegments = preferredSegments
            isRouting = false

            val modeText = when {
                avoidStairs && gentleSlope -> "兩者皆可（AND）"
                avoidStairs -> "避開樓梯"
                gentleSlope -> "平緩路線"
                else -> "最短路線"
            }
            val fallbackNote = if (result.usedFallbackSegments) "・含其他道補完" else ""
            val realtimeText = if (result.usedRealtimeObstacles) {
                "即時階梯偵測：附近 ${result.avoidedStepsCount} 處"
            } else {
                "離線/備援條件模式"
            }
            routeStatusNote = "$originLabel → ${destination.title}（$modeText・$realtimeText$fallbackNote）"

            if (fitBounds) {
                mapViewRef?.let { mv ->
                    val pts = result.route.points.map { GeoPoint(it.lat, it.lng) }
                    if (pts.size >= 2) {
                        mv.post { mv.zoomToBoundingBox(BoundingBox.fromGeoPoints(pts), true, 140) }
                    }
                }
            }
        }
    }

    LaunchedEffect(avoidStairs, gentleSlope, isRouteMode, selectedPoi?.id) {
        if (skipNextConditionRecalc) {
            skipNextConditionRecalc = false
            return@LaunchedEffect
        }
        val dest = selectedPoi
        if (isRouteMode && dest != null) {
            navigateToPoi(dest, fitBounds = false)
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
        Spacer(modifier = Modifier.height(4.dp))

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

        Text(
            text = "無障礙地點",
            fontSize = 11.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f),
            modifier = Modifier.padding(top = 4.dp, bottom = 2.dp)
        )
        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            PoiCategory.entries.forEach { cat ->
                val isSelected = selectedCategory == cat
                FilterChip(
                    selected = isSelected,
                    onClick = { selectedCategory = if (isSelected) null else cat },
                    label = { Text(cat.label) }
                )
            }
        }

        if (isLoadingViewportPois) {
            Text("正在查詢目前地圖範圍的無障礙地點...", fontSize = 11.sp)
        } else if (viewportPoiNote != null) {
            Text(viewportPoiNote!!, fontSize = 11.sp, color = MaterialTheme.colorScheme.error)
        }

        Spacer(modifier = Modifier.height(4.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            OutlinedTextField(
                value = searchQuery,
                onValueChange = {
                    searchQuery = it
                    if (it.isBlank()) {
                        externalSearchPois = emptyList()
                        searchErrorNote = null
                    }
                },
                singleLine = true,
                placeholder = { Text("搜尋景點／公車站／廁所／其他地點...") },
                modifier = Modifier.weight(1f)
            )
            Button(
                onClick = { searchTrigger++ },
                enabled = !isSearchingExternal
            ) {
                Text("搜尋")
            }
        }

        if (isRouting) {
            Spacer(modifier = Modifier.height(4.dp))
            Text("正在規劃路線...", fontSize = 12.sp)
        }

        if (searchQuery.trim().isNotEmpty()) {
            Spacer(modifier = Modifier.height(6.dp))
            when {
                isSearchingExternal -> Text("正在搜尋地點...", fontSize = 12.sp)
                searchErrorNote != null -> Text(
                    searchErrorNote!!,
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.error
                )
                combinedSearchResults.isNotEmpty() -> {
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        combinedSearchResults.take(12).forEach { candidate ->
                            val isExternal = candidate.id.startsWith("osm_search_") ||
                                    candidate.id.startsWith("photon_search_")
                            AssistChip(
                                onClick = {
                                    selectedPoi = candidate
                                    sheetPoi = candidate
                                    mapViewRef?.let { mv ->
                                        val target = GeoPoint(candidate.lat, candidate.lng)
                                        mv.post {
                                            mv.controller.animateTo(target)
                                            mv.controller.setZoom(17.2)
                                        }
                                    }
                                },
                                label = {
                                    Text(
                                        text = if (isExternal) "🌐 ${candidate.title}" else candidate.title,
                                        maxLines = 1
                                    )
                                }
                            )
                        }
                    }
                }
                else -> Text("按「搜尋」或找不到符合的地點", fontSize = 12.sp)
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
                            controller.setZoom(17.0)
                            controller.setCenter(
                                GeoPoint(RoutePlanner.DEFAULT_START.lat, RoutePlanner.DEFAULT_START.lng)
                            )
                            mapViewRef = this
                        }
                    },
                    update = { mapView ->
                        mapViewRef = mapView
                        mapView.overlays.clear()

                        if (!isRouteMode) {
                            visibleBackgroundSegments.forEach { (seg, roadClass) ->
                                val pts = seg.points.map { GeoPoint(it.lat, it.lng) }
                                if (pts.size >= 2) {
                                    mapView.overlays.add(
                                        Polyline().apply {
                                            setPoints(pts)
                                            outlinePaint.color = roadClassColor(roadClass, alpha = 190)
                                            outlinePaint.strokeWidth = 7f
                                        }
                                    )
                                }
                            }
                        }

                        if (isRouteMode) {
                            val drawSegs = if (activeSegments.isNotEmpty()) {
                                activeSegments
                            } else {
                                primaryRoute?.let { r ->
                                    listOf(
                                        RouteSegment(
                                            id = "route_only",
                                            kind = SegmentKind.OTHER,
                                            points = r.points,
                                            hasStairs = true,
                                            isGentleSlope = false
                                        )
                                    )
                                }.orEmpty()
                            }

                            drawSegs.forEach { seg ->
                                val pts = seg.points.map { GeoPoint(it.lat, it.lng) }
                                if (pts.size >= 2) {
                                    mapView.overlays.add(
                                        Polyline().apply {
                                            setPoints(pts)
                                            outlinePaint.color = Color.WHITE
                                            outlinePaint.strokeWidth = 26f
                                        }
                                    )
                                    val rc = classifyRoad(seg)
                                    mapView.overlays.add(
                                        Polyline().apply {
                                            setPoints(pts)
                                            outlinePaint.color = roadClassColor(rc, alpha = 255)
                                            outlinePaint.strokeWidth = 17f
                                        }
                                    )
                                }
                            }

                            selectedPoi?.let { dest ->
                                mapView.overlays.add(
                                    Marker(mapView).apply {
                                        position = GeoPoint(dest.lat, dest.lng)
                                        title = "目的地：${dest.title}"
                                        snippet = dest.note
                                        setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM)
                                    }
                                )
                            }
                        }

                        gpsFix?.let { fix ->
                            mapView.overlays.add(
                                Marker(mapView).apply {
                                    position = GeoPoint(fix.point.lat, fix.point.lng)
                                    title = "GPS 目前位置"
                                    snippet = "精度約 ±${fix.accuracyMeters.toInt()}m"
                                    icon = locationMarkerDrawable
                                    setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
                                }
                            )
                        }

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

                        guardianLocation?.let { gLoc ->
                            mapView.overlays.add(
                                Marker(mapView).apply {
                                    position = GeoPoint(gLoc.point.lat, gLoc.point.lng)
                                    title = gLoc.label
                                    snippet = gLoc.updatedNote
                                    setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM)
                                }
                            )
                        }

                        val markerTargets = when {
                            isRouteMode -> listOfNotNull(selectedPoi)
                            searchQuery.trim().isNotEmpty() ->
                                (combinedSearchResults + listOfNotNull(selectedPoi) + if (selectedCategory != null) mergedCategoryPois else emptyList())
                                    .distinctBy { it.id }
                            selectedCategory != null -> mergedCategoryPois
                            else -> listOfNotNull(selectedPoi)
                        }
                        markerTargets.forEach { poi ->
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

                        val fix = gpsFix
                        if (fix != null && !hasCenteredOnGps) {
                            hasCenteredOnGps = true
                            mapView.post {
                                mapView.controller.setZoom(17.2)
                                mapView.controller.setCenter(GeoPoint(fix.point.lat, fix.point.lng))
                            }
                        } else if (fix == null && !hasCenteredFallback) {
                            hasCenteredFallback = true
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

                if (isRouteMode && selectedPoi != null) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.96f),
                        shadowElevation = 4.dp,
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .padding(start = 10.dp, end = 58.dp, top = 10.dp)
                            .fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                            Text("起點：$effectiveStartLabel", fontSize = 12.sp)
                            Text(
                                "目的地：${selectedPoi!!.title}",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }

                Row(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(10.dp)
                        .background(
                            MaterialTheme.colorScheme.surface.copy(alpha = 0.92f),
                            RoundedCornerShape(8.dp)
                        )
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    LegendDot(Color.parseColor("#1565C0"), "避開樓梯")
                    LegendDot(Color.parseColor("#2E7D32"), "平緩路線")
                    LegendDot(Color.parseColor("#EF6C00"), "兩者皆可")
                    LegendDot(Color.parseColor("#9E9E9E"), "其他")
                }

                if (isRouteMode) {
                    Surface(
                        onClick = { closeRouteMode() },
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.95f),
                        shadowElevation = 4.dp,
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(10.dp)
                            .size(40.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Text("✕", fontSize = 18.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }

                Column(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(start = 12.dp, end = 12.dp, bottom = 52.dp),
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

        val displayPoi = selectedPoi ?: if (selectedCategory != null) mergedCategoryPois.firstOrNull() else null
        displayPoi?.let { poi ->
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable {
                        selectedPoi = poi
                        mapViewRef?.let { mv ->
                            val target = GeoPoint(poi.lat, poi.lng)
                            mv.post {
                                mv.controller.animateTo(target)
                                mv.controller.setZoom(17.5)
                            }
                        }
                    },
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
                        Text(
                            if (isRouteMode) "目的地：${poi.title}" else poi.title,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            if (isRouteMode) "約 ${totalMeters}m / ${walkMinutes}分 ・ ${poi.note}"
                            else "${poi.note}（點一下定位）",
                            fontSize = 12.sp
                        )
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    if (isRouteMode) {
                        OutlinedButton(onClick = { closeRouteMode() }) {
                            Text("結束導航")
                        }
                    } else {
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

private fun buildConditionPreferredSegments(
    origin: LatLngPoint,
    destination: PoiItem,
    fallbackRoutePoints: List<LatLngPoint>,
    fallbackSegments: List<RouteSegment>,
    roadSegments: List<RouteSegment>,
    avoidStairs: Boolean,
    gentleSlope: Boolean
): List<RouteSegment> {
    val baseSegments = when {
        fallbackSegments.isNotEmpty() -> fallbackSegments
        fallbackRoutePoints.size >= 2 -> listOf(
            RouteSegment(
                id = "base_route",
                kind = SegmentKind.OTHER,
                points = fallbackRoutePoints,
                hasStairs = true,
                isGentleSlope = false
            )
        )
        else -> return emptyList()
    }

    if (!avoidStairs && !gentleSlope) {
        return baseSegments
    }

    fun matchesCondition(seg: RouteSegment): Boolean {
        val rc = classifyRoad(seg)
        return when {
            avoidStairs && gentleSlope -> rc == RoadClass.BOTH
            avoidStairs -> rc == RoadClass.STAIR_FREE_ONLY || rc == RoadClass.BOTH
            gentleSlope -> rc == RoadClass.GENTLE_ONLY || rc == RoadClass.BOTH
            else -> true
        }
    }

    if (baseSegments.all(::matchesCondition)) {
        return baseSegments
    }

    val candidates = roadSegments.filter { it.points.size >= 2 && matchesCondition(it) }
    if (candidates.isEmpty()) {
        return baseSegments
    }

    val patched = baseSegments.map { seg ->
        if (matchesCondition(seg)) {
            seg
        } else {
            val mid = seg.points[seg.points.size / 2]
            val detour = candidates.minByOrNull { cand ->
                val cMid = cand.points[cand.points.size / 2]
                hypot(cMid.lat - mid.lat, cMid.lng - mid.lng)
            }
            if (detour != null) {
                val detourDist = hypot(
                    detour.points[detour.points.size / 2].lat - mid.lat,
                    detour.points[detour.points.size / 2].lng - mid.lng
                )
                if (detourDist < 0.0025) detour else seg
            } else {
                seg
            }
        }
    }

    val connectedEnough = patched.zipWithNext().count { (a, b) ->
        hypot(a.points.last().lat - b.points.first().lat, a.points.last().lng - b.points.first().lng) < 0.003
    }
    return if (patched.size <= 1 || connectedEnough >= (patched.size - 1) / 2) {
        patched
    } else {
        baseSegments
    }
}

private suspend fun fetchViewportAccessiblePois(
    box: BoundingBox,
    category: PoiCategory
): Pair<List<PoiItem>, String?> = withContext(Dispatchers.IO) {
    val s = box.latSouth
    val w = box.lonWest
    val n = box.latNorth
    val e = box.lonEast

    val filterExpr = when (category) {
        PoiCategory.PARK -> """
            (
              nwr["leisure"="park"]["wheelchair"="yes"]($s,$w,$n,$e);
              nwr["leisure"="park"]($s,$w,$n,$e);
            )
        """.trimIndent()
        PoiCategory.TOILET -> """
            (
              nwr["amenity"="toilets"]["wheelchair"="yes"]($s,$w,$n,$e);
              nwr["toilets:wheelchair"="yes"]($s,$w,$n,$e);
            )
        """.trimIndent()
        PoiCategory.BUS -> """
            (
              node["highway"="bus_stop"]["wheelchair"="yes"]($s,$w,$n,$e);
              node["highway"="bus_stop"]($s,$w,$n,$e);
            )
        """.trimIndent()
        PoiCategory.SHOP -> """
            (
              nwr["shop"]["wheelchair"="yes"]($s,$w,$n,$e);
              nwr["amenity"="cafe"]["wheelchair"="yes"]($s,$w,$n,$e);
            )
        """.trimIndent()
        PoiCategory.MEDICAL -> """
            (
              nwr["amenity"~"hospital|clinic|doctors|pharmacy"]["wheelchair"="yes"]($s,$w,$n,$e);
              nwr["amenity"~"hospital|clinic|pharmacy"]($s,$w,$n,$e);
            )
        """.trimIndent()
        PoiCategory.ELEVATOR -> """
            (
              nwr["highway"="elevator"]($s,$w,$n,$e);
              nwr["entrance"="yes"]["wheelchair"="yes"]($s,$w,$n,$e);
            )
        """.trimIndent()
    }

    val query = """
        [out:json][timeout:10];
        $filterExpr;
        out center 40;
    """.trimIndent()

    val bodyEncoded = "data=" + URLEncoder.encode(query, "UTF-8")
    val conn = (URL("https://overpass-api.de/api/interpreter").openConnection() as HttpURLConnection).apply {
        requestMethod = "POST"
        doOutput = true
        connectTimeout = 9000
        readTimeout = 9000
        setRequestProperty("User-Agent", "GoFree-AndroidNav/1.0")
        setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
    }

    try {
        conn.outputStream.use { it.write(bodyEncoded.toByteArray(Charsets.UTF_8)) }
        val code = conn.responseCode
        if (code !in 200..299) {
            return@withContext emptyList<PoiItem>() to "外部無障礙查詢失敗（HTTP $code）"
        }
        val response = conn.inputStream.bufferedReader().use { it.readText() }
        val elements = JSONObject(response).optJSONArray("elements") ?: return@withContext emptyList<PoiItem>() to null

        val items = (0 until elements.length()).mapNotNull { i ->
            val el = elements.optJSONObject(i) ?: return@mapNotNull null
            val center = el.optJSONObject("center")
            val lat = el.optDouble("lat", Double.NaN).takeIf { !it.isNaN() }
                ?: center?.optDouble("lat", Double.NaN)?.takeIf { !it.isNaN() }
                ?: return@mapNotNull null
            val lon = el.optDouble("lon", Double.NaN).takeIf { !it.isNaN() }
                ?: center?.optDouble("lon", Double.NaN)?.takeIf { !it.isNaN() }
                ?: return@mapNotNull null

            val tags = el.optJSONObject("tags")
            val name = tags?.optString("name")?.takeIf { it.isNotBlank() }
                ?: tags?.optString("name:zh")?.takeIf { it.isNotBlank() }
                ?: when (category) {
                    PoiCategory.TOILET -> "無障礙廁所"
                    PoiCategory.BUS -> "公車站"
                    PoiCategory.PARK -> "公園"
                    PoiCategory.SHOP -> "無障礙店家"
                    PoiCategory.MEDICAL -> "醫療場所"
                    PoiCategory.ELEVATOR -> "電梯／無障礙出入口"
                }
            val wcTag = tags?.optString("wheelchair")?.ifBlank { null }
                ?: tags?.optString("toilets:wheelchair")?.ifBlank { null }
                ?: "未標示"

            PoiItem(
                id = "overpass_${el.optString("type")}_${el.optLong("id", i.toLong())}",
                title = name,
                note = "外部無障礙查詢（wheelchair: $wcTag）",
                imageName = "",
                lat = lat,
                lng = lon
            )
        }
        items to null
    } catch (_: Exception) {
        emptyList<PoiItem>() to "外部無障礙查詢逾時或失敗"
    } finally {
        conn.disconnect()
    }
}

private fun classifyRoad(seg: RouteSegment): RoadClass {
    val stairFree = !seg.hasStairs
    val gentle = seg.isGentleSlope || seg.kind == SegmentKind.GENTLE_SLOPE
    return when {
        stairFree && gentle -> RoadClass.BOTH
        stairFree -> RoadClass.STAIR_FREE_ONLY
        gentle -> RoadClass.GENTLE_ONLY
        else -> RoadClass.NORMAL
    }
}

private fun roadClassColor(roadClass: RoadClass, alpha: Int): Int {
    val base = when (roadClass) {
        RoadClass.STAIR_FREE_ONLY -> Color.parseColor("#1565C0")
        RoadClass.GENTLE_ONLY -> Color.parseColor("#2E7D32")
        RoadClass.BOTH -> Color.parseColor("#EF6C00")
        RoadClass.NORMAL -> Color.parseColor("#9E9E9E")
    }
    return Color.argb(alpha, Color.red(base), Color.green(base), Color.blue(base))
}

private suspend fun searchExternalPois(
    query: String
): Pair<List<PoiItem>, String?> = withContext(Dispatchers.IO) {
    val encoded = URLEncoder.encode(query, "UTF-8")

    val nominatimUrl =
        "https://nominatim.openstreetmap.org/search?q=$encoded&format=json&limit=10&addressdetails=0&countrycodes=tw"
    val nominatimConn = (URL(nominatimUrl).openConnection() as HttpURLConnection).apply {
        requestMethod = "GET"
        connectTimeout = 8000
        readTimeout = 8000
        setRequestProperty("User-Agent", "GoFree-AndroidNav/1.0 (https://example.invalid/gofree)")
        setRequestProperty("Referer", "https://example.invalid/gofree")
        setRequestProperty("Accept-Language", "zh-TW,zh,ja,en")
    }

    var nominatimCode = -1
    try {
        nominatimCode = nominatimConn.responseCode
        if (nominatimCode in 200..299) {
            val body = nominatimConn.inputStream.bufferedReader().use { it.readText() }
            val arr = JSONArray(body)
            val items = (0 until arr.length()).mapNotNull { i ->
                val obj = arr.optJSONObject(i) ?: return@mapNotNull null
                val lat = obj.optString("lat").toDoubleOrNull() ?: return@mapNotNull null
                val lon = obj.optString("lon").toDoubleOrNull() ?: return@mapNotNull null
                val displayName = obj.optString("display_name").ifBlank { query }
                val shortTitle = displayName.substringBefore(",").trim().ifBlank { query }
                PoiItem(
                    id = "osm_search_${obj.optLong("place_id", i.toLong())}",
                    title = shortTitle,
                    note = "外部搜尋結果（無障礙狀態：unknown）",
                    imageName = "",
                    lat = lat,
                    lng = lon
                )
            }
            return@withContext items to null
        }
    } catch (_: Exception) {
    } finally {
        nominatimConn.disconnect()
    }

    val photonUrl = "https://photon.komoot.io/api/?q=$encoded&limit=10&lang=default"
    val photonConn = (URL(photonUrl).openConnection() as HttpURLConnection).apply {
        requestMethod = "GET"
        connectTimeout = 8000
        readTimeout = 8000
        setRequestProperty("User-Agent", "GoFree-AndroidNav/1.0")
    }

    try {
        val code = photonConn.responseCode
        if (code !in 200..299) {
            val reason = if (nominatimCode != -1) "Nominatim $nominatimCode / Photon $code" else "HTTP $code"
            return@withContext emptyList<PoiItem>() to "外部搜尋失敗（$reason）"
        }
        val body = photonConn.inputStream.bufferedReader().use { it.readText() }
        val root = JSONObject(body)
        val features = root.optJSONArray("features") ?: return@withContext emptyList<PoiItem>() to null

        val items = (0 until features.length()).mapNotNull { i ->
            val feat = features.optJSONObject(i) ?: return@mapNotNull null
            val geom = feat.optJSONObject("geometry") ?: return@mapNotNull null
            val coords = geom.optJSONArray("coordinates") ?: return@mapNotNull null
            if (coords.length() < 2) return@mapNotNull null
            val lon = coords.optDouble(0, Double.NaN)
            val lat = coords.optDouble(1, Double.NaN)
            if (lat.isNaN() || lon.isNaN()) return@mapNotNull null

            val props = feat.optJSONObject("properties")
            val name = props?.optString("name")?.takeIf { it.isNotBlank() }
                ?: props?.optString("street")?.takeIf { it.isNotBlank() }
                ?: query
            val osmId = props?.optLong("osm_id", i.toLong()) ?: i.toLong()

            PoiItem(
                id = "photon_search_${osmId}_$i",
                title = name,
                note = "外部搜尋結果（無障礙狀態：unknown）",
                imageName = "",
                lat = lat,
                lng = lon
            )
        }
        items to null
    } catch (_: Exception) {
        val reason = if (nominatimCode != -1) "Nominatim $nominatimCode" else "網路異常"
        emptyList<PoiItem>() to "外部搜尋失敗（$reason）"
    } finally {
        photonConn.disconnect()
    }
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

private fun createAvatarLocationDrawable(context: Context, avatarUri: Uri?): BitmapDrawable {
    if (avatarUri == null) return createBlueLocationDrawable(context)

    val sourceBitmap = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val source = ImageDecoder.createSource(context.contentResolver, avatarUri)
            ImageDecoder.decodeBitmap(source) { decoder, _, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                decoder.isMutableRequired = true
            }
        } else {
            @Suppress("DEPRECATION")
            context.contentResolver.openInputStream(avatarUri)?.use { stream ->
                BitmapFactory.decodeStream(stream)
            }
        }
    }.getOrNull() ?: return createBlueLocationDrawable(context)

    val size = 84
    val borderWidth = 6f
    val output = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(output)

    val srcSize = min(sourceBitmap.width, sourceBitmap.height)
    val srcLeft = (sourceBitmap.width - srcSize) / 2
    val srcTop = (sourceBitmap.height - srcSize) / 2
    val srcRect = Rect(srcLeft, srcTop, srcLeft + srcSize, srcTop + srcSize)

    val innerInset = borderWidth
    val dstRect = RectF(innerInset, innerInset, size - innerInset, size - innerInset)

    val maskPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    canvas.drawOval(dstRect, maskPaint)
    maskPaint.xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_IN)
    canvas.drawBitmap(sourceBitmap, srcRect, dstRect, maskPaint)
    maskPaint.xfermode = null

    val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.STROKE
        strokeWidth = borderWidth
    }
    val radius = (size - borderWidth) / 2f
    canvas.drawCircle(size / 2f, size / 2f, radius, borderPaint)

    return BitmapDrawable(context.resources, output)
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