package dev.aw.engineremotecontroller

import androidx.compose.foundation.Canvas
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.dp
import java.text.DateFormat
import java.util.Date
import java.util.Locale

private fun Double?.volts() = this?.let { "%.3f V".format(Locale.US, it) } ?: "—"
private fun Stats?.summary() = "最低 ${this?.min.volts()}  /  最高 ${this?.max.volts()}\n平均 ${this?.average.volts()}"

@Composable
fun BatteryScreen(manager: UsbSerialManager?, modifier: Modifier) {
    if (manager == null) { Text("USBサービスを利用できません"); return }
    val s by manager.state.collectAsState()
    var seconds by rememberSaveable { mutableStateOf(60) }
    Column(modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("バッテリー電圧", style = MaterialTheme.typography.titleLarge)
        Text(s.voltage.volts(), style = MaterialTheme.typography.displayMedium)
        Text("USB  ${s.link.label}   •   %.1f Hz".format(s.hz))
        Text("最終受信  " + (s.observedAt?.let { DateFormat.getDateTimeInstance().format(Date(it)) } ?: "—"))
        Text("警告  " + if (manager.settings.value.alerts) s.alarm.label else "無効",
            color = if (s.alarm == Alarm.NONE) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.error)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (n in listOf(10, 60, 300)) FilterChip(seconds == n, { seconds = n }, { Text("直近${n}秒") })
        }
        val samples = s.points.filter { s.now - it.time <= seconds * 1000 }
        val color = MaterialTheme.colorScheme.primary
        val low = (samples.minOfOrNull { it.volts } ?: 0.0) - 0.05
        val high = (samples.maxOfOrNull { it.volts } ?: 0.0) + 0.05
        if (samples.isNotEmpty()) Text(high.volts())
        Canvas(Modifier.fillMaxWidth().height(150.dp)) {
            for (i in 0..4) {
                val y = i * size.height / 4
                drawLine(color.copy(alpha = 0.2f), Offset(0f, y), Offset(size.width, y))
            }
            var previous: Offset? = null
            samples.forEachIndexed { i, p ->
                val point = Offset(size.width * (1f - (s.now - p.time) / (seconds * 1000f)),
                    size.height * ((high - p.volts) / (high - low)).toFloat())
                if (i > 0 && p.segment == samples[i - 1].segment && p.time - samples[i - 1].time < 500)
                    drawLine(color, previous!!, point, 2.dp.toPx())
                else drawCircle(color, 2.dp.toPx(), point)
                previous = point
            }
        }
        if (samples.isNotEmpty()) Text(low.volts() + "     −${seconds}秒 → 現在")
        Text("直近5秒", style = MaterialTheme.typography.titleMedium)
        Text(s.recent.summary())
        Text("監視開始・リセット以降", style = MaterialTheme.typography.titleMedium)
        Text(s.stats.summary())
        OutlinedButton(onClick = manager::resetStats) { Text("累計統計をリセット") }
        Text("接続・校正・警告は「設定」→「バッテリー監視」で変更できます。")
    }
}

@Composable
private fun Toggle(label: String, enabled: Boolean, change: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Switch(enabled, change)
        Text(label)
    }
}

@Composable
fun BatterySettingsPane(manager: UsbSerialManager?) {
    if (manager == null) return
    val saved by manager.settings.collectAsState()
    val devices by manager.targets.collectAsState()
    val state by manager.state.collectAsState()
    var config by remember(saved) { mutableStateOf(saved) }
    var path by remember { mutableStateOf<String?>(null) }
    var factor by remember { mutableStateOf(saved.factor.toString()) }
    var tester by remember { mutableStateOf("") }
    var low by remember { mutableStateOf(saved.low.toString()) }
    var high by remember { mutableStateOf(saved.high.toString()) }
    var margin by remember { mutableStateOf(saved.margin.toString()) }
    var seconds by remember { mutableStateOf(saved.seconds.toString()) }
    var message by remember { mutableStateOf("") }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        if (!it) message = "通知は許可されていません。警告は画面で確認してください。"
    }
    LaunchedEffect(manager) { manager.refresh() }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("バッテリー監視", style = MaterialTheme.typography.titleMedium)
            Toggle("USB電圧監視", config.enabled) { config = config.copy(enabled = it) }
            Toggle("自動再接続", config.reconnect) { config = config.copy(reconnect = it) }
            Text("USB  ${state.link.label}  /  ${config.model.ifEmpty { "未選択" }}")
            OutlinedButton(onClick = manager::refresh) { Text("USB機器を再検索") }
            devices.forEach { device ->
                val selected = config.model == device.model && (path == device.path ||
                    !config.requirePath && path == null && devices.count { it.model == device.model } == 1)
                FilterChip(selected, {
                    path = device.path
                    config = config.copy(model = device.model, requirePath = devices.count { it.model == device.model } > 1)
                },
                    { Text("${device.name}  ${device.model}\n${device.path}") })
            }
            Button(onClick = {
                config = config.copy(enabled = true)
                manager.apply(saved.copy(enabled = true, model = config.model, reconnect = config.reconnect,
                    requirePath = config.requirePath), path)
                message = "接続設定を保存しました。受信値を確認してください。"
            }, enabled = config.model.isNotEmpty()) { Text("保存して接続テスト（監視ON）") }
            Text("Arduino  ${state.raw.volts()}  →  校正後  ${state.voltage.volts()}")
            Text("Arduino側でも校正した場合は二重補正に注意してください。")
            OutlinedTextField(tester, { tester = it }, label = { Text("テスター測定値（V）") }, singleLine = true)
            Row {
                TextButton(onClick = {
                    val raw = state.raw ?: 0.0
                    val measured = tester.toDoubleOrNull() ?: 0.0
                    if (raw > 0 && measured > 0 && measured <= 27.73) factor = (measured / raw).toString()
                    else message = "受信中にテスターの正の測定値を入力してください。"
                }) { Text("係数を計算") }
                TextButton(onClick = { factor = "1.0" }) { Text("1.0に戻す") }
            }
            OutlinedTextField(factor, { factor = it }, label = { Text("校正係数（0.01〜10）") }, singleLine = true)
            Toggle("電圧・通信断警告", config.alerts) {
                config = config.copy(alerts = it)
                if (it && android.os.Build.VERSION.SDK_INT >= 33)
                    permission.launch(android.Manifest.permission.POST_NOTIFICATIONS)
            }
            Text("メーカー指定値とBMS仕様を確認して設定してください。リレーは操作しません。")
            OutlinedTextField(low, { low = it }, label = { Text("低電圧（V）") }, singleLine = true)
            OutlinedTextField(high, { high = it }, label = { Text("過電圧（V）") }, singleLine = true)
            OutlinedTextField(margin, { margin = it }, label = { Text("ヒステリシス（V）") }, singleLine = true)
            OutlinedTextField(seconds, { seconds = it }, label = { Text("判定継続時間（1〜3600秒）") }, singleLine = true)
            Button(onClick = {
                val next = config.copy(factor = factor.toDoubleOrNull() ?: Double.NaN,
                    low = low.toDoubleOrNull() ?: Double.NaN, high = high.toDoubleOrNull() ?: Double.NaN,
                    margin = margin.toDoubleOrNull() ?: Double.NaN, seconds = seconds.toIntOrNull() ?: 0)
                message = when {
                    !config.enabled -> {
                        manager.apply(if (next.valid()) next else saved.copy(enabled = false), null)
                        "監視を停止しました"
                    }
                    !next.valid() -> "係数・秒数と閾値（0〜27.73 V、閾値差はヒステリシスの2倍超）を確認してください"
                    next.model.isEmpty() -> "USB機器を選択してください"
                    else -> { manager.apply(next, path); "保存しました" }
                }
            }) { Text("監視設定を保存") }
            Text(message)
        }
    }
}
