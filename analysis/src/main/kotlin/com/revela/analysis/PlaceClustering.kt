package com.revela.analysis

import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * §8.7 — significant-place clustering via DBSCAN over GPS fixes. Pure JVM;
 * distance is haversine metres. Only cluster membership + dwell downstream —
 * raw coordinates never leave the raw log (D5).
 */

data class GeoFix(val lat: Double, val lon: Double, val ts: Long)

data class PlaceCluster(
    val centroidLat: Double,
    val centroidLon: Double,
    val fixIndices: List<Int>,
) {
    val size: Int get() = fixIndices.size
}

object Dbscan {

    private const val EARTH_RADIUS_M = 6_371_000.0
    private const val NOISE = -1
    private const val UNVISITED = 0

    /** ~22 m of latitude: well inside [cluster]'s radius, so merging cells is lossless in practice. */
    private const val CELL_DEG = 0.0002

    private class Cell(val center: GeoFix, val fixIndices: List<Int>)

    /**
     * Months of fixes pile up at a handful of spots, so fixes are first merged
     * into small grid cells and DBSCAN runs over the cells weighted by count.
     * That keeps the quadratic part to hundreds of points instead of thousands.
     *
     * @param epsMeters neighbourhood radius; ~75 m groups a building's fixes.
     * @param minPts minimum fixes to form a place (filters transient stops).
     */
    fun cluster(fixes: List<GeoFix>, epsMeters: Double = 75.0, minPts: Int = 12): List<PlaceCluster> {
        val cells = fixes.indices
            .groupBy { floor(fixes[it].lat / CELL_DEG).toLong() to floor(fixes[it].lon / CELL_DEG).toLong() }
            .values.map { members -> Cell(centroid(fixes, members), members) }
        val labels = IntArray(cells.size) { UNVISITED }
        var clusterId = 0

        fun neighbors(p: Int): List<Int> =
            cells.indices.filter { haversine(cells[p].center, cells[it].center) <= epsMeters }

        fun isDense(neighbors: List<Int>) = neighbors.sumOf { cells[it].fixIndices.size } >= minPts

        for (p in cells.indices) {
            if (labels[p] != UNVISITED) continue
            val near = neighbors(p)
            if (!isDense(near)) {
                labels[p] = NOISE
                continue
            }
            clusterId++
            labels[p] = clusterId
            val queue = ArrayDeque(near)
            while (queue.isNotEmpty()) {
                val q = queue.removeFirst()
                if (labels[q] == NOISE) labels[q] = clusterId
                if (labels[q] != UNVISITED) continue
                labels[q] = clusterId
                val qNear = neighbors(q)
                if (isDense(qNear)) queue.addAll(qNear)
            }
        }

        return (1..clusterId).map { id ->
            val members = cells.indices.filter { labels[it] == id }.flatMap { cells[it].fixIndices }.sorted()
            val center = centroid(fixes, members)
            PlaceCluster(center.lat, center.lon, members)
        }
    }

    private fun centroid(fixes: List<GeoFix>, members: List<Int>) =
        GeoFix(members.sumOf { fixes[it].lat } / members.size, members.sumOf { fixes[it].lon } / members.size, 0)

    fun haversine(a: GeoFix, b: GeoFix): Double {
        val dLat = Math.toRadians(b.lat - a.lat)
        val dLon = Math.toRadians(b.lon - a.lon)
        val lat1 = Math.toRadians(a.lat)
        val lat2 = Math.toRadians(b.lat)
        val h = sin(dLat / 2) * sin(dLat / 2) +
            cos(lat1) * cos(lat2) * sin(dLon / 2) * sin(dLon / 2)
        return 2 * EARTH_RADIUS_M * atan2(sqrt(h), sqrt(1 - h))
    }
}

/**
 * Heuristic labels for clusters from when they're occupied. Home = most
 * night presence; work = most weekday-daytime presence. Users can override.
 */
object PlaceLabeler {

    enum class Guess { HOME, WORK, OTHER }

    /** @param hourHistogram 24-slot fix counts (local hour) for this cluster. */
    fun guess(hourHistogram: IntArray, weekdayDaytimeShare: Double): Guess {
        require(hourHistogram.size == 24)
        val total = hourHistogram.sum().coerceAtLeast(1)
        val nightShare = (0..5).sumOf { hourHistogram[it] } +
            (22..23).sumOf { hourHistogram[it] }
        return when {
            nightShare.toDouble() / total >= 0.4 -> Guess.HOME
            weekdayDaytimeShare >= 0.5 -> Guess.WORK
            else -> Guess.OTHER
        }
    }
}
