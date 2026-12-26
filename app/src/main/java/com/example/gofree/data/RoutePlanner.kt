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
    val segment: RouteSegment
)

object RoutePlanner {

    // 愛心家園（デフォルト中心・フォールバック起點）
    val DEFAULT_START = LatLngPoint(lat = 24.1323438, lng = 120.6532032)

    suspend fun fetchAccessibleWalkingRoute(
        start: LatLngPoint,
        destination: PoiItem,
        avoidStairs: Boolean,
        gentleSlope: Boolean,
        roadSegments: List<RouteSegment> = emptyList()
    ): PlannedRouteResult = withContext(Dispatchers.IO) {
        val end = LatLngPoint(destination.lat, destination.lng)

        // 1. Overpass API からリアルタイムで周辺階段ノードを取得（失敗時は空リスト）
        val stepPoints = runCatching { fetchNearbyStepPoints(start, end) }.getOrNull()
        val realtimeOk = stepPoints != null
        val steps = stepPoints.orEmpty()

        // 2. JSON の roadSegments で2段階ダイクストラ（完全一致優先 → 最小補完）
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
            val (chosenSegments, usedFallbackSegs) = graphResult
            val allPts = flattenSegments(chosenSegments, start, end)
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
                segments = chosenSegments
            )
            return@withContext PlannedRouteResult(
                route = route,
                segments = chosenSegments,
                usedRealtimeObstacles = realtimeOk,
                avoidedStepsCount = nearSteps,
                usedFallbackSegments = usedFallbackSegs,
                isFallbackStraightLine = false
            )
        }

        // 3. グラフ未接続／未定義時は OSRM 候補から選択し、階段近接でセグメント分類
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
            if (avoidStairs) score += nearSteps * 600.0
            if (gentleSlope) score += meters * 0.15
            Triple(pts, score, nearSteps)
        }

        val best = scored.minByOrNull { it.second }!!
        val segmented = buildSegmentsFromPoints(
            points = best.first,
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
            points = best.first,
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
            nodeCoords.putIfAbsent(fromKey, fromPt)
            nodeCoords.putIfAbsent(toKey, toPt)
            val meters = max(1.0, distanceMeters(fromPt, toPt))
            adj.getOrPut(fromKey) { mutableListOf() }.add(GraphEdge(toKey, meters, seg))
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

        // 始点・終点がグラフから大きく離れている場合は OSRM へ委譲
        if (distanceMeters(start, nodeCoords[startNode]!!) > 180.0 ||
            distanceMeters(end, nodeCoords[endNode]!!) > 180.0
        ) {
            return null
        }

        // 第1段階：選択条件を満たす道のみで探索
        val strictPath = dijkstra(
            start = startNode,
            goal = endNode,
            adj = adj,
            allowFallbackEdges = false,
            avoidStairs = avoidStairs,
            gentleSlope = gentleSlope
        )
        if (strictPath != null) {
            return strictPath to false
        }

        // 第2段階：到達不能なら他道に高ペナルティを付けて最小補完
        val relaxedPath = dijkstra(
            start = startNode,
            goal = endNode,
            adj = adj,
            allowFallbackEdges = true,
            avoidStairs = avoidStairs,
            gentleSlope = gentleSlope
        ) ?: return null

        val hasOther = relaxedPath.any { it.kind == SegmentKind.OTHER }
        return relaxedPath to hasOther
    }

    private fun dijkstra(
        start: Long,
        goal: Long,
        adj: Map<Long, List<GraphEdge>>,
        allowFallbackEdges: Boolean,
        avoidStairs: Boolean,
        gentleSlope: Boolean
    ): List<RouteSegment>? {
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
                val isStair = seg.hasStairs
                val isGentle = seg.isGentleSlope || seg.kind == SegmentKind.GENTLE_SLOPE
                val isAllowedStrict =
                    (!avoidStairs || !isStair) &&
                            (!gentleSlope || isGentle || !isStair)

                if (!allowFallbackEdges && !isAllowedStrict) continue

                val penalty = edgePenalty(
                    seg = seg,
                    avoidStairs = avoidStairs,
                    gentleSlope = gentleSlope
                )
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

        val result = ArrayDeque<RouteSegment>()
        var cur = goal
        while (cur != start) {
            val edge = prevEdge[cur] ?: return null
            result.addFirst(edge.segment)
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
        if (avoidStairs && seg.hasStairs) mult += 50.0
        if (gentleSlope && !seg.isGentleSlope && seg.kind != SegmentKind.GENTLE_SLOPE) mult += 4.0
        if (seg.kind == SegmentKind.OTHER) mult += 2.5
        return mult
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

    private fun flattenSegments(
        segments: List<RouteSegment>,
        start: LatLngPoint,
        end: LatLngPoint
    ): List<LatLngPoint> {
        val pts = mutableListOf<LatLngPoint>()
        pts.add(start)
        segments.forEach { seg ->
            seg.points.forEach { p ->
                if (pts.lastOrNull() != p) pts.add(p)
            }
        }
        if (pts.lastOrNull() != end) pts.add(end)
        return pts
    }

    private fun quantizeKey(pt: LatLngPoint): Long {
        val latQ = (pt.lat * 100_000.0).roundToLong()
        val lngQ = (pt.lng * 100_000.0).roundToLong()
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