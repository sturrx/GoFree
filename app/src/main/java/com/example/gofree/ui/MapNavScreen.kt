package com.example.gofree.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import org.osmdroid.config.Configuration
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Polyline
import com.example.gofree.model.PoiItem
import com.example.gofree.model.RouteData

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MapNavScreen(
    routes: List<RouteData>,
    pois: List<PoiItem>,
    onSpeak: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var avoidStairs by remember { mutableStateOf(true) }
    var gentleSlope by remember { mutableStateOf(true) }
    var selectedPoi by remember { mutableStateOf<PoiItem?>(null) }

    val defaultTarget = remember(routes, pois) {
        routes.firstOrNull()?.points?.firstOrNull()?.let { GeoPoint(it.lat, it.lng) }
            ?: pois.firstOrNull()?.let { GeoPoint(it.lat, it.lng) }
            ?: GeoPoint(24.2267, 120.5771)
    }

    val filteredRoutes = remember(routes, avoidStairs, gentleSlope) {
        val matched = routes.filter { route ->
            (!avoidStairs || route.avoidStairs) && (!gentleSlope || route.gentleSlope)
        }
        matched.ifEmpty { routes }
    }

    LaunchedEffect(Unit) {
        Configuration.getInstance().userAgentValue = context.packageName
    }

    Column(modifier = modifier.fillMaxSize().padding(16.dp)) {
        Text(
            text = "無障礙路線導航（GoFree / OSM）",
            fontSize = 18.sp,
            fontWeight = FontWeight.Bold
        )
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
        }

        Spacer(modifier = Modifier.height(12.dp))

        Card(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
        ) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    MapView(ctx).apply {
                        setTileSource(TileSourceFactory.MAPNIK)
                        setMultiTouchControls(true)
                        controller.setZoom(17.0)
                        controller.setCenter(defaultTarget)
                    }
                },
                update = { mapView ->
                    mapView.overlays.clear()

                    filteredRoutes.forEachIndexed { index, route ->
                        val pts = route.points.map { GeoPoint(it.lat, it.lng) }
                        if (pts.size >= 2) {
                            val polyline = Polyline().apply {
                                setPoints(pts)
                                outlinePaint.color = if (index == 0) 0xFF1565C0.toInt() else 0xFF2E7D32.toInt()
                                outlinePaint.strokeWidth = 12f
                            }
                            mapView.overlays.add(polyline)
                        }
                    }

                    pois.forEach { poi ->
                        val marker = Marker(mapView).apply {
                            position = GeoPoint(poi.lat, poi.lng)
                            title = poi.title
                            snippet = poi.note
                            setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM)
                            setOnMarkerClickListener { _, _ ->
                                selectedPoi = poi
                                showInfoWindow()
                                true
                            }
                        }
                        mapView.overlays.add(marker)
                    }

                    mapView.invalidate()
                }
            )
        }

        Spacer(modifier = Modifier.height(10.dp))

        val activePoi = selectedPoi ?: pois.firstOrNull()
        activePoi?.let { poi ->
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween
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
        ModalBottomSheet(onDismissRequest = { selectedPoi = null }) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 12.dp)
            ) {
                Text(poi.title, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                Spacer(modifier = Modifier.height(6.dp))
                Text(poi.note, fontSize = 15.sp)
                if (poi.imageName.isNotBlank()) {
                    Spacer(modifier = Modifier.height(6.dp))
                    Text("實景素材代號：${poi.imageName}", fontSize = 12.sp)
                }
                Spacer(modifier = Modifier.height(14.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { onSpeak("${poi.title}。${poi.note}") }) {
                        Text("語音播報")
                    }
                    OutlinedButton(onClick = { selectedPoi = null }) {
                        Text("關閉")
                    }
                }
                Spacer(modifier = Modifier.height(16.dp))
            }
        }
    }
}