package dev.aw.engineremotecontroller

class VoltageLines {
    private val line = StringBuilder(64)
    private var discard = false
    private val format = Regex("""Battery_V:([0-9]+(?:\.[0-9]+)?)\r?""")

    fun feed(bytes: ByteArray, size: Int, accept: (Double) -> Unit) {
        for (i in 0 until size) {
            val c = bytes[i].toInt()
            if (c == 10) {
                if (!discard) format.matchEntire(line)?.groupValues?.get(1)?.toDoubleOrNull()
                    ?.takeIf { it in 0.0..27.73 }?.let(accept)
                reset()
            } else if (c !in 32..126 && c != 13 || line.length >= 64) {
                discard = true
            } else if (!discard) line.append(c.toChar())
        }
    }

    fun reset() { line.clear(); discard = false }
}

private class Accumulator {
    private var min = Double.POSITIVE_INFINITY
    private var max = Double.NEGATIVE_INFINITY
    private var sum = 0.0
    private var count = 0L
    private var last = 0.0

    fun add(v: Double) {
        min = minOf(min, v)
        max = maxOf(max, v)
        sum += v
        count++
        last = v
    }

    fun stats() = if (count == 0L) null else Stats(min, max, sum / count, last, count)
}

// Confined to the USB worker. Durations use elapsedRealtime, calendar buckets use UTC.
class BatteryMonitor(private val settings: BatterySettings) {
    private val points = ArrayDeque<Reading>()
    private var total = Accumulator()
    private var bucket = Accumulator()
    private var start = -1L
    private var completed: Minute? = null
    private var link = Link.OFF
    private var since = 0L
    private var segment = 0L
    private var observed: Long? = null
    private var raw: Double? = null
    private var pending = Alarm.NONE
    private var pendingSince = 0L
    private var alarm = Alarm.NONE

    fun resetStats() { total = Accumulator() }

    fun connection(next: Link, now: Long) {
        if (next == link) return
        link = next
        since = now
        segment++
        pending = Alarm.NONE
        alarm = if (settings.alerts && observed != null && next != Link.OFF) Alarm.LOST else Alarm.NONE
    }

    private fun advance(wall: Long) {
        val minute = wall / 60000 * 60000
        if (minute > start) {
            completed = bucket.stats()?.let { Minute(start, it) }
            bucket = Accumulator()
            start = minute
        }
    }

    fun sample(value: Double, now: Long, wall: Long) {
        val v = value * settings.factor
        if (value !in 0.0..27.73 || v !in 0.0..27.73) return
        expire(now)
        advance(wall)
        if (wall >= start) bucket.add(v)
        total.add(v)
        observed = wall
        raw = value
        link = Link.LIVE
        since = now
        if (points.size == 3600) points.removeAt(0)
        points.add(Reading(now, v, segment))
        if (!settings.alerts) return
        if (alarm == Alarm.LOW && v < settings.low + settings.margin) return
        if (alarm == Alarm.HIGH && v > settings.high - settings.margin) return
        alarm = Alarm.NONE
        val target = when {
            v < settings.low -> Alarm.LOW
            v > settings.high -> Alarm.HIGH
            else -> Alarm.NONE
        }
        if (target != pending) {
            pending = target
            pendingSince = now
        }
        if (now - pendingSince >= settings.seconds * 1000L) alarm = target
    }

    private fun expire(now: Long) {
        if ((link == Link.LIVE || link == Link.WAIT) && now - since >= 3000) {
            connection(Link.STALE, now)
            if (settings.alerts) alarm = Alarm.LOST
        }
    }

    fun snapshot(now: Long, wall: Long): BatteryState {
        expire(now)
        advance(wall)
        while (points.isNotEmpty() && now - points.first().time > 300000) points.removeAt(0)
        val recent = Accumulator()
        var first = now
        var last = 0L
        var count = 0
        for (i in points.indices.reversed()) {
            val point = points[i]
            if (now - point.time >= 5000) break
            recent.add(point.volts)
            if (point.segment == segment) {
                first = point.time
                last = maxOf(last, first)
                count++
            }
        }
        // Multiple records may arrive in one USB packet. Avoid a short burst yielding an impossible rate.
        val rate = if (last > first) (count - 1) * 1000.0 / maxOf(100L, now - first) else 0.0
        val valid = link == Link.LIVE
        return BatteryState(link, raw.takeIf { valid }, points.lastOrNull()?.volts.takeIf { valid },
            observed, total.stats(), recent.stats(), rate, alarm, points.toList(), now, completed)
    }
}
