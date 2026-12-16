package org.haris.dji

import dji.sdk.keyvalue.key.BatteryKey
import dji.sdk.keyvalue.key.FlightControllerKey
import dji.sdk.keyvalue.key.KeyTools
import dji.sdk.keyvalue.key.ProductKey
import dji.sdk.keyvalue.value.common.ComponentIndexType
import dji.sdk.keyvalue.value.common.LocationCoordinate2D
import dji.sdk.keyvalue.value.common.LocationCoordinate3D
import dji.sdk.keyvalue.value.flightcontroller.FlightControlAuthority
import dji.sdk.keyvalue.value.flightcontroller.FlightControlAuthorityChangeReason
import dji.sdk.keyvalue.value.flightcontroller.FlightCoordinateSystem
import dji.sdk.keyvalue.value.flightcontroller.FlightMode
import dji.sdk.keyvalue.value.flightcontroller.RollPitchControlMode
import dji.sdk.keyvalue.value.flightcontroller.VerticalControlMode
import dji.sdk.keyvalue.value.flightcontroller.VirtualStickFlightControlParam
import dji.sdk.keyvalue.value.flightcontroller.YawControlMode
import dji.v5.common.callback.CommonCallbacks
import dji.v5.common.error.IDJIError
import dji.v5.et.action
import dji.v5.et.create
import dji.v5.manager.KeyManager
import dji.v5.manager.aircraft.simulator.InitializationSettings
import dji.v5.manager.aircraft.simulator.SimulatorManager
import dji.v5.manager.aircraft.virtualstick.VirtualStickManager
import dji.v5.manager.aircraft.virtualstick.VirtualStickState
import dji.v5.manager.aircraft.virtualstick.VirtualStickStateListener
import dji.v5.manager.datacenter.MediaDataCenter
import dji.v5.manager.datacenter.livestream.LiveStreamSettings
import dji.v5.manager.datacenter.livestream.LiveStreamType
import dji.v5.manager.datacenter.livestream.settings.RtmpSettings

/**
 * Everything that touches the DJI SDK: telemetry from KeyManager, flying with Virtual Stick (advanced mode,
 * ground-frame velocities), Return to Home, the DJI simulator and RTMP live streaming.
 *
 * HARIS never takes off or lands the drone: the pilot does both with the remote controller.
 */
class Drone(private val onEvent: (String) -> Unit) {

    @Volatile var lat = Double.NaN; private set
    @Volatile var lng = Double.NaN; private set
    @Volatile var alt = 0.0; private set          // metres above the take-off point
    @Volatile var heading = 0.0; private set
    @Volatile var battery = -1.0; private set     // 0..1, -1 unknown
    @Volatile var flying = false; private set
    @Volatile var flightMode: FlightMode? = null; private set
    @Volatile var connected = false; private set
    @Volatile var model: String? = null; private set
    /** True while the app holds flight control (virtual stick on and authority with the MSDK). */
    @Volatile var appHasControl = false; private set

    val hasPosition get() = !lat.isNaN() && !lng.isNaN() && !(lat == 0.0 && lng == 0.0)

    private val holder = Any()

    private val stickListener = object : VirtualStickStateListener {
        override fun onVirtualStickStateUpdate(stickState: VirtualStickState) {
            val has = stickState.isVirtualStickEnable && stickState.currentFlightControlAuthority == FlightControlAuthority.MSDK
            if (appHasControl && !has) onEvent("pilot took control back")
            appHasControl = has
        }

        override fun onChangeReasonUpdate(reason: FlightControlAuthorityChangeReason) {
            onEvent("control authority changed: $reason")
        }
    }

    fun start() {
        val km = KeyManager.getInstance()
        km.listen(KeyTools.createKey(FlightControllerKey.KeyConnection), holder) { _, v -> connected = v == true }
        km.listen(KeyTools.createKey(ProductKey.KeyProductType), holder) { _, v -> if (v != null) model = "DJI " + v.name }
        km.listen(KeyTools.createKey(FlightControllerKey.KeyAircraftLocation3D), holder) { _, v: LocationCoordinate3D? ->
            if (v != null) { lat = v.latitude; lng = v.longitude; alt = v.altitude }
        }
        km.listen(KeyTools.createKey(FlightControllerKey.KeyCompassHeading), holder) { _, v -> if (v != null) heading = (v + 360) % 360 }
        km.listen(KeyTools.createKey(FlightControllerKey.KeyIsFlying), holder) { _, v -> flying = v == true }
        km.listen(KeyTools.createKey(FlightControllerKey.KeyFlightMode), holder) { _, v -> flightMode = v }
        km.listen(KeyTools.createKey(BatteryKey.KeyChargeRemainingInPercent), holder) { _, v -> if (v != null) battery = v / 100.0 }
        VirtualStickManager.getInstance().setVirtualStickStateListener(stickListener)
    }

    fun stop() {
        KeyManager.getInstance().cancelListen(holder)
        VirtualStickManager.getInstance().removeVirtualStickStateListener(stickListener)
    }

    /** "landed", "flying", "rth" or "landing", as HARIS expects. */
    fun flightState(): String = when (flightMode) {
        FlightMode.GO_HOME -> "rth"
        FlightMode.AUTO_LANDING -> "landing"
        else -> if (flying) "flying" else "landed"
    }

    // ----- Control -----

    /** Takes flight control for HARIS. The pilot gets it back by moving the sticks or pressing Pause on the RC. */
    fun takeControl(done: (String?) -> Unit) {
        val vs = VirtualStickManager.getInstance()
        vs.enableVirtualStick(object : CommonCallbacks.CompletionCallback {
            override fun onSuccess() {
                vs.setVirtualStickAdvancedModeEnabled(true)
                done(null)
            }
            override fun onFailure(error: IDJIError) = done(error.toString())
        })
    }

    fun releaseControl() {
        val vs = VirtualStickManager.getInstance()
        vs.setVirtualStickAdvancedModeEnabled(false)
        vs.disableVirtualStick(object : CommonCallbacks.CompletionCallback {
            override fun onSuccess() {}
            override fun onFailure(error: IDJIError) { onEvent("disable virtual stick failed: $error") }
        })
        appHasControl = false
    }

    /**
     * One control step: velocity over the ground in m/s (north, east), an altitude to hold, and a heading.
     * Must be sent 5-25 times a second while HARIS flies the drone; DJI hovers if it stops.
     * [axes] says which stick axis is north on this aircraft (set by the calibration in the DJI simulator).
     */
    fun sendVelocity(north: Double, east: Double, altitude: Double, yaw: Double, axes: Axes) {
        val p = VirtualStickFlightControlParam()
        p.rollPitchCoordinateSystem = FlightCoordinateSystem.GROUND
        p.rollPitchControlMode = RollPitchControlMode.VELOCITY
        p.verticalControlMode = VerticalControlMode.POSITION
        p.yawControlMode = YawControlMode.ANGLE
        val (pitch, roll) = axes.toSticks(north, east)
        p.pitch = pitch
        p.roll = roll
        p.verticalThrottle = altitude
        p.yaw = if (yaw > 180) yaw - 360 else yaw    // DJI wants -180..180
        VirtualStickManager.getInstance().sendVirtualStickAdvancedParam(p)
    }

    fun returnHome(done: (String?) -> Unit) {
        FlightControllerKey.KeyStartGoHome.create().action({ done(null) }, { e: IDJIError -> done(e.toString()) })
    }

    // ----- DJI simulator (drone on the bench, props off, connected by USB) -----

    fun startSimulator(lat: Double, lng: Double, done: (String?) -> Unit) {
        SimulatorManager.getInstance().enableSimulator(
            InitializationSettings.createInstance(LocationCoordinate2D(lat, lng), 15),
            object : CommonCallbacks.CompletionCallback {
                override fun onSuccess() = done(null)
                override fun onFailure(error: IDJIError) = done(error.toString())
            })
    }

    fun stopSimulator(done: (String?) -> Unit) {
        SimulatorManager.getInstance().disableSimulator(object : CommonCallbacks.CompletionCallback {
            override fun onSuccess() = done(null)
            override fun onFailure(error: IDJIError) = done(error.toString())
        })
    }

    // ----- Live video to a relay such as MediaMTX (rtmp://<pc>/<name>) -----

    fun startStream(rtmpUrl: String, done: (String?) -> Unit) {
        val ls = MediaDataCenter.getInstance().liveStreamManager
        ls.liveStreamSettings = LiveStreamSettings.Builder()
            .setLiveStreamType(LiveStreamType.RTMP)
            .setRtmpSettings(RtmpSettings.Builder().setUrl(rtmpUrl).build())
            .build()
        ls.cameraIndex = ComponentIndexType.LEFT_OR_MAIN
        ls.startStream(object : CommonCallbacks.CompletionCallback {
            override fun onSuccess() = done(null)
            override fun onFailure(error: IDJIError) = done(error.toString())
        })
    }

    fun stopStream() {
        MediaDataCenter.getInstance().liveStreamManager.stopStream(null)
    }
}

/**
 * Which virtual-stick axis moves the drone north in DJI's ground frame. DJI's documentation doesn't say, so the
 * app measures it in the DJI simulator (Calibrate) and won't fly a mission for HARIS until that has been done.
 */
data class Axes(val pitchIsNorth: Boolean, val pitchSign: Double, val rollSign: Double) {
    /** (pitch, roll) for a ground velocity (north, east). */
    fun toSticks(north: Double, east: Double): Pair<Double, Double> =
        if (pitchIsNorth) (north * pitchSign) to (east * rollSign) else (east * pitchSign) to (north * rollSign)

    fun encode() = "$pitchIsNorth,$pitchSign,$rollSign"

    companion object {
        fun decode(s: String?): Axes? = s?.split(",")?.takeIf { it.size == 3 }?.let {
            Axes(it[0].toBoolean(), it[1].toDouble(), it[2].toDouble())
        }
    }
}
