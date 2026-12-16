package org.haris.dji

import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * The HARIS vehicle gateway protocol (docs/real-vehicles.md in the HARIS repository), over plain HTTP + JSON.
 * Blocking calls: use them from a background thread.
 */
class Gateway(private val server: String) {

    class HttpError(val code: Int, message: String) : IOException("HTTP $code: $message")

    var id: String? = null
        private set
    private var token: String? = null
    var limits: Limits = Limits()
        private set

    val registered get() = id != null

    fun register(body: JSONObject) {
        val r = call("POST", "/vehicles", body, null)
        id = r.getString("id")
        token = r.getString("token")
        limits = Limits.from(r.optJSONObject("limits"))
    }

    /** Sends telemetry; returns the vehicle's current command, or null. Throws HttpError(404) if HARIS forgot us. */
    fun telemetry(body: JSONObject): JSONObject? {
        val r = call("POST", "/vehicles/$id/telemetry", body, token)
        return r.optJSONObject("command")
    }

    fun leave() {
        val i = id ?: return
        try { call("DELETE", "/vehicles/$i", null, token) } catch (_: IOException) { }
        id = null
        token = null
    }

    fun forget() { id = null; token = null }

    private fun call(method: String, path: String, body: JSONObject?, tok: String?): JSONObject {
        val c = URL(server.trimEnd('/') + path).openConnection() as HttpURLConnection
        c.requestMethod = method
        c.connectTimeout = 2000
        c.readTimeout = 2000
        c.setRequestProperty("Content-Type", "application/json")
        if (tok != null) c.setRequestProperty("X-Vehicle-Token", tok)
        if (body != null) {
            c.doOutput = true
            c.outputStream.use { it.write(body.toString().toByteArray()) }
        }
        val code = c.responseCode
        val text = (if (code < 400) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() } ?: ""
        c.disconnect()
        if (code >= 400) {
            val msg = try { JSONObject(text).optString("error", text) } catch (_: Exception) { text }
            throw HttpError(code, msg)
        }
        return if (text.trim().startsWith("{")) JSONObject(text) else JSONObject()
    }
}
