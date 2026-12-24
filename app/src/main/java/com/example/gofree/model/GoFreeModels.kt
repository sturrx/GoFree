package com.example.gofree.model

data class LatLngPoint(val lat: Double, val lng: Double)

data class RouteData(
    val id: String,
    val name: String,
    val avoidStairs: Boolean,
    val gentleSlope: Boolean,
    val points: List<LatLngPoint>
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
    val cards: List<FlashCardItem>
)