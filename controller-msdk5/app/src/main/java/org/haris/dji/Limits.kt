package org.haris.dji

import org.json.JSONObject

/**
 * The mission's limits as HARIS sent them at registration. The app checks every waypoint against them too, so a
 * bad command is refused here even if the server's own checks were wrong.
 */
data class Limits(
    val maxAltitude: Double = 40.0,
    val minAltitude: Double = 10.0,
    val cruiseAltitude: Double = 25.0,
    val maxSpeed: Double = 5.0,
    val arrivalRadius: Double = 4.0,
    val linkLossSeconds: Double = 5.0,
    val linkLossAction: String = "hold",
    val fenceCentre: Pair<Double, Double>? = null,
    val fenceRadius: Double = 0.0,
    val fencePolygon: List<Pair<Double, Double>>? = null,
) {
    fun insideFence(lat: Double, lng: Double): Boolean = when {
        fencePolygon != null -> Geo.inPolygon(lat, lng, fencePolygon)
        fenceCentre != null -> Geo.distance(fenceCentre.first, fenceCentre.second, lat, lng) <= fenceRadius
        else -> false   // no fence, no flying
    }

    /** null if allowed, otherwise why not. */
    fun check(lat: Double, lng: Double, alt: Double): String? = when {
        !insideFence(lat, lng) -> "outside the geofence"
        alt > maxAltitude + 1e-6 -> "above the altitude limit"
        alt < minAltitude - 1e-6 -> "below the minimum altitude"
        else -> null
    }

    companion object {
        /** Hard ceilings in the app itself, whatever a server says. */
        const val APP_MAX_ALTITUDE = 120.0
        const val APP_MAX_SPEED = 10.0

        fun from(j: JSONObject?): Limits {
            if (j == null) return Limits()
            val fence = j.optJSONObject("geofence")
            var centre: Pair<Double, Double>? = null
            var poly: List<Pair<Double, Double>>? = null
            fence?.optJSONObject("centre")?.let { centre = it.getDouble("lat") to it.getDouble("lng") }
            fence?.optJSONArray("polygon")?.let { arr ->
                poly = (0 until arr.length()).map { i -> arr.getJSONObject(i).let { it.getDouble("lat") to it.getDouble("lng") } }
            }
            return Limits(
                maxAltitude = minOf(APP_MAX_ALTITUDE, j.optDouble("maxAltitude", 40.0)),
                minAltitude = j.optDouble("minAltitude", 10.0),
                cruiseAltitude = j.optDouble("cruiseAltitude", 25.0),
                maxSpeed = minOf(APP_MAX_SPEED, j.optDouble("maxSpeed", 5.0)),
                arrivalRadius = j.optDouble("arrivalRadius", 4.0),
                linkLossSeconds = j.optDouble("linkLossSeconds", 5.0),
                linkLossAction = j.optString("linkLossAction", "hold"),
                fenceCentre = centre,
                fenceRadius = fence?.optDouble("radius", 0.0) ?: 0.0,
                fencePolygon = poly?.takeIf { it.size >= 3 },
            )
        }
    }
}
