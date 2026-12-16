package org.haris.dji

import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Gravity
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * One screen: where HARIS is, connect, hand control to HARIS (or take it back), video, and the DJI simulator tools.
 * Built in code to keep the project small.
 */
class MainActivity : Activity() {

    private lateinit var prefs: Prefs
    private lateinit var drone: Drone
    private lateinit var adapter: Adapter
    private val ui = Handler(Looper.getMainLooper())
    private val logLines = ArrayDeque<String>()

    private lateinit var server: EditText
    private lateinit var key: EditText
    private lateinit var name: EditText
    private lateinit var rtmp: EditText
    private lateinit var statusView: TextView
    private lateinit var logView: TextView
    private lateinit var connectBtn: Button
    private lateinit var controlBtn: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        drone = Drone { log(it) }
        adapter = Adapter(drone, prefs) { log(it) }
        buildUi()
        drone.start()
        ui.post(object : Runnable {
            override fun run() { refresh(); ui.postDelayed(this, 500) }
        })
    }

    override fun onDestroy() {
        adapter.disconnect()
        drone.stop()
        super.onDestroy()
    }

    private fun buildUi() {
        val pad = (12 * resources.displayMetrics.density).toInt()
        val root = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(pad, pad, pad, pad) }
        val left = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val right = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, 0, 0, 0) }
        root.addView(ScrollView(this).apply { addView(left) }, LinearLayout.LayoutParams(0, -1, 1f))
        root.addView(right, LinearLayout.LayoutParams(0, -1, 1f))

        fun field(label: String, value: String, hint: String, password: Boolean = false): EditText {
            left.addView(TextView(this).apply { text = label })
            return EditText(this).apply {
                setText(value); this.hint = hint; isSingleLine = true
                if (password) inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                left.addView(this)
            }
        }
        fun button(text: String, onClick: () -> Unit) = Button(this).apply {
            this.text = text; isAllCaps = false; setOnClickListener { onClick() }; left.addView(this)
        }

        server = field("HARIS server", prefs.server, "http://<pc address>:44101")
        key = field("Registration key (if the server sets HARIS_VEHICLE_KEY)", prefs.key, "optional", password = true)
        name = field("Name shown in HARIS", prefs.name, "DJI drone")
        rtmp = field("Video relay (optional)", prefs.rtmp, "rtmp://<pc address>/drone1")

        connectBtn = button("Connect to HARIS") { toggleConnect() }
        controlBtn = button("Give HARIS control") { toggleControl() }
        button("Start video") { startVideo() }
        left.addView(TextView(this).apply { text = "\nDJI simulator (props off, drone on the bench)"; setTextColor(Color.GRAY) })
        button("Start simulator at the mission area") { startSim() }
        button("Calibrate stick axes (in the simulator only)") { calibrate() }
        button("Stop simulator") { drone.stopSimulator { log(it ?: "Simulator stopped") } }

        statusView = TextView(this).apply { textSize = 15f }
        logView = TextView(this).apply { typeface = android.graphics.Typeface.MONOSPACE; textSize = 12f; gravity = Gravity.BOTTOM }
        right.addView(statusView)
        right.addView(ScrollView(this).apply { addView(logView) }, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
    }

    private fun toggleConnect() {
        prefs.server = server.text.toString().trim()
        prefs.key = key.text.toString()
        prefs.name = name.text.toString().trim()
        prefs.rtmp = rtmp.text.toString().trim()
        if (adapter.status == "Not connected") {
            adapter.connect(prefs.server, prefs.key, prefs.name, whepFor(prefs.rtmp))
            log("Connecting to ${prefs.server}")
        } else {
            adapter.disconnect()
        }
    }

    private fun toggleControl() {
        if (adapter.harisControl) adapter.giveBackControl("pilot pressed the button")
        else adapter.giveHarisControl { err -> ui.post { toast(err ?: "HARIS has control. Move the sticks or press Pause to take it back.") } }
    }

    private fun startVideo() {
        val url = rtmp.text.toString().trim()
        if (url.isEmpty()) return toast("Enter the video relay address first")
        prefs.rtmp = url
        drone.startStream(url) { err -> log(err?.let { "Video failed: $it" } ?: "Video streaming to $url") }
    }

    private fun startSim() {
        // Start the simulator where the mission is, so HARIS's geofence applies; falls back to the last GPS fix
        Thread {
            val pos = try {
                val s = java.net.URL(server.text.toString().trim().trimEnd('/') + "/vehicles").readText()
                val c = org.json.JSONObject(s).optJSONObject("limits")?.optJSONObject("geofence")?.optJSONObject("centre")
                c?.let { it.getDouble("lat") to it.getDouble("lng") }
            } catch (_: Exception) { null } ?: (if (drone.hasPosition) drone.lat to drone.lng else null)
            if (pos == null) { log("Connect to HARIS (or get a GPS fix) first, so the simulator starts at the mission"); return@Thread }
            drone.startSimulator(pos.first, pos.second) { err -> log(err?.let { "Simulator failed: $it" } ?: "Simulator started at ${pos.first}, ${pos.second}") }
        }.start()
    }

    private fun calibrate() {
        log("Calibrating: the simulated drone will move about 3 m twice")
        adapter.calibrate { msg -> log(msg) }
    }

    /** rtmp://host/name -> the WHEP address MediaMTX serves for it, with ${host} so any browser finds it. */
    private fun whepFor(rtmpUrl: String): String? {
        val m = Regex("^rtmp://[^/]+/(.+)$").find(rtmpUrl) ?: return null
        return "http://\${host}:8889/${m.groupValues[1]}/whep"
    }

    private fun refresh() {
        val axes = prefs.axes
        statusView.text = buildString {
            appendLine("DJI: ${HarisDjiApp.sdkStatus}; aircraft ${if (drone.connected) drone.model ?: "connected" else "not connected"}")
            appendLine("HARIS: ${adapter.status}")
            appendLine("Control: ${if (adapter.harisControl && drone.appHasControl) "HARIS" else "Pilot"}   Flight: ${drone.flightState()}")
            appendLine("Command: ${adapter.commandText}")
            if (drone.hasPosition) appendLine(String.format(Locale.UK, "Position %.6f, %.6f  alt %.1f m  heading %.0f°  battery %s",
                drone.lat, drone.lng, drone.alt, drone.heading, if (drone.battery >= 0) "${(drone.battery * 100).toInt()}%" else "?"))
            appendLine("Stick axes: ${axes?.let { if (it.pitchIsNorth) "pitch = north" else "pitch = east" } ?: "NOT CALIBRATED (use the simulator)"}")
        }
        connectBtn.text = if (adapter.status == "Not connected") "Connect to HARIS" else "Disconnect"
        controlBtn.text = if (adapter.harisControl) "Take control back (pilot)" else "Give HARIS control"
    }

    private fun log(msg: String) {
        val t = SimpleDateFormat("HH:mm:ss", Locale.UK).format(Date())
        ui.post {
            logLines.addLast("$t  $msg")
            while (logLines.size > 200) logLines.removeFirst()
            logView.text = logLines.joinToString("\n")
        }
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()
}
