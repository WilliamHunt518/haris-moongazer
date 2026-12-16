package org.haris.dji

import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sqrt

/** Small flat-earth helpers; good to well under a metre over the few hundred metres of a HARIS mission. */
object Geo {
    private const val R = 6371000.0

    /** Metres north and east from a to b. */
    fun northEast(aLat: Double, aLng: Double, bLat: Double, bLng: Double): Pair<Double, Double> {
        val north = Math.toRadians(bLat - aLat) * R
        val east = Math.toRadians(bLng - aLng) * R * cos(Math.toRadians((aLat + bLat) / 2))
        return north to east
    }

    fun distance(aLat: Double, aLng: Double, bLat: Double, bLng: Double): Double {
        val (n, e) = northEast(aLat, aLng, bLat, bLng)
        return hypot(n, e)
    }

    /** Degrees clockwise from north, 0..360. */
    fun bearing(aLat: Double, aLng: Double, bLat: Double, bLng: Double): Double {
        val (n, e) = northEast(aLat, aLng, bLat, bLng)
        return (Math.toDegrees(atan2(e, n)) + 360) % 360
    }

    /** Ray-casting point-in-polygon on lat/lng. */
    fun inPolygon(lat: Double, lng: Double, poly: List<Pair<Double, Double>>): Boolean {
        var inside = false
        var j = poly.size - 1
        for (i in poly.indices) {
            val (yi, xi) = poly[i]
            val (yj, xj) = poly[j]
            if ((yi > lat) != (yj > lat) && lng < (xj - xi) * (lat - yi) / (yj - yi) + xi) inside = !inside
            j = i
        }
        return inside
    }

    fun clamp(v: Double, lo: Double, hi: Double) = if (v < lo) lo else if (v > hi) hi else v

    fun norm(n: Double, e: Double) = sqrt(n * n + e * e)

    /** The point [north] and [east] metres from (lat, lng). */
    fun offset(lat: Double, lng: Double, north: Double, east: Double): Pair<Double, Double> =
        Pair(lat + north / 111320.0, lng + east / (111320.0 * kotlin.math.cos(Math.toRadians(lat))))
}
