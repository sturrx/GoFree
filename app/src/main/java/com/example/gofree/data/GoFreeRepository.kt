package com.example.gofree.data

import android.content.Context
import com.example.gofree.model.FlashCardItem
import com.example.gofree.model.GoFreeBundle
import com.example.gofree.model.LatLngPoint
import com.example.gofree.model.PoiItem
import com.example.gofree.model.RouteData
import com.example.gofree.model.RouteSegment
import com.example.gofree.model.SegmentKind
import org.json.JSONArray
import org.json.JSONObject

object GoFreeRepository {
    fun load(context: Context): GoFreeBundle {
        val raw = context.assets.open("gofree_data.json").bufferedReader().use { it.readText() }
        val root = JSONObject(raw)

        val routesArr = root.getJSONArray("routes")
        val routes = (0 until routesArr.length()).map { i ->
            val obj = routesArr.getJSONObject(i)
            val pts = parsePoints(obj.getJSONArray("points"))
            val segments = obj.optJSONArray("segments")?.let { parseSegments(it) } ?: emptyList()

            RouteData(
                id = obj.getString("id"),
                name = obj.getString("name"),
                avoidStairs = obj.optBoolean("avoidStairs", true),
                gentleSlope = obj.optBoolean("gentleSlope", true),
                points = pts,
                segments = segments
            )
        }

        val poisArr = root.getJSONArray("pois")
        val pois = (0 until poisArr.length()).map { i ->
            val obj = poisArr.getJSONObject(i)
            PoiItem(
                id = obj.getString("id"),
                title = obj.getString("title"),
                note = obj.getString("note"),
                imageName = obj.optString("imageName", ""),
                lat = obj.getDouble("lat"),
                lng = obj.getDouble("lng")
            )
        }

        val cardsArr = root.getJSONArray("cards")
        val cards = (0 until cardsArr.length()).map { i ->
            val obj = cardsArr.getJSONObject(i)
            FlashCardItem(
                id = obj.getString("id"),
                category = obj.getString("category"),
                label = obj.getString("label"),
                spokenText = obj.getString("spokenText")
            )
        }

        val roadSegments = root.optJSONArray("roadSegments")?.let { parseSegments(it) } ?: emptyList()

        return GoFreeBundle(
            routes = routes,
            pois = pois,
            cards = cards,
            roadSegments = roadSegments
        )
    }

    private fun parsePoints(ptsArr: JSONArray): List<LatLngPoint> {
        return (0 until ptsArr.length()).map { j ->
            val p = ptsArr.getJSONObject(j)
            LatLngPoint(p.getDouble("lat"), p.getDouble("lng"))
        }
    }

    private fun parseSegments(segArr: JSONArray): List<RouteSegment> {
        return (0 until segArr.length()).mapNotNull { i ->
            val obj = segArr.optJSONObject(i) ?: return@mapNotNull null
            val ptsArr = obj.optJSONArray("points") ?: return@mapNotNull null
            val pts = parsePoints(ptsArr)
            if (pts.size < 2) return@mapNotNull null

            val hasStairs = obj.optBoolean("hasStairs", false)
            val isGentleSlope = obj.optBoolean("isGentleSlope", false)
            val kind = parseSegmentKind(
                rawKind = obj.optString("kind", ""),
                hasStairs = hasStairs,
                isGentleSlope = isGentleSlope
            )

            RouteSegment(
                id = obj.optString("id", "seg_$i"),
                kind = kind,
                points = pts,
                hasStairs = hasStairs,
                isGentleSlope = isGentleSlope
            )
        }
    }

    private fun parseSegmentKind(
        rawKind: String,
        hasStairs: Boolean,
        isGentleSlope: Boolean
    ): SegmentKind {
        return when (rawKind.uppercase()) {
            "STAIR_FREE" -> SegmentKind.STAIR_FREE
            "GENTLE_SLOPE" -> SegmentKind.GENTLE_SLOPE
            "OTHER" -> SegmentKind.OTHER
            else -> when {
                isGentleSlope && !hasStairs -> SegmentKind.GENTLE_SLOPE
                !hasStairs -> SegmentKind.STAIR_FREE
                else -> SegmentKind.OTHER
            }
        }
    }
}