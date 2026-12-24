package dev.aw.engineremotecontroller

import android.content.Context

class BatteryPreferences(context: Context) {
    private val prefs = context.getSharedPreferences("battery", Context.MODE_PRIVATE)
    private fun number(key: String, fallback: Double) =
        prefs.getString(key, null)?.toDoubleOrNull() ?: fallback

    fun load() = BatterySettings(
        prefs.getBoolean("enabled", false), prefs.getString("model", "").orEmpty(),
        prefs.getBoolean("reconnect", true), number("factor", 1.0),
        prefs.getBoolean("alerts", false), number("low", 11.0), number("high", 15.0),
        number("margin", 0.2), prefs.getInt("seconds", 5), prefs.getBoolean("requirePath", false)
    ).takeIf { it.valid() } ?: BatterySettings()

    fun save(s: BatterySettings) {
        prefs.edit().putBoolean("enabled", s.enabled).putString("model", s.model)
            .putBoolean("reconnect", s.reconnect).putString("factor", s.factor.toString())
            .putBoolean("alerts", s.alerts).putString("low", s.low.toString())
            .putString("high", s.high.toString()).putString("margin", s.margin.toString())
            .putInt("seconds", s.seconds).putBoolean("requirePath", s.requirePath).apply()
    }
}
