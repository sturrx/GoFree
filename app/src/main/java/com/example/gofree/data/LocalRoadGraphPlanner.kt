package com.example.gofree.data

import com.example.gofree.model.LatLngPoint
import com.example.gofree.model.RouteSegment
import com.example.gofree.model.SegmentKind
import java.util.PriorityQueue
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToLong

enum class LocalRoadClass {
    STAIR_FREE_ONLY, // 青
    GENTLE_ONLY,     // 緑
    BOTH,            // オレンジ
    NORMAL           // グレー
}

data class LocalGraphRouteResult(
    val segments: List<RouteSegment>,
    val usedStrictCondition: Boolean,
    val usedLocalGraph: Boolean
)

object LocalRoadGraphPlanner {

    fun classify(seg: RouteSegment): LocalRoadClass {
        val stairFree = !seg.hasStairs
        val gentle = seg.isGentleSlope || seg.kind == SegmentKind.GENTLE_SLOPE
        return when {
            stairFree && gentle -> LocalRoadClass.BOTH
            stairFree -> LocalRoadClass.STAIR_FREE_ONLY
            gentle -> LocalRoadClass.GENTLE_ONLY
            else -> LocalRoadClass.NORMAL
        }
    }

    fun matches(seg: RouteSegment, avoidStairs: Boolean, gentleSlope: Boolean): Boolean {
        if (!avoidStairs && !gentleSlope) return true
        val rc = classify(seg)
        return when {
            avoidStairs && gentleSlope -> rc == LocalRoadClass.BOTH
            avoidStairs -> rc == LocalRoadClass.STAIR_FREE_ONLY || rc == LocalRoadClass.BOTH
            gentleSlope -> rc == LocalRoadClass.GENTLE_ONLY || rc == LocalRoadClass.BOTH
            else -> true
        }
    }

    private data class Edge(
        val to: Long,
        val segment: RouteSegment,
        val reversed: Boolean,
        val lengthMeters: Double
    )

    private fun nodeKey(p: LatLngPoint): Long {
        // 約 11m グリッドで端点スナップ（JSON のわずかな座標ズレを吸収）
        val latBucket = (p.lat / 0.0001).roundToLong()
        val lngBucket = (p.lng / 0.0001).roundToLong()
        return (latBucket shl 32) xor (lngBucket and 0xFFFFFFFFL)
    }

    private fun distanceMeters(a: LatLngPoint, b: LatLngPoint): Double {
        val latScale = 111_320.0
        val lngScale = 111_320.0 * cos(Math.toRadians((a.lat + b.lat) * 0.5))
        return hypot((a.lat - b.lat) * latScale, (a.lng - b.lng) * lngScale)
    }

    fun planConnectedRoute(
        start: LatLngPoint,
        end: LatLngPoint,
        roadSegments: List<RouteSegment>,
        avoidStairs: Boolean,
        gentleSlope: Boolean
    ): LocalGraphRouteResult? {
        val validSegs = roadSegments.filter { it.points.size >= 2 }
        if (validSegs.isEmpty()) return null

        val adj = HashMap<Long, MutableList<Edge>>()
        val nodeCoords = HashMap<Long, LatLngPoint>()

        for (seg in validSegs) {
            val pStart = seg.points.first()
            val pEnd = seg.points.last()
            val kStart = nodeKey(pStart)
            val kEnd = nodeKey(pEnd)
            nodeCoords.putIfAbsent(kStart, pStart)
            nodeCoords.putIfAbsent(kEnd, pEnd)

            val len = seg.points.zipWithNext { a, b -> distanceMeters(a, b) }.sum().coerceAtLeast(1.0)
            adj.getOrPut(kStart) { mutableListOf() }.add(Edge(kEnd, seg, reversed = false, lengthMeters = len))
            adj.getOrPut(kEnd) { mutableListOf() }.add(Edge(kStart, seg, reversed = true, lengthMeters = len))
        }

        if (nodeCoords.isEmpty()) return null

        val startKey = nodeCoords.entries.minByOrNull { distanceMeters(it.value, start) }?.key ?: return null
        val endKey = nodeCoords.entries.minByOrNull { distanceMeters(it.value, end) }?.key ?: return null

        // 愛心家園周辺グラフから大きく離れている場合は外部ルートへ委ねる
        if (distanceMeters(nodeCoords.getValue(startKey), start) > 250.0 ||
            distanceMeters(nodeCoords.getValue(endKey), end) > 250.0
        ) {
            return null
        }

        fun runDijkstra(strictOnly: Boolean): Pair<List<RouteSegment>, Double>? {
            val dist = HashMap<Long, Double>()
            val prevNode = HashMap<Long, Long>()
            val prevEdge = HashMap<Long, Edge>()
            val pq = PriorityQueue<Pair<Long, Double>>(compareBy { it.second })

            dist[startKey] = 0.0
            pq.add(startKey to 0.0)

            while (pq.isNotEmpty()) {
                val (u, d) = pq.poll()
                if (d > (dist[u] ?: Double.POSITIVE_INFINITY)) continue
                if (u == endKey) break

                for (edge in adj[u].orEmpty()) {
                    val ok = matches(edge.segment, avoidStairs, gentleSlope)
                    if (strictOnly && !ok) continue

                    val penaltyMultiplier = if (!ok) {
                        when {
                            avoidStairs && gentleSlope -> 50.0
                            else -> 20.0
                        }
                    } else {
                        1.0
                    }

                    val nextCost = d + edge.lengthMeters * penaltyMultiplier
                    if (nextCost < (dist[edge.to] ?: Double.POSITIVE_INFINITY)) {
                        dist[edge.to] = nextCost
                        prevNode[edge.to] = u
                        prevEdge[edge.to] = edge
                        pq.add(edge.to to nextCost)
                    }
                }
            }

            if (!dist.containsKey(endKey)) return null

            val result = ArrayList<RouteSegment>()
            var cur = endKey
            while (cur != startKey) {
                val edge = prevEdge[cur] ?: return null
                val orderedPts = if (edge.reversed) edge.segment.points.reversed() else edge.segment.points
                result.add(edge.segment.copy(points = orderedPts))
                cur = prevNode[cur] ?: return null
            }
            result.reverse()
            return result to dist.getValue(endKey)
        }

        if (avoidStairs || gentleSlope) {
            runDijkstra(strictOnly = true)?.let { (segs, _) ->
                return LocalGraphRouteResult(
                    segments = segs,
                    usedStrictCondition = true,
                    usedLocalGraph = true
                )
            }
        }

        runDijkstra(strictOnly = false)?.let { (segs, _) ->
            return LocalGraphRouteResult(
                segments = segs,
                usedStrictCondition = !(avoidStairs || gentleSlope),
                usedLocalGraph = true
            )
        }

        return null
    }
}