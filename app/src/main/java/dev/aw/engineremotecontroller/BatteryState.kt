package dev.aw.engineremotecontroller

data class BatterySettings(
    val enabled: Boolean = false,
    val model: String = "",
    val reconnect: Boolean = true,
    val factor: Double = 1.0,
    val alerts: Boolean = false,
    val low: Double = 11.0,
    val high: Double = 15.0,
    val margin: Double = 0.2,
    val seconds: Int = 5,
    val requirePath: Boolean = false
) {
    fun valid() = factor in 0.01..10.0 && low in 0.0..27.73 && high in 0.0..27.73 &&
        margin >= 0 && low + 2 * margin < high && seconds in 1..3600
}

data class Reading(val time: Long, val volts: Double, val segment: Long)
data class Stats(val min: Double, val max: Double, val average: Double, val last: Double, val count: Long)
data class Minute(val start: Long, val stats: Stats)
enum class Alarm(val label: String) { NONE("なし"), LOW("低電圧"), HIGH("過電圧"), LOST("通信断") }
enum class Link(val label: String) {
    OFF("監視停止"), SELECT("接続先を選択"), ABSENT("USB未接続"), PERMISSION("USB許可が必要"),
    DENIED("USB許可拒否"), ERROR("USB通信エラー"), WAIT("データ待ち"),
    LIVE("受信中"), STALE("受信タイムアウト")
}

data class BatteryState(
    val link: Link = Link.OFF,
    val raw: Double? = null,
    val voltage: Double? = null,
    val observedAt: Long? = null,
    val stats: Stats? = null,
    val recent: Stats? = null,
    val hz: Double = 0.0,
    val alarm: Alarm = Alarm.NONE,
    val points: List<Reading> = emptyList(),
    val now: Long = 0,
    val minute: Minute? = null
) {
    val connected get() = link == Link.LIVE || link == Link.WAIT || link == Link.STALE
}
