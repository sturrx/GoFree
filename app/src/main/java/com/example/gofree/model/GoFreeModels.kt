package com.example.gofree.model

data class LatLngPoint(val lat: Double, val lng: Double)

enum class SegmentKind {
    STAIR_FREE,
    GENTLE_SLOPE,
    OTHER
}

data class RouteSegment(
    val id: String,
    val kind: SegmentKind,
    val points: List<LatLngPoint>,
    val hasStairs: Boolean = false,
    val isGentleSlope: Boolean = false
)

data class RouteData(
    val id: String,
    val name: String,
    val avoidStairs: Boolean,
    val gentleSlope: Boolean,
    val points: List<LatLngPoint>,
    val segments: List<RouteSegment> = emptyList()
)

data class PoiItem(
    val id: String,
    val title: String,
    val note: String,
    val imageName: String,
    val lat: Double,
    val lng: Double
)

data class FlashCardItem(
    val id: String,
    val category: String,
    val label: String,
    val spokenText: String
)

data class GoFreeBundle(
    val routes: List<RouteData>,
    val pois: List<PoiItem>,
    val cards: List<FlashCardItem>,
    val roadSegments: List<RouteSegment> = emptyList()
)