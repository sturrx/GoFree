package com.example.gofree.data

import android.content.Context
import org.json.JSONObject
import com.example.gofree.model.*

object GoFreeRepository {
    fun load(context: Context): GoFreeBundle {
        val raw = context.assets.open("gofree_data.json").bufferedReader().use { it.readText() }
        val root = JSONObject(raw)

        val routesArr = root.getJSONArray("routes")
        val routes = (0 until routesArr.length()).map { i ->
            val obj = routesArr.getJSONObject(i)
            val ptsArr = obj.getJSONArray("points")
            val pts = (0 until ptsArr.length()).map { j ->
                val p = ptsArr.getJSONObject(j)
                LatLngPoint(p.getDouble("lat"), p.getDouble("lng"))
            }
            RouteData(
                id = obj.getString("id"),
                name = obj.getString("name"),
                avoidStairs = obj.optBoolean("avoidStairs", true),
                gentleSlope = obj.optBoolean("gentleSlope", true),
                points = pts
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

        return GoFreeBundle(routes = routes, pois = pois, cards = cards)
    }
}