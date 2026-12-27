package com.example.gofree.data

import com.example.gofree.model.LatLngPoint
import com.example.gofree.model.PoiItem
import com.example.gofree.model.RouteData
import com.example.gofree.model.RouteSegment
import com.example.gofree.model.SegmentKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.PriorityQueue
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToLong
import kotlin.math.sin
import kotlin.math.sqrt

data class PlannedRouteResult(
    val route: RouteData,
    val segments: List<RouteSegment>,
    val usedRealtimeObstacles: Boolean,
    val avoidedStepsCount: Int,
    val usedFallbackSegments: Boolean,
    val isFallbackStraightLine: Boolean
)

private data class GraphEdge(
    val to: Long,
    val meters: Double,
    val segment: RouteSegment,
    val a: LatLngPoint,
    val b: LatLngPoint
)

object RoutePlanner {

    val DEFAULT_START = LatLngPoint(lat = 24.1323438, lng = 120.6532032)

    suspend fun fetchAccessibleWalkingRoute(
        start: LatLngPoint,
        destination: PoiItem,
        avoidStairs: Boolean,
        gentleSlope: Boolean,
        roadSegments: List<RouteSegment> = emptyList()
    ): PlannedRouteResult = withContext(Dispatchers.IO) {
        val end = LatLngPoint(destination.lat, destination.lng)
        val directMeters = max(1.0, distanceMeters(start, end))

        val stepPoints = runCatching { fetchNearbyStepPoints(start, end) }.getOrNull()
        val realtimeOk = stepPoints != null
        val steps = stepPoints.orEmpty()

        val graphResult = if (roadSegments.isNotEmpty()) {
            planFromRoadSegments(
                start = start,
                end = end,
                segments = roadSegments,
                steps = steps,
                avoidStairs = avoidStairs,
                gentleSlope = gentleSlope
            )
        } else {
            null
        }

        if (graphResult != null) {
            val (trimmedSegments, usedFallbackSegs) = graphResult
            val allPts = flattenSegmentsOnly(trimmedSegments)
            val graphMeters = estimateMeters(allPts).toDouble()

            // グラフが断片化して極端な大回り（直線の2.5倍超）になる場合は OSRM へ逃がす
            val isAbsurdDetour = directMeters > 80.0 && graphMeters > directMeters * 2.5
            if (!isAbsurdDetour) {
                val nearSteps = countPointsNearSteps(allPts, steps, thresholdMeters = 25.0)
                val route = RouteData(
                    id = "route_graph_${destination.id}",
                    name = buildRouteLabel(
                        destTitle = destination.title,
                        avoidStairs = avoidStairs,
                        gentleSlope = gentleSlope,
                        isFallback = false,
                        usedFallbackSegments = usedFallbackSegs
                    ),
                    avoidStairs = avoidStairs,
                    gentleSlope = gentleSlope,
                    points = allPts,
                    segments = trimmedSegments
                )
                return@withContext PlannedRouteResult(
                    route = route,
                    segments = trimmedSegments,
                    usedRealtimeObstacles = realtimeOk,
                    avoidedStepsCount = nearSteps,
                    usedFallbackSegments = usedFallbackSegs,
                    isFallbackStraightLine = false
                )
            }
        }

        val candidates = runCatching { requestOsrmCandidates(start, end) }
            .getOrDefault(emptyList())

        if (candidates.isEmpty()) {
            val seg = RouteSegment(
                id = "fallback_line_${destination.id}",
                kind = SegmentKind.OTHER,
                points = listOf(start, end),
                hasStairs = false,
                isGentleSlope = false
            )
            val fallbackRoute = RouteData(
                id = "route_fallback_${destination.id}",
                name = buildRouteLabel(destination.title, avoidStairs, gentleSlope, isFallback = true),
                avoidStairs = avoidStairs,
                gentleSlope = gentleSlope,
                points = listOf(start, end),
                segments = listOf(seg)
            )
            return@withContext PlannedRouteResult(
                route = fallbackRoute,
                segments = listOf(seg),
                usedRealtimeObstacles = realtimeOk,
                avoidedStepsCount = 0,
                usedFallbackSegments = true,
                isFallbackStraightLine = true
            )
        }

        val scored = candidates.map { pts ->
            val meters = estimateMeters(pts)
            val nearSteps = countPointsNearSteps(pts, steps, thresholdMeters = 25.0)
            var score = meters.toDouble()
            if (avoidStairs) score += nearSteps * 180.0
            if (gentleSlope) score += meters * 0.05
            Triple(pts, score, nearSteps)
        }

        val best = scored.minByOrNull { it.second }!!
        val trimmedPts = trimPolylineBetween(best.first, start, end)
        val segmented = buildSegmentsFromPoints(
            points = trimmedPts,
            steps = steps,
            avoidStairs = avoidStairs,
            gentleSlope = gentleSlope
        )
        val usedFallbackSegs = segmented.any { it.kind == SegmentKind.OTHER }

        val chosenRoute = RouteData(
            id = "route_to_${destination.id}",
            name = buildRouteLabel(
                destTitle = destination.title,
                avoidStairs = avoidStairs,
                gentleSlope = gentleSlope,
                isFallback = false,
                usedFallbackSegments = usedFallbackSegs
            ),
            avoidStairs = avoidStairs,
            gentleSlope = gentleSlope,
            points = trimmedPts,
            segments = segmented
        )

        PlannedRouteResult(
            route = chosenRoute,
            segments = segmented,
            usedRealtimeObstacles = realtimeOk,
            avoidedStepsCount = best.third,
            usedFallbackSegments = usedFallbackSegs,
            isFallbackStraightLine = false
        )
    }

    private fun planFromRoadSegments(
        start: LatLngPoint,
        end: LatLngPoint,
        segments: List<RouteSegment>,
        steps: List<LatLngPoint>,
        avoidStairs: Boolean,
        gentleSlope: Boolean
    ): Pair<List<RouteSegment>, Boolean>? {
        val adj = HashMap<Long, MutableList<GraphEdge>>()
        val nodeCoords = HashMap<Long, LatLngPoint>()

        fun addDirectedEdge(fromPt: LatLngPoint, toPt: LatLngPoint, seg: RouteSegment) {
            val fromKey = quantizeKey(fromPt)
            val toKey = quantizeKey(toPt)
            if (fromKey == toKey) return
            nodeCoords.putIfAbsent(fromKey, fromPt)
            nodeCoords.putIfAbsent(toKey, toPt)
            val meters = max(1.0, distanceMeters(fromPt, toPt))
            adj.getOrPut(fromKey) { mutableListOf() }.add(GraphEdge(toKey, meters, seg, fromPt, toPt))
        }

        segments.forEach { seg ->
            if (seg.points.size < 2) return@forEach
            val enriched = if (seg.hasStairs || steps.none { distanceMeters(it, seg.points.first()) <= 20.0 }) {
                seg
            } else {
                seg.copy(hasStairs = true, kind = SegmentKind.OTHER)
            }
            for (i in 0 until enriched.points.lastIndex) {
                val a = enriched.points[i]
                val b = enriched.points[i + 1]
                addDirectedEdge(a, b, enriched)
                addDirectedEdge(b, a, enriched)
            }
        }

        if (nodeCoords.isEmpty()) return null

        val startNode = nodeCoords.keys.minByOrNull { distanceMeters(start, nodeCoords[it]!!) } ?: return null
        val endNode = nodeCoords.keys.minByOrNull { distanceMeters(end, nodeCoords[it]!!) } ?: return null

        if (distanceMeters(start, nodeCoords[startNode]!!) > 220.0 ||
            distanceMeters(end, nodeCoords[endNode]!!) > 220.0
        ) {
            return null
        }

        val strictEdges = dijkstraEdges(
            start = startNode,
            goal = endNode,
            adj = adj,
            allowFallbackEdges = false,
            avoidStairs = avoidStairs,
            gentleSlope = gentleSlope
        )
        val (chosenEdges, usedFallback) = if (strictEdges != null) {
            strictEdges to false
        } else {
            val relaxed = dijkstraEdges(
                start = startNode,
                goal = endNode,
                adj = adj,
                allowFallbackEdges = true,
                avoidStairs = avoidStairs,
                gentleSlope = gentleSlope
            ) ?: return null
            relaxed to relaxed.any { it.segment.kind == SegmentKind.OTHER }
        }

        if (chosenEdges.isEmpty()) return null

        val rawPts = mutableListOf<LatLngPoint>()
        chosenEdges.forEach { edge ->
            if (rawPts.isEmpty()) rawPts.add(edge.a)
            if (rawPts.lastOrNull() != edge.b) rawPts.add(edge.b)
        }
        val trimmedPts = trimPolylineBetween(rawPts, start, end)

        val trimmedSegments = rebuildSegmentsWithEdgeKinds(
            trimmedPoints = trimmedPts,
            edges = chosenEdges,
            steps = steps
        )
        return trimmedSegments to usedFallback
    }

    private fun dijkstraEdges(
        start: Long,
        goal: Long,
        adj: Map<Long, List<GraphEdge>>,
        allowFallbackEdges: Boolean,
        avoidStairs: Boolean,
        gentleSlope: Boolean
    ): List<GraphEdge>? {
        data class State(val node: Long, val cost: Double)

        val dist = HashMap<Long, Double>()
        val prevNode = HashMap<Long, Long>()
        val prevEdge = HashMap<Long, GraphEdge>()
        val pq = PriorityQueue<State>(compareBy { it.cost })

        dist[start] = 0.0
        pq.add(State(start, 0.0))

        while (pq.isNotEmpty()) {
            val cur = pq.poll()
            if (cur.cost > (dist[cur.node] ?: Double.POSITIVE_INFINITY)) continue
            if (cur.node == goal) break

            val edges = adj[cur.node].orEmpty()
            for (edge in edges) {
                val seg = edge.segment
                if (!allowFallbackEdges && avoidStairs && seg.hasStairs) continue

                val penalty = edgePenalty(seg, avoidStairs, gentleSlope)
                val nextCost = cur.cost + edge.meters * penalty
                if (nextCost < (dist[edge.to] ?: Double.POSITIVE_INFINITY)) {
                    dist[edge.to] = nextCost
                    prevNode[edge.to] = cur.node
                    prevEdge[edge.to] = edge
                    pq.add(State(edge.to, nextCost))
                }
            }
        }

        if (!prevNode.containsKey(goal) && start != goal) return null

        val result = ArrayDeque<GraphEdge>()
        var cur = goal
        while (cur != start) {
            val edge = prevEdge[cur] ?: return null
            result.addFirst(edge)
            cur = prevNode[cur] ?: return null
        }
        return result.toList()
    }

    private fun edgePenalty(
        seg: RouteSegment,
        avoidStairs: Boolean,
        gentleSlope: Boolean
    ): Double {
        var mult = 1.0
        if (avoidStairs && seg.hasStairs) mult += 8.0
        if (gentleSlope && !seg.isGentleSlope && seg.kind != SegmentKind.GENTLE_SLOPE) mult += 0.35
        return mult
    }

    private fun trimPolylineBetween(
        points: List<LatLngPoint>,
        start: LatLngPoint,
        end: LatLngPoint
    ): List<LatLngPoint> {
        if (points.size < 2) return listOf(start, end)

        var startIdx = 0
        var bestStartDist = Double.POSITIVE_INFINITY
        points.forEachIndexed { i, p ->
            val d = distanceMeters(p, start)
            if (d < bestStartDist) {
                bestStartDist = d
                startIdx = i
            }
        }

        var endIdx = points.lastIndex
        var bestEndDist = Double.POSITIVE_INFINITY
        points.forEachIndexed { i, p ->
            val d = distanceMeters(p, end)
            if (d < bestEndDist) {
                bestEndDist = d
                endIdx = i
            }
        }

        val slice = if (startIdx <= endIdx) {
            points.subList(startIdx, endIdx + 1)
        } else {
            points.subList(endIdx, startIdx + 1).reversed()
        }

        return buildList {
            add(start)
            slice.forEach { p ->
                if (distanceMeters(last(), p) > 1.5) add(p)
            }
            if (distanceMeters(last(), end) > 1.5) add(end)
        }
    }

    private fun rebuildSegmentsWithEdgeKinds(
        trimmedPoints: List<LatLngPoint>,
        edges: List<GraphEdge>,
        steps: List<LatLngPoint>
    ): List<RouteSegment> {
        if (trimmedPoints.size < 2) return emptyList()

        val result = mutableListOf<RouteSegment>()
        for (i in 0 until trimmedPoints.lastIndex) {
            val a = trimmedPoints[i]
            val b = trimmedPoints[i + 1]
            val mid = LatLngPoint((a.lat + b.lat) / 2.0, (a.lng + b.lng) / 2.0)

            val matchedEdge = edges.minByOrNull { e ->
                val eMid = LatLngPoint((e.a.lat + e.b.lat) / 2.0, (e.a.lng + e.b.lng) / 2.0)
                distanceMeters(mid, eMid)
            }
            val kind = matchedEdge?.segment?.kind ?: SegmentKind.STAIR_FREE
            val hasStairs = matchedEdge?.segment?.hasStairs
                ?: steps.any { distanceMeters(mid, it) <= 25.0 }
            val isGentle = kind == SegmentKind.GENTLE_SLOPE

            val seg = RouteSegment(
                id = "route_seg_$i",
                kind = kind,
                points = listOf(a, b),
                hasStairs = hasStairs,
                isGentleSlope = isGentle
            )
            val last = result.lastOrNull()
            if (last != null && last.kind == seg.kind) {
                result[result.lastIndex] = last.copy(points = last.points + b)
            } else {
                result.add(seg)
            }
        }
        return result
    }

    private fun flattenSegmentsOnly(segments: List<RouteSegment>): List<LatLngPoint> {
        val pts = mutableListOf<LatLngPoint>()
        segments.forEach { seg ->
            seg.points.forEach { p ->
                if (pts.lastOrNull() != p) pts.add(p)
            }
        }
        return pts
    }

    private fun buildSegmentsFromPoints(
        points: List<LatLngPoint>,
        steps: List<LatLngPoint>,
        avoidStairs: Boolean,
        gentleSlope: Boolean
    ): List<RouteSegment> {
        if (points.size < 2) return emptyList()

        val rawSegs = mutableListOf<RouteSegment>()
        for (i in 0 until points.lastIndex) {
            val a = points[i]
            val b = points[i + 1]
            val nearStep = steps.any { distanceMeters(a, it) <= 25.0 || distanceMeters(b, it) <= 25.0 }
            val kind = when {
                nearStep && avoidStairs -> SegmentKind.OTHER
                gentleSlope && !nearStep -> SegmentKind.GENTLE_SLOPE
                !nearStep -> SegmentKind.STAIR_FREE
                else -> SegmentKind.OTHER
            }
            val seg = RouteSegment(
                id = "seg_$i",
                kind = kind,
                points = listOf(a, b),
                hasStairs = nearStep,
                isGentleSlope = kind == SegmentKind.GENTLE_SLOPE
            )
            val last = rawSegs.lastOrNull()
            if (last != null && last.kind == seg.kind) {
                rawSegs[rawSegs.lastIndex] = last.copy(points = last.points + b)
            } else {
                rawSegs.add(seg)
            }
        }
        return rawSegs
    }

    // 約11m単位で量子化して微小な端点ズレによる断絶を防ぐ
    private fun quantizeKey(pt: LatLngPoint): Long {
        val latQ = (pt.lat * 10_000.0).roundToLong()
        val lngQ = (pt.lng * 10_000.0).roundToLong()
        return (latQ shl 32) xor (lngQ and 0xFFFFFFFFL)
    }

    private fun fetchNearbyStepPoints(
        start: LatLngPoint,
        end: LatLngPoint
    ): List<LatLngPoint> {
        val pad = 0.004
        val south = min(start.lat, end.lat) - pad
        val north = max(start.lat, end.lat) + pad
        val west = min(start.lng, end.lng) - pad
        val east = max(start.lng, end.lng) + pad

        val query = """
            [out:json][timeout:6];
            (
              way["highway"="steps"]($south,$west,$north,$east);
              node["highway"="steps"]($south,$west,$north,$east);
            );
            out center 80;
        """.trimIndent()

        val encoded = URLEncoder.encode(query, "UTF-8")
        val url = URL("https://overpass-api.de/api/interpreter?data=$encoded")
        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 5000
            readTimeout = 6000
            setRequestProperty("User-Agent", "GoFreeApp/1.0")
        }

        return try {
            if (conn.responseCode !in 200..299) {
                emptyList()
            } else {
                val body = conn.inputStream.bufferedReader().use { it.readText() }
                val root = JSONObject(body)
                val elements = root.optJSONArray("elements") ?: return emptyList()
                (0 until elements.length()).mapNotNull { i ->
                    val el = elements.optJSONObject(i) ?: return@mapNotNull null
                    if (el.has("lat") && el.has("lon")) {
                        LatLngPoint(el.getDouble("lat"), el.getDouble("lon"))
                    } else {
                        val center = el.optJSONObject("center") ?: return@mapNotNull null
                        LatLngPoint(center.getDouble("lat"), center.getDouble("lon"))
                    }
                }
            }
        } finally {
            conn.disconnect()
        }
    }

    private fun requestOsrmCandidates(
        start: LatLngPoint,
        end: LatLngPoint
    ): List<List<LatLngPoint>> {
        val urlStr =
            "https://router.project-osrm.org/route/v1/foot/" +
                    "${start.lng},${start.lat};${end.lng},${end.lat}" +
                    "?overview=full&geometries=geojson&alternatives=true"

        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 6000
            readTimeout = 6000
            setRequestProperty("User-Agent", "GoFreeApp/1.0")
        }

        return try {
            if (conn.responseCode !in 200..299) {
                emptyList()
            } else {
                val body = conn.inputStream.bufferedReader().use { it.readText() }
                val root = JSONObject(body)
                val routes = root.optJSONArray("routes") ?: return emptyList()

                (0 until routes.length()).mapNotNull { i ->
                    val geometry = routes.getJSONObject(i).optJSONObject("geometry") ?: return@mapNotNull null
                    val coords = geometry.optJSONArray("coordinates") ?: return@mapNotNull null
                    val pts = (0 until coords.length()).mapNotNull { j ->
                        val pair = coords.optJSONArray(j) ?: return@mapNotNull null
                        if (pair.length() < 2) null
                        else LatLngPoint(lat = pair.getDouble(1), lng = pair.getDouble(0))
                    }
                    if (pts.size >= 2) pts else null
                }
            }
        } finally {
            conn.disconnect()
        }
    }

    private fun countPointsNearSteps(
        routePoints: List<LatLngPoint>,
        steps: List<LatLngPoint>,
        thresholdMeters: Double
    ): Int {
        if (routePoints.isEmpty() || steps.isEmpty()) return 0
        val sampled = routePoints.filterIndexed { idx, _ -> idx % 3 == 0 }
        return steps.count { step ->
            sampled.any { pt -> distanceMeters(pt, step) <= thresholdMeters }
        }
    }

    private fun buildRouteLabel(
        destTitle: String,
        avoidStairs: Boolean,
        gentleSlope: Boolean,
        isFallback: Boolean,
        usedFallbackSegments: Boolean = false
    ): String {
        val tags = buildList {
            if (avoidStairs) add("避開樓梯")
            if (gentleSlope) add("平緩優先")
            if (usedFallbackSegments) add("含其他道補完")
            if (isFallback) add("備援直線")
        }
        return if (tags.isEmpty()) "前往 $destTitle"
        else "前往 $destTitle（${tags.joinToString("・")}）"
    }

    fun estimateMeters(points: List<LatLngPoint>): Int {
        if (points.size < 2) return 0
        var sum = 0.0
        for (i in 0 until points.lastIndex) {
            sum += distanceMeters(points[i], points[i + 1])
        }
        return sum.toInt()
    }

    private fun distanceMeters(a: LatLngPoint, b: LatLngPoint): Double {
        val r = 6371000.0
        val dLat = Math.toRadians(b.lat - a.lat)
        val dLng = Math.toRadians(b.lng - a.lng)
        val h = sin(dLat / 2).pow(2) +
                cos(Math.toRadians(a.lat)) * cos(Math.toRadians(b.lat)) * sin(dLng / 2).pow(2)
        return 2 * r * atan2(sqrt(h), sqrt(1 - h))
    }
}