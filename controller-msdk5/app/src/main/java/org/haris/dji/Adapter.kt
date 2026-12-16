package org.haris.dji

import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.min

/**
 * The HARIS side of the app: registers with the vehicle gateway, sends telemetry 4 times a second, and flies the
 * latest command with Virtual Stick 10 times a second, within the mission's limits.
 *
 * Who is in control:
 *  - The pilot takes off and lands, always, and can take over at any time by moving the sticks or pressing Pause:
 *    DJI then hands control back to the RC, the app reports "control": "pilot" and stops flying for HARIS until the
 *    pilot presses "Give HARIS control" again.
 *  - HARIS commands (mission, hold, rth) are flown only while the pilot has given HARIS control.
 *  - If HARIS stops answering for limits.linkLossSeconds, the app holds (or returns home, if the mission says so).
 */
class Adapter(
    private val drone: Drone,
    private val prefs: Prefs,
    private val log: (String) -> Unit,
) {
    @Volatile var status = "Not connected"; private set
    @Volatile var harisControl = false; private set   // the pilot has handed control to HARIS
    @Volatile var commandText = "-"; private set

    private var gateway: Gateway? = null
    private var regBody: JSONObject? = null
    private val exec = Executors.newScheduledThreadPool(2)
    @Volatile private var running = false

    // Current command
    private var cmdId = -1L
    private var cmdType = "hold"
    private var waypoints = ArrayList<DoubleArray>()   // lat, lng, alt
    private var cmdSpeed = 3.0
    private var cmdStatus = "accepted"
    private var cmdReason = ""
    private var holdAlt = Double.NaN
    private var rthSent = false
    // Teleop (operator velocity from the HARIS drone screen)
    private var tele = DoubleArray(4)            // vn, ve, vu (m/s), yawRate (deg/s)
    private var teleUntil = 0L                   // dead-man: hover once HARIS stops repeating the command
    private var teleAlt = Double.NaN
    private var teleYaw = Double.NaN
    private var lastPost = 0L

    // Link
    @Volatile private var lastAnswer = 0L
    @Volatile private var linkLost = false
    @Volatile private var message = ""

    fun connect(server: String, key: String, name: String, videoSrc: String?) {
        if (running) return
        gateway = Gateway(server)
        regBody = JSONObject().apply {
            put("protocol", 1)
            put("platform", "dji-msdk5")
            put("model", drone.model ?: "DJI aircraft")
            put("name", name)
            if (key.isNotBlank()) put("key", key)
            if (!videoSrc.isNullOrBlank()) put("video", JSONObject().put("kind", "whep").put("src", videoSrc))
        }
        running = true
        lastAnswer = System.currentTimeMillis()
        // 10 Hz loop; telemetry goes out 4 times a second, or 10 during teleop so the drone reacts quickly
        exec.scheduleWithFixedDelay({ safe { gatewayTick() } }, 0, 100, TimeUnit.MILLISECONDS)
        exec.scheduleWithFixedDelay({ safe { controlTick() } }, 0, 100, TimeUnit.MILLISECONDS)
    }

    fun disconnect() {
        if (!running) return
        running = false
        exec.submit { gateway?.leave() }
        giveBackControl("disconnected from HARIS")
        status = "Not connected"
    }

    /** The pilot hands control to HARIS (button). Refused until the stick axes are calibrated in the simulator. */
    fun giveHarisControl(done: (String?) -> Unit) {
        when {
            prefs.axes == null -> return done("Calibrate in the DJI simulator first (see README)")
            !drone.flying -> return done("Take off first: HARIS never takes off")
            gateway?.registered != true -> return done("Not connected to HARIS")
            !gateway!!.limits.insideFence(drone.lat, drone.lng) -> return done("The drone is outside the mission's geofence")
        }
        drone.takeControl { err ->
            if (err == null) {
                holdAlt = Geo.clamp(drone.alt, gateway!!.limits.minAltitude, gateway!!.limits.maxAltitude)
                harisControl = true
                rthSent = false
                log("HARIS has control")
            }
            done(err)
        }
    }

    fun giveBackControl(why: String) {
        if (harisControl) log("Pilot has control ($why)")
        harisControl = false
        drone.releaseControl()
    }

    // ----- 4 Hz: telemetry out, command in -----

    private fun gatewayTick() {
        if (!running) return
        val g = gateway ?: return
        if (!drone.hasPosition) { status = "Waiting for the drone's GPS"; return }
        val now = System.currentTimeMillis()
        if (cmdType != "velocity" && now - lastPost < 240) return
        lastPost = now
        try {
            if (!g.registered) {
                val body = JSONObject(regBody.toString())
                body.put("position", position())
                g.register(body)
                cmdId = -1
                log("Registered with HARIS as ${g.id}")
            }
            val cmd = g.telemetry(telemetry())
            lastAnswer = System.currentTimeMillis()
            if (linkLost) { linkLost = false; message = ""; log("HARIS link back") }
            status = "Connected as ${g.id}"
            if (cmd != null) {
                onCommand(cmd)
                if (cmd.optString("type") == "velocity") refreshTeleop(cmd)   // HARIS still wants it
            }
        } catch (e: Gateway.HttpError) {
            if (e.code == 404) { g.forget(); log("HARIS forgot this drone (new mission?); registering again") }
            else { status = "HARIS refused: ${e.message}"; log(status) }
        } catch (e: Exception) {
            status = "Cannot reach HARIS: ${e.message}"
        }
        val silent = (System.currentTimeMillis() - lastAnswer) / 1000.0
        if (!linkLost && silent > (gateway?.limits?.linkLossSeconds ?: 5.0)) onLinkLost()
    }

    private fun position() = JSONObject().put("lat", drone.lat).put("lng", drone.lng).put("alt", round1(drone.alt))

    private fun telemetry() = JSONObject().apply {
        put("position", position())
        put("heading", round1(drone.heading))
        if (drone.battery >= 0) put("battery", drone.battery)
        put("control", if (harisControl && drone.appHasControl) "haris" else "pilot")
        put("flightState", drone.flightState())
        if (cmdId >= 0) put("command", JSONObject().put("id", cmdId).put("status", cmdStatus).put("reason", cmdReason))
        if (message.isNotEmpty()) put("message", message)
    }

    @Synchronized
    private fun onCommand(c: JSONObject) {
        val id = c.optLong("id", -1)
        if (id <= cmdId) return
        cmdId = id
        val limits = gateway!!.limits
        val type = c.optString("type")
        cmdReason = ""
        when (type) {
            "velocity" -> {
                cmdType = "velocity"; waypoints.clear()
                if (teleAlt.isNaN()) teleAlt = Geo.clamp(drone.alt, limits.minAltitude, limits.maxAltitude)
                if (teleYaw.isNaN()) teleYaw = drone.heading
                refreshTeleop(c)
            }
            "hold" -> { cmdType = "hold"; waypoints.clear(); holdAlt = Geo.clamp(drone.alt, limits.minAltitude, limits.maxAltitude) }
            "rth" -> { cmdType = "rth"; waypoints.clear(); rthSent = false; teleAlt = Double.NaN; teleYaw = Double.NaN }
            "mission" -> {
                val arr: JSONArray = c.optJSONArray("waypoints") ?: JSONArray()
                val wps = ArrayList<DoubleArray>()
                for (i in 0 until arr.length()) {
                    val w = arr.getJSONObject(i)
                    val lat = w.getDouble("lat"); val lng = w.getDouble("lng")
                    val alt = w.optDouble("alt", limits.cruiseAltitude)
                    val why = limits.check(lat, lng, alt)
                    if (why != null) { cmdReason = "waypoint ${i + 1} is $why"; break }
                    wps.add(doubleArrayOf(lat, lng, alt))
                }
                if (cmdReason.isNotEmpty()) {
                    cmdStatus = "rejected"; cmdType = "hold"; waypoints.clear()
                    log("Refused mission $id: $cmdReason"); updateText(); return
                }
                cmdType = "mission"; waypoints = wps
                cmdSpeed = min(c.optDouble("speed", limits.maxSpeed), limits.maxSpeed)
            }
            else -> { cmdStatus = "rejected"; cmdReason = "unknown command $type"; updateText(); return }
        }
        cmdStatus = "accepted"
        log("Command $id: $type" + if (type == "mission") " (${waypoints.size} waypoints)" else "")
        updateText()
    }

    /** Takes the latest teleop velocity, clamped again on the phone, valid for the command's ttl. */
    @Synchronized
    private fun refreshTeleop(c: JSONObject) {
        if (cmdType != "velocity") return
        val limits = gateway?.limits ?: return
        var vn = c.optDouble("vn", 0.0); var ve = c.optDouble("ve", 0.0)
        val h = Geo.norm(vn, ve)
        val vmax = min(limits.maxSpeed, Limits.APP_MAX_SPEED)
        if (h > vmax) { vn *= vmax / h; ve *= vmax / h }
        tele = doubleArrayOf(vn, ve, Geo.clamp(c.optDouble("vu", 0.0), -2.0, 2.0), Geo.clamp(c.optDouble("yawRate", 0.0), -45.0, 45.0))
        teleUntil = System.currentTimeMillis() + (Geo.clamp(c.optDouble("ttl", 1.0), 0.2, 2.0) * 1000).toLong()
    }

    private fun onLinkLost() {
        linkLost = true
        val action = gateway?.limits?.linkLossAction ?: "hold"
        message = "Lost HARIS link: $action"
        log(message)
        synchronized(this) {
            if (action == "rth") { cmdType = "rth"; rthSent = false } else { cmdType = "hold"; waypoints.clear() }
            updateText()
        }
    }

    // ----- 10 Hz: fly the command -----

    @Synchronized
    private fun controlTick() {
        if (!running || !harisControl) return
        if (!drone.appHasControl) { giveBackControl("RC took over"); return }
        val limits = gateway?.limits ?: return
        val axes = prefs.axes ?: return giveBackControl("axes not calibrated")
        if (!drone.flying) return giveBackControl("landed")
        // Out of the fence (wind, GPS jump): stop and hand back to the pilot rather than guess
        if (!limits.insideFence(drone.lat, drone.lng)) {
            message = "Left the geofence: pilot has control"
            return giveBackControl("left the geofence")
        }
        when (cmdType) {
            "rth" -> {
                if (!rthSent) {
                    rthSent = true
                    drone.returnHome { err -> log(if (err == null) "Returning home" else "Return home failed: $err") }
                }
                // DJI's Return to Home flies the drone now; stop sending sticks
                giveBackControl("return to home")
            }
            "mission" -> {
                val wp = waypoints.firstOrNull()
                if (wp == null) { hover(limits, axes); return }
                val d = Geo.distance(drone.lat, drone.lng, wp[0], wp[1])
                if (d <= limits.arrivalRadius && abs(drone.alt - wp[2]) < 3) {
                    waypoints.removeAt(0)
                    if (waypoints.isEmpty()) { cmdStatus = "done"; holdAlt = wp[2]; log("Mission $cmdId done"); updateText() }
                    return hover(limits, axes)
                }
                val (n, e) = Geo.northEast(drone.lat, drone.lng, wp[0], wp[1])
                // Slow down near the waypoint: speed ~ distance/2, at most the command's speed
                val v = min(cmdSpeed, maxOf(0.5, d / 2))
                val k = v / maxOf(Geo.norm(n, e), 1e-6)
                val yaw = Geo.bearing(drone.lat, drone.lng, wp[0], wp[1])
                drone.sendVelocity(n * k, e * k, Geo.clamp(wp[2], limits.minAltitude, limits.maxAltitude), yaw, axes)
            }
            "velocity" -> {
                if (System.currentTimeMillis() > teleUntil) {
                    // Nothing fresh from HARIS: stop here (dead-man)
                    cmdType = "hold"; holdAlt = Geo.clamp(drone.alt, limits.minAltitude, limits.maxAltitude)
                    teleAlt = Double.NaN; teleYaw = Double.NaN
                    log("Teleop stopped: no fresh command"); updateText()
                    return hover(limits, axes)
                }
                var (vn, ve, vu, yawRate) = tele.toList()
                // Stop short of the fence: look 2 s ahead
                val (aLat, aLng) = Geo.offset(drone.lat, drone.lng, vn * 2, ve * 2)
                if (!limits.insideFence(aLat, aLng)) { vn = 0.0; ve = 0.0 }
                teleAlt = Geo.clamp(teleAlt + vu * 0.1, limits.minAltitude, limits.maxAltitude)
                teleYaw = ((teleYaw + yawRate * 0.1) % 360 + 360) % 360
                drone.sendVelocity(vn, ve, teleAlt, teleYaw, axes)
            }
            else -> hover(limits, axes)
        }
    }

    private fun hover(limits: Limits, axes: Axes) {
        if (holdAlt.isNaN()) holdAlt = Geo.clamp(drone.alt, limits.minAltitude, limits.maxAltitude)
        drone.sendVelocity(0.0, 0.0, holdAlt, drone.heading, axes)
    }

    private fun updateText() {
        commandText = "#$cmdId $cmdType" + (if (cmdType == "mission") " (${waypoints.size} left)" else "") + " · $cmdStatus" +
            if (cmdReason.isNotEmpty()) " · $cmdReason" else ""
    }

    // ----- Axis calibration in the DJI simulator -----

    /**
     * Run ONLY in the DJI simulator (props off, drone on the bench): the pilot "takes off" in the simulator, then this
     * sends pitch = +1 m/s for 3 seconds and sees which way the drone moved, and the same for roll.
     */
    fun calibrate(done: (String) -> Unit) {
        if (!drone.flying) return done("Take off in the DJI simulator first")
        drone.takeControl { err ->
            if (err != null) return@takeControl done("Could not take control: $err")
            exec.submit {
                try {
                    val probe = { pitch: Double, roll: Double ->
                        val lat0 = drone.lat; val lng0 = drone.lng; val alt = drone.alt
                        val t0 = System.currentTimeMillis()
                        // Raw stick values: pitchIsNorth=true, signs +1 means "send as given"
                        while (System.currentTimeMillis() - t0 < 3000) {
                            drone.sendVelocity(pitch, roll, alt, drone.heading, Axes(true, 1.0, 1.0))
                            Thread.sleep(100)
                        }
                        val tStop = System.currentTimeMillis()
                        while (System.currentTimeMillis() - tStop < 2000) {
                            drone.sendVelocity(0.0, 0.0, alt, drone.heading, Axes(true, 1.0, 1.0)); Thread.sleep(100)
                        }
                        Geo.northEast(lat0, lng0, drone.lat, drone.lng)
                    }
                    val (pn, pe) = probe(1.0, 0.0)   // pitch only
                    val (rn, re) = probe(0.0, 1.0)   // roll only
                    drone.releaseControl()
                    val pitchIsNorth = abs(pn) > abs(pe)
                    val axes = if (pitchIsNorth) Axes(true, if (pn > 0) 1.0 else -1.0, if (re > 0) 1.0 else -1.0)
                               else Axes(false, if (pe > 0) 1.0 else -1.0, if (rn > 0) 1.0 else -1.0)
                    val moved = maxOf(abs(pn), abs(pe)) > 1.0 && maxOf(abs(rn), abs(re)) > 1.0
                    if (!moved) done("The drone barely moved (pitch ${fmt(pn)}N ${fmt(pe)}E, roll ${fmt(rn)}N ${fmt(re)}E); not saved")
                    else {
                        prefs.axes = axes
                        done("Saved: pitch moves ${if (pitchIsNorth) "north/south" else "east/west"} " +
                            "(pitch ${fmt(pn)}N ${fmt(pe)}E, roll ${fmt(rn)}N ${fmt(re)}E)")
                    }
                } catch (e: Exception) {
                    drone.releaseControl(); done("Calibration failed: ${e.message}")
                }
            }
        }
    }

    private fun fmt(d: Double) = String.format("%.1f", d)
    private fun round1(d: Double) = Math.round(d * 10) / 10.0
    private inline fun safe(f: () -> Unit) { try { f() } catch (e: Throwable) { log("error: ${e.message}") } }
}
