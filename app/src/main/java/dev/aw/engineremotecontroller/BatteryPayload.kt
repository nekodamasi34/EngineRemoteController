package dev.aw.engineremotecontroller

import org.json.JSONObject

private fun JSONObject.stats(s: Stats?) = put("minVoltage", s?.min)
    .put("maxVoltage", s?.max).put("averageVoltage", s?.average)
    .put("sampleCount", s?.count ?: 0)

fun BatteryState.payload(now: Long, sentMinute: Long): JSONObject? {
    if (link == Link.OFF) return null
    val fresh = voltage != null && now - this.now < 3000 && observedAt != null &&
        System.currentTimeMillis() - observedAt in 0..2999
    return JSONObject().stats(recent)
        .put("valid", fresh).put("connected", connected)
        .put("voltage", voltage.takeIf { fresh }).put("sampleRateHz", hz.coerceAtMost(100.0))
        .put("observedAt", observedAt).put("warning", if (!fresh && link == Link.LIVE) "NONE" else alarm.name)
        .put("status", if (!fresh && link == Link.LIVE) Link.STALE.name else link.name)
        .apply {
            minute?.takeIf { it.start > sentMinute }?.let {
                put("minute", JSONObject().stats(it.stats).put("start", it.start).put("lastVoltage", it.stats.last))
            }
        }
}
