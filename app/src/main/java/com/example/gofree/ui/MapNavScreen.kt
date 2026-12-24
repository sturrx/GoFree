package com.example.gofree.ui

import android.annotation.SuppressLint
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.google.android.gms.maps.model.CameraPosition
import com.google.android.gms.maps.model.LatLng
import com.google.maps.android.compose.*
import com.example.gofree.model.PoiItem
import com.example.gofree.model.RouteData

@SuppressLint("UnrememberedMutableState")
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MapNavScreen(
    routes: List<RouteData>,
    pois: List<PoiItem>,
    onSpeak: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    var avoidStairs by remember { mutableStateOf(true) }
    var gentleSlope by remember { mutableStateOf(true) }
    var selectedPoi by remember { mutableStateOf<PoiItem?>(null) }

    val defaultTarget = remember(routes, pois) {
        routes.firstOrNull()?.points?.firstOrNull()?.let { LatLng(it.lat, it.lng) }
            ?: pois.firstOrNull()?.let { LatLng(it.lat, it.lng) }
            ?: LatLng(24.2267, 120.5771)
    }

    val cameraPositionState = rememberCameraPositionState {
        position = CameraPosition.fromLatLngZoom(defaultTarget, 17f)
    }

    val filteredRoutes = remember(routes, avoidStairs, gentleSlope) {
        val matched = routes.filter { route ->
            (!avoidStairs || route.avoidStairs) && (!gentleSlope || route.gentleSlope)
        }
        matched.ifEmpty { routes }
    }

    Column(modifier = modifier.fillMaxSize().padding(16.dp)) {
        Text(
            text = "無障礙路線導航（GoFree）",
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
            GoogleMap(
                modifier = Modifier.fillMaxSize(),
                cameraPositionState = cameraPositionState,
                uiSettings = MapUiSettings(zoomControlsEnabled = true)
            ) {
                filteredRoutes.forEachIndexed { index, route ->
                    val latLngs = route.points.map { LatLng(it.lat, it.lng) }
                    if (latLngs.size >= 2) {
                        Polyline(
                            points = latLngs,
                            color = if (index == 0) Color(0xFF1565C0) else Color(0xFF2E7D32),
                            width = 14f
                        )
                    }
                }

                pois.forEach { poi ->
                    val pos = LatLng(poi.lat, poi.lng)
                    Marker(
                        state = MarkerState(position = pos),
                        title = poi.title,
                        snippet = poi.note,
                        onClick = {
                            selectedPoi = poi
                            false
                        }
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        // 選択中POI（なければ先頭POI）の簡易案内バー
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