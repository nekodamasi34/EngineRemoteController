package dev.aw.engineremotecontroller

import org.junit.Assert.*
import org.junit.Test
import kotlinx.coroutines.*

class BatteryMonitorTest {
    @Test fun cancellationReleasesMockPortAndReceiverBeforeRestart() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val worker = UsbWorker(scope)
        val opened = CompletableDeferred<Unit>()
        val restarted = CompletableDeferred<Boolean>()
        var receiver = false
        var port = false
        worker.replace {
            receiver = true
            port = true
            try { opened.complete(Unit); awaitCancellation() }
            finally { port = false; receiver = false }
        }
        withTimeout(3000) { opened.await() }
        worker.replace { restarted.complete(!port && !receiver); awaitCancellation() }
        assertTrue(withTimeout(3000) { restarted.await() })
        worker.close()
        withTimeout(3000) { scope.coroutineContext.job.join() }
        assertFalse(scope.isActive)
    }

    @Test fun serialFrames() {
        val lines = VoltageLines()
        val values = mutableListOf<Double>()
        fun feed(data: String) = data.toByteArray().let { lines.feed(it, it.size, values::add) }
        feed("Battery_V:12.")
        assertTrue(values.isEmpty())
        feed("801\r\nBattery_V:0\nBattery_V:27.73\n")
        for (bad in listOf("NaN","Infinity","1e2","-1","27.731","12.4\u0000"," 1","1\r2","1x","")) {
            feed("Battery_V:$bad\n")
        }
        feed("x".repeat(50000) + "Battery_V:1\nBattery_V:12.")
        lines.reset()
        feed("888\nBattery_V:12.3\n")
        assertEquals(listOf(12.801,0.0,27.73,12.3), values)
    }

    @Test fun calibratedStatsAndRate() {
        val m = BatteryMonitor(BatterySettings(factor = 1.1))
        repeat(51) { m.sample(if (it == 0) 8.0 else 12.0, it * 100L, it * 100L) }
        val s = m.snapshot(5000,5000)
        assertEquals(12.0,s.raw!!,0.0)
        assertEquals(13.2,s.voltage!!,1e-6)
        assertEquals(8.8,s.stats!!.min,1e-6)
        assertEquals(13.2,s.stats!!.max,1e-6)
        assertEquals((8.8+50*13.2)/51,s.stats!!.average,1e-6)
        assertEquals(50L,s.recent!!.count)
        assertEquals(13.2,s.recent!!.min,1e-6)
        assertEquals(10.0,s.hz,0.01)
        m.resetStats()
        assertNull(m.snapshot(5000,5000).stats)
    }

    @Test fun staleDisconnectAndResume() {
        val m = BatteryMonitor(BatterySettings(alerts = true))
        m.sample(12.0,0,0)
        assertNotNull(m.snapshot(2999,2999).voltage)
        val stale = m.snapshot(3000,3000)
        assertNull(stale.voltage)
        assertEquals(Alarm.LOST,stale.alarm)
        m.connection(Link.ERROR,3100)
        assertFalse(m.snapshot(3100,3100).connected)
        m.connection(Link.WAIT,4000)
        m.sample(13.0,4200,4200)
        val s = m.snapshot(4200,4200)
        assertEquals(Alarm.NONE,s.alarm)
        assertEquals(2L,s.stats!!.count)
        assertEquals(12.0,s.stats!!.min,0.0)
        assertNotEquals(s.points.first().segment,s.points.last().segment)
    }

    @Test fun sustainedAlarmsAndRecovery() {
        val m = BatteryMonitor(BatterySettings(alerts = true, seconds = 2))
        fun step(t: Long, v: Double): Alarm {
            m.sample(v,t,t)
            return m.snapshot(t,t).alarm
        }
        assertEquals(Alarm.NONE,step(0,9.0))
        assertEquals(Alarm.NONE,step(1000,12.0))
        assertEquals(Alarm.NONE,step(2000,10.0))
        assertEquals(Alarm.LOW,step(4000,10.0))
        assertEquals(Alarm.LOW,step(4100,11.1))
        assertEquals(Alarm.NONE,step(4200,11.2))
        assertEquals(Alarm.NONE,step(4300,16.0))
        assertEquals(Alarm.HIGH,step(6300,16.0))
        assertEquals(Alarm.HIGH,step(6400,14.9))
        assertEquals(Alarm.NONE,step(6500,14.7))
    }

    @Test fun minuteIncludesBriefDipAndNoGapFill() {
        val m = BatteryMonitor(BatterySettings())
        repeat(600) { m.sample(if (it == 431) 8.0 else 13.0, it*100L, it*100L) }
        val minute = m.snapshot(60000,60000).minute!!
        assertEquals(600L,minute.stats.count)
        assertEquals(8.0,minute.stats.min,0.0)
        assertEquals(13.0,minute.stats.last,0.0)
        assertNull(m.snapshot(120000,120000).minute)
        repeat(4000) { m.sample(12.0,120000L + it,120000L + it) }
        assertEquals(3600,m.snapshot(124000,124000).points.size)
    }

    @Test fun permissionAndBackoff() {
        val gate = RetryGate(true)
        gate.failed(0)
        assertEquals(1000L,gate.next)
        gate.failed(1000)
        assertEquals(3000L,gate.next)
        repeat(20) { gate.failed(4000) }
        assertEquals(34000L,gate.next)
        gate.permission(false)
        assertEquals(Long.MAX_VALUE,gate.next)
        gate.permission(true)
        assertEquals(0L,gate.next)
        gate.received()
        gate.failed(100)
        assertEquals(1100L,gate.next)
        val manual = RetryGate(false)
        manual.failed(0)
        assertEquals(Long.MAX_VALUE,manual.next)
    }
}
