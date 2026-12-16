package org.haris.dji

import android.content.Context

/** Settings kept on the phone between runs. */
class Prefs(ctx: Context) {
    private val p = ctx.getSharedPreferences("haris", Context.MODE_PRIVATE)

    var server: String
        get() = p.getString("server", "http://192.168.1.10:44101")!!
        set(v) = p.edit().putString("server", v).apply()
    var key: String
        get() = p.getString("key", "")!!
        set(v) = p.edit().putString("key", v).apply()
    var name: String
        get() = p.getString("name", "DJI drone")!!
        set(v) = p.edit().putString("name", v).apply()
    var rtmp: String
        get() = p.getString("rtmp", "")!!
        set(v) = p.edit().putString("rtmp", v).apply()
    /** Measured in the DJI simulator; null until then (HARIS control is refused). */
    var axes: Axes?
        get() = Axes.decode(p.getString("axes", null))
        set(v) = p.edit().putString("axes", v?.encode()).apply()
}
