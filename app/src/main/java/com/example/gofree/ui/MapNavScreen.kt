package com.example.gofree.ui

import android.content.Context
import android.graphics.Color
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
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
import com.example.gofree.model.LatLngPoint
import com.example.gofree.model.PoiItem
import com.example.gofree.model.RouteData
import org.osmdroid.config.Configuration
import org.osmdroid.tileprovider.tilesource.OnlineTileSourceBase
import org.osmdroid.util.BoundingBox
import org.osmdroid.util.GeoPoint
import org.osmdroid.util.MapTileIndex
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Polyline
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MapNavScreen(
    routes: List<RouteData>,
    pois: List<PoiItem>,
    onSpeak: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    var avoidStairs by remember { mutableStateOf(true) }
    var gentleSlope by remember { mutableStateOf(true) }
    var showAllRoutes by remember { mutableStateOf(false) }
    var selectedPoi by remember { mutableStateOf<PoiItem?>(null) }
    var mapViewRef by remember { mutableStateOf<MapView?>(null) }
    var hasFittedOnce by remember { mutableStateOf(false) }

    val matchedRoutes = remember(routes, avoidStairs, gentleSlope) {
        routes.filter { route ->
            (!avoidStairs || route.avoidStairs) && (!gentleSlope || route.gentleSlope)
        }
    }
    val displayedRoutes = if (showAllRoutes || matchedRoutes.isEmpty()) routes else matchedRoutes
    val primaryRoute = displayedRoutes.firstOrNull()

    val totalMeters = remember(primaryRoute) {
        primaryRoute?.let { estimateRouteMeters(it.points) } ?: 0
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

    DisposableEffect(lifecycleOwner, mapViewRef) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> mapViewRef?.onResume()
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
            .padding(16.dp)
    ) {
        Text("無障礙路線導航（GoFree）", fontSize = 18.sp, fontWeight = FontWeight.Bold)
        Spacer(modifier = Modifier.height(8.dp))

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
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
            FilterChip(
                selected = showAllRoutes,
                onClick = { showAllRoutes = !showAllRoutes },
                label = { Text("全部路線") }
            )
        }

        if (!showAllRoutes && matchedRoutes.isEmpty() && routes.isNotEmpty()) {
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = "目前條件無完全符合的路線，已改顯示全部路線。",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.error
            )
        }

        Spacer(modifier = Modifier.height(8.dp))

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
                    Text(primaryRoute?.name ?: "尚未載入路線", fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                    Text("符合 ${matchedRoutes.size}/${routes.size} 條 ・ 設施 ${pois.size} 處", fontSize = 12.sp)
                }
                if (totalMeters > 0) {
                    Text("約 ${totalMeters}m / ${walkMinutes}分", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                }
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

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
                            mapViewRef = this
                        }
                    },
                    update = { mapView ->
                        mapViewRef = mapView
                        mapView.overlays.clear()

                        val allPoints = mutableListOf<GeoPoint>()

                        displayedRoutes.forEachIndexed { index, route ->
                            val pts = route.points.map { GeoPoint(it.lat, it.lng) }
                            allPoints.addAll(pts)
                            if (pts.size >= 2) {
                                mapView.overlays.add(
                                    Polyline().apply {
                                        setPoints(pts)
                                        outlinePaint.color = if (index == 0) Color.parseColor("#1565C0") else Color.parseColor("#2E7D32")
                                        outlinePaint.strokeWidth = if (index == 0) 18f else 12f
                                    }
                                )
                            }
                        }

                        primaryRoute?.points?.firstOrNull()?.let { start ->
                            val startGeo = GeoPoint(start.lat, start.lng)
                            allPoints.add(startGeo)
                            mapView.overlays.add(
                                Marker(mapView).apply {
                                    position = startGeo
                                    title = "起點"
                                    snippet = "無障礙路線起點"
                                    setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
                                }
                            )
                        }

                        pois.forEach { poi ->
                            val poiGeo = GeoPoint(poi.lat, poi.lng)
                            allPoints.add(poiGeo)
                            mapView.overlays.add(
                                Marker(mapView).apply {
                                    position = poiGeo
                                    title = poi.title
                                    snippet = poi.note
                                    setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM)
                                    setOnMarkerClickListener { _, _ ->
                                        selectedPoi = poi
                                        showInfoWindow()
                                        true
                                    }
                                }
                            )
                        }

                        if (!hasFittedOnce && allPoints.isNotEmpty()) {
                            hasFittedOnce = true
                            mapView.post {
                                if (allPoints.size >= 2) {
                                    mapView.zoomToBoundingBox(BoundingBox.fromGeoPoints(allPoints), true, 120)
                                } else {
                                    mapView.controller.setZoom(17.5)
                                    mapView.controller.setCenter(allPoints.first())
                                }
                            }
                        }

                        mapView.invalidate()
                    }
                )

                Row(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(10.dp)
                        .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.92f), RoundedCornerShape(8.dp))
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    LegendDot(Color.parseColor("#1565C0"), "主路線")
                    LegendDot(Color.parseColor("#2E7D32"), "備選")
                }

                SmallFloatingActionButton(
                    onClick = {
                        val mapView = mapViewRef ?: return@SmallFloatingActionButton
                        val pts = buildList {
                            displayedRoutes.forEach { r -> r.points.forEach { add(GeoPoint(it.lat, it.lng)) } }
                            pois.forEach { add(GeoPoint(it.lat, it.lng)) }
                        }
                        if (pts.size >= 2) {
                            mapView.zoomToBoundingBox(BoundingBox.fromGeoPoints(pts), true, 120)
                        }
                    },
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(12.dp)
                ) {
                    Text("置中", fontSize = 11.sp)
                }
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        (selectedPoi ?: pois.firstOrNull())?.let { poi ->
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
                        Text(poi.note, fontSize = 13.sp)
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Button(onClick = { onSpeak("${poi.title}。${poi.note}") }) {
                        Text("語音播報")
                    }
                }
            }
        }
    }

    selectedPoi?.let { poi ->
        val drawableId = remember(poi.imageName) {
            if (poi.imageName.isBlank()) 0
            else context.resources.getIdentifier(poi.imageName, "drawable", context.packageName)
        }
        val hasDrawable = drawableId != 0 && ContextCompat.getDrawable(context, drawableId) != null

        ModalBottomSheet(onDismissRequest = { selectedPoi = null }) {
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
                        .height(120.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Text(
                            text = if (hasDrawable) "實景素材已就緒：${poi.imageName}" else "尚未放入實景圖（代號：${poi.imageName}）",
                            fontSize = 13.sp
                        )
                    }
                }
                Spacer(modifier = Modifier.height(14.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { onSpeak("${poi.title}。${poi.note}") }) { Text("語音播報") }
                    OutlinedButton(onClick = { selectedPoi = null }) { Text("關閉") }
                }
                Spacer(modifier = Modifier.height(16.dp))
            }
        }
    }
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

private fun estimateRouteMeters(points: List<LatLngPoint>): Int {
    if (points.size < 2) return 0
    var sum = 0.0
    for (i in 0 until points.lastIndex) {
        val a = points[i]
        val b = points[i + 1]
        val r = 6371000.0
        val dLat = Math.toRadians(b.lat - a.lat)
        val dLng = Math.toRadians(b.lng - a.lng)
        val h = sin(dLat / 2).pow(2) +
                cos(Math.toRadians(a.lat)) * cos(Math.toRadians(b.lat)) * sin(dLng / 2).pow(2)
        sum += 2 * r * atan2(sqrt(h), sqrt(1 - h))
    }
    return sum.toInt()
}