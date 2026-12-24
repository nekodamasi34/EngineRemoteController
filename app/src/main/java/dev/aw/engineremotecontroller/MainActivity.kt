package dev.aw.engineremotecontroller

import android.Manifest
import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import java.util.Locale

data class DeviceUi(
    val name: String,
    val address: String
)

data class EngineAction(
    val title: String,
    val channel: Int,
    val defaultSeconds: String,
    val summary: String,
    val description: String,
    val dangerous: Boolean = false
)

val engineActions = listOf(
    EngineAction(
        title = "イグニッション",
        channel = 1,
        defaultSeconds = "1.0",
        summary = "CH1 / 始動系",
        description = "指定秒数だけON→OFF",
        dangerous = true
    ),
    EngineAction(
        title = "エンジン切",
        channel = 2,
        defaultSeconds = "1.0",
        summary = "CH2 / 停止系",
        description = "指定秒数だけON→OFF",
        dangerous = true
    ),
    EngineAction(
        title = "アラーム",
        channel = 3,
        defaultSeconds = "1.0",
        summary = "CH3 / DCモーター",
        description = "指定秒数だけON→OFF"
    ),
    EngineAction(
        title = "チョークA",
        channel = 5,
        defaultSeconds = "0.5",
        summary = "CH5 / A方向",
        description = "強める方向・弱める方向のどちらか"
    ),
    EngineAction(
        title = "チョークB",
        channel = 6,
        defaultSeconds = "0.5",
        summary = "CH6 / B方向",
        description = "A方向とは逆向き"
    )
)

enum class EnginePane(val title: String) {
    CONNECTION("接続"),
    OPERATION("操作"),
    AI_MONITOR("AI監視"),
    BATTERY("電圧"),
    SETTINGS("設定"),
    LOG("ログ")
}

class MainActivity : ComponentActivity() {
    private lateinit var relayManager: BluetoothRelayManager
    private lateinit var relayController: RelayController
    private var relayService by mutableStateOf<RelayService?>(null)
    private var serviceBound = false
    private var activityClosing = false
    private var remoteUrl by mutableStateOf("")
    private var remoteDeviceId by mutableStateOf("engine-1")
    private var remoteToken by mutableStateOf("")
    private var remoteRunning by mutableStateOf(false)
    private var remoteStatus by mutableStateOf("遠隔待受停止中")

    private val serviceListener: (RelayUpdate) -> Unit = { update ->
        runOnUiThread {
            if (!activityClosing && ::relayController.isInitialized && relayController.isCurrent(update)) {
                val wasConnected = isConnected
                isConnected = update.state.connected
                engineActionRunning = update.state.busy
                runningActionTitle = update.state.actionTitle
                runningRemainingText = update.state.remainingMillis?.let {
                    String.format(Locale.US, "%.1f 秒", it / 1000.0)
                } ?: "-"
                update.state.channels.forEachIndexed { index, state -> relayStates[index] = state }
                statusText = update.state.status
                update.log?.let { if (logs.lastOrNull() != it) addLog(it) }
                remoteRunning = relayService?.remoteRunning == true
                remoteStatus = relayService?.remoteStatus ?: "遠隔待受停止中"
                if (!wasConnected && isConnected) currentPane = EnginePane.OPERATION
            }
        }
    }

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            val service = (binder as RelayService.LocalBinder).service
            relayService = service
            relayController = service.controller
            service.addListener(serviceListener)
        }
        override fun onServiceDisconnected(name: ComponentName?) {
            relayService = null
            isConnected = false
            remoteRunning = false
            remoteStatus = "サービスが終了しました。待受を開始し直してください"
        }
    }

    private val deviceList = mutableStateListOf<DeviceUi>()
    private val relayStates = mutableStateListOf(
        RelayChannelState.UNKNOWN, RelayChannelState.UNKNOWN, RelayChannelState.UNKNOWN, RelayChannelState.UNKNOWN,
        RelayChannelState.UNKNOWN, RelayChannelState.UNKNOWN, RelayChannelState.UNKNOWN, RelayChannelState.UNKNOWN
    )
    private val logs = mutableStateListOf<String>()

    private var selectedAddress by mutableStateOf<String?>(null)
    private var isConnected by mutableStateOf(false)
    private var statusText by mutableStateOf("未接続")
    private var permissionGranted by mutableStateOf(false)
    private var currentPane by mutableStateOf(EnginePane.OPERATION)

    private val actionSeconds = mutableStateListOf(
        "1.0",  // イグニッション
        "1.0",  // エンジン切
        "1.0",  // アラーム
        "0.5",  // チョークA
        "0.5"   // チョークB
    )

    private var engineActionRunning by mutableStateOf(false)
    private var runningActionTitle by mutableStateOf<String?>(null)
    private var runningRemainingText by mutableStateOf("-")

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            permissionGranted = hasBluetoothPermissions()
            if (permissionGranted) {
                addLog("Bluetooth権限が許可された")
                refreshBondedDevices()
            } else {
                statusText = "権限が未許可"
                addLog("Bluetooth権限が許可されなかった")
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        savedInstanceState?.getString("currentPane")?.let { savedPane ->
            EnginePane.entries.find { it.name == savedPane }?.let { currentPane = it }
        }

        relayManager = BluetoothRelayManager(applicationContext)
        val saved = RemoteSettings(this).load()
        remoteUrl = saved.baseUrl
        remoteDeviceId = saved.deviceId
        remoteToken = saved.token
        selectedAddress = saved.bluetoothAddress.ifBlank { null }
        serviceBound = bindService(Intent(this, RelayService::class.java), serviceConnection, Context.BIND_AUTO_CREATE)
        permissionGranted = hasBluetoothPermissions()

        if (permissionGranted) {
            refreshBondedDevices()
        }

        setContent {
            MaterialTheme {
                RelayApp()
            }
        }
    }

    override fun onStart() {
        super.onStart()
        if (AiSettings(this).load().enabled && !AiMonitorService.status.value.running) {
            runCatching { ContextCompat.startForegroundService(this, Intent(this, AiMonitorService::class.java)) }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("currentPane", currentPane.name)
    }

    override fun onDestroy() {
        activityClosing = true
        relayService?.removeListener(serviceListener)
        if (serviceBound) unbindService(serviceConnection)
        super.onDestroy()
    }

    private fun hasBluetoothPermissions(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            return true
        }

        val connectGranted = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.BLUETOOTH_CONNECT
        ) == PackageManager.PERMISSION_GRANTED

        val scanGranted = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.BLUETOOTH_SCAN
        ) == PackageManager.PERMISSION_GRANTED

        return connectGranted && scanGranted
    }

    private fun requestBluetoothPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            permissionLauncher.launch(
                arrayOf(
                    Manifest.permission.BLUETOOTH_CONNECT,
                    Manifest.permission.BLUETOOTH_SCAN
                )
            )
        } else {
            permissionGranted = true
            refreshBondedDevices()
        }
    }

    private fun addLog(message: String) {
        logs.add(message)
        while (logs.size > 30) {
            logs.removeAt(0)
        }
    }

    @SuppressLint("MissingPermission")
    private fun refreshBondedDevices() {
        if (!hasBluetoothPermissions()) {
            permissionGranted = false
            statusText = "権限が未許可"
            return
        }

        val bonded = relayManager.getBondedDevices().map {
            DeviceUi(
                name = it.name ?: "名前なし",
                address = it.address
            )
        }

        deviceList.clear()
        deviceList.addAll(bonded)

        if (selectedAddress == null || bonded.none { it.address == selectedAddress }) {
            selectedAddress = bonded.firstOrNull()?.address
        }

        statusText = if (bonded.isEmpty()) {
            "ペアリング済み機器が見つからない"
        } else {
            "機器一覧更新済み"
        }

        addLog("ペアリング済み機器: ${bonded.size}件")
    }

    private fun connectSelectedDevice() {
        if (relayService == null) { statusText = "サービス準備中"; return }
        val address = selectedAddress
        if (address == null) {
            statusText = "機器を選んでね"
            addLog("接続失敗: 機器未選択")
            return
        }

        val selectedName = deviceList.firstOrNull { it.address == address }?.name ?: address
        relayService?.connect(address, selectedName)
    }

    private fun disconnectDevice() {
        relayService?.stopRemote()
        if (!::relayController.isInitialized) return
        relayController.disconnect()
    }

    private fun runTimedAction(
        action: EngineAction,
        secondsText: String
    ) {
        if (!isConnected) {
            statusText = "未接続"
            addLog("${action.title}失敗: 未接続")
            currentPane = EnginePane.CONNECTION
            return
        }

        if (engineActionRunning) {
            addLog("${action.title}失敗: 他の操作を実行中")
            return
        }

        if (relayStates.any { it == RelayChannelState.UNKNOWN }) {
            statusText = "リレー状態不明 / 全OFFを再送してね"
            addLog("${action.title}失敗: リレー状態不明")
            return
        }

        val seconds = secondsText.toDoubleOrNull()
        if (seconds == null || !seconds.isFinite() || seconds <= 0.0) {
            statusText = "秒数を正しく入力してね"
            addLog("${action.title}失敗: 秒数が不正")
            return
        }

        val clampedSeconds = seconds.coerceIn(0.1, 5.0)
        val totalMillis = (clampedSeconds * 1000.0).toLong()

        relayController.runTimedAction(action.title, action.channel, totalMillis)
    }

    private fun emergencyAllOff() {
        if (!isConnected) {
            statusText = "未接続"
            addLog("全OFF失敗: 未接続")
            return
        }

        relayController.emergencyAllOff()
    }

    private fun startRemoteReceiver() {
        if (relayService == null) { remoteStatus = "サービス準備中"; return }
        if (!hasBluetoothPermissions()) { requestBluetoothPermission(); return }
        try {
            require(!engineActionRunning) { "操作完了後に待受を開始してください" }
            val config = RemoteConfig(remoteUrl.trim(), remoteDeviceId.trim(), remoteToken.trim(), selectedAddress ?: "")
            RemoteSettings(this).save(config)
            if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
            ContextCompat.startForegroundService(this, Intent(this, RelayService::class.java).setAction(RelayService.START_REMOTE))
            remoteStatus = "遠隔待受を開始しています"
        } catch (e: Exception) {
            remoteStatus = e.message ?: "遠隔待受を開始できませんでした"
        }
    }

    private val notificationPermissionLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    private fun RelayApp() {
        val selectedDevice = deviceList.firstOrNull { it.address == selectedAddress }
        val latestLogs = logs.takeLast(20).reversed()
        val paneState = rememberSaveableStateHolder()

        Scaffold(
            topBar = {
                CenterAlignedTopAppBar(
                    title = { Text("Engine Remote Controller") }
                )
            },
            bottomBar = {
                PaneSwitcher(
                    currentPane = currentPane,
                    onPaneSelected = { currentPane = it }
                )
            }
        ) { innerPadding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .padding(12.dp)
            ) {
                CompactStatusHeader(
                    isConnected = isConnected,
                    permissionGranted = permissionGranted,
                    statusText = statusText,
                    selectedDeviceName = selectedDevice?.name ?: "未選択"
                )

                Spacer(modifier = Modifier.height(8.dp))

                when (currentPane) {
                    EnginePane.CONNECTION -> ConnectionPane(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                    )

                    EnginePane.OPERATION -> OperationPane(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                    )

                    EnginePane.AI_MONITOR -> paneState.SaveableStateProvider(EnginePane.AI_MONITOR.name) {
                        AiMonitorPane(modifier = Modifier.weight(1f).fillMaxWidth())
                    }

                    EnginePane.BATTERY -> BatteryScreen(relayService?.battery, Modifier.weight(1f).fillMaxWidth())
                    EnginePane.SETTINGS -> SettingsPane(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                    )

                    EnginePane.LOG -> LogPane(
                        latestLogs = latestLogs,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                    )
                }
            }
        }
    }

    @Composable
    private fun ConnectionPane(modifier: Modifier = Modifier) {
        LazyColumn(
            modifier = modifier,
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item(key = "connection_buttons") {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            text = "Bluetooth接続",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold
                        )

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedButton(
                                onClick = { requestBluetoothPermission() },
                                modifier = Modifier.weight(1f)
                            ) {
                                Text("権限")
                            }

                            OutlinedButton(
                                onClick = { refreshBondedDevices() },
                                modifier = Modifier.weight(1f)
                            ) {
                                Text("再読込")
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Button(
                                onClick = { connectSelectedDevice() },
                                modifier = Modifier.weight(1f),
                                enabled = permissionGranted && selectedAddress != null && !isConnected && !engineActionRunning
                            ) {
                                Text("接続")
                            }

                            OutlinedButton(
                                onClick = { disconnectDevice() },
                                modifier = Modifier.weight(1f),
                                enabled = isConnected && !(engineActionRunning && runningActionTitle == null)
                            ) {
                                Text("切断")
                            }
                        }
                    }
                }
            }

            item(key = "device_title") {
                SectionTitle("ペアリング済み機器")
            }

            if (deviceList.isEmpty()) {
                item(key = "device_empty") {
                    InfoCard("端末設定で先にペアリングしてから再読込してね")
                }
            } else {
                items(
                    items = deviceList,
                    key = { device -> "device-${device.address}" }
                ) { device ->
                    DeviceCard(
                        device = device,
                        selected = selectedAddress == device.address,
                        onSelect = { selectedAddress = device.address }
                    )
                }
            }
        }
    }

    @Composable
    private fun OperationPane(modifier: Modifier = Modifier) {
        val mainActions = engineActions.take(3)
        val chokeA = engineActions[3]
        val chokeB = engineActions[4]

        Column(
            modifier = modifier,
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(IntrinsicSize.Min),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                RunningMiniCard(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                )
                EmergencyStopCard(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                )
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight(),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    mainActions.forEachIndexed { index, action ->
                        OperationActionCard(
                            action = action,
                            secondsText = actionSeconds[index],
                            enabled = isConnected && !engineActionRunning && relayStates.none { it == RelayChannelState.UNKNOWN },
                            running = runningActionTitle == action.title,
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f),
                            onRun = {
                                runTimedAction(
                                    action = action,
                                    secondsText = actionSeconds[index]
                                )
                            }
                        )
                    }
                }

                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight(),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    ChokeControlCard(
                        chokeA = chokeA,
                        chokeB = chokeB,
                        chokeASeconds = actionSeconds[3],
                        chokeBSeconds = actionSeconds[4],
                        enabled = isConnected && !engineActionRunning && relayStates.none { it == RelayChannelState.UNKNOWN },
                        runningTitle = runningActionTitle,
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f)
                    )

                    ChannelStateMiniCard(
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        }
    }

    @Composable
    private fun EmergencyStopCard(modifier: Modifier = Modifier) {
        Card(modifier = modifier) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = "非常停止",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "全リレーOFF",
                        style = MaterialTheme.typography.bodySmall
                    )
                }

                Button(
                    onClick = { emergencyAllOff() },
                    modifier = Modifier.size(112.dp),
                    enabled = isConnected,
                    shape = CircleShape,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    )
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        Text(
                            text = "STOP",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Black,
                            textAlign = TextAlign.Center
                        )
                        Text(
                            text = "全OFF",
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.Bold,
                            textAlign = TextAlign.Center
                        )
                    }
                }
            }
        }
    }

    @Composable
    private fun RunningMiniCard(modifier: Modifier = Modifier) {
        Card(modifier = modifier) {
            Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = "実行状態",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )

                if (engineActionRunning) {
                    Text(
                        text = runningActionTitle ?: statusText,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "残り $runningRemainingText",
                        style = MaterialTheme.typography.bodySmall
                    )
                } else {
                    Text(
                        text = if (relayStates.any { it == RelayChannelState.UNKNOWN }) "状態不明" else "待機中",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = when {
                            !isConnected -> "接続してください"
                            relayStates.any { it == RelayChannelState.UNKNOWN } -> "全OFFを再送してください"
                            else -> "操作できます"
                        },
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
        }
    }

    @Composable
    private fun OperationActionCard(
        action: EngineAction,
        secondsText: String,
        enabled: Boolean,
        running: Boolean,
        modifier: Modifier = Modifier,
        onRun: () -> Unit
    ) {
        Card(modifier = modifier) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(12.dp),
                verticalArrangement = Arrangement.SpaceBetween
            ) {
                Column(
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        text = action.title,
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "${action.summary} / ${secondsText.ifBlank { "?" }}秒",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Text(
                        text = action.description,
                        style = MaterialTheme.typography.bodySmall
                    )
                }

                Button(
                    onClick = onRun,
                    modifier = Modifier.fillMaxWidth(),
                    enabled = enabled,
                    colors = if (action.dangerous) {
                        ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.error,
                            contentColor = MaterialTheme.colorScheme.onError
                        )
                    } else {
                        ButtonDefaults.buttonColors()
                    }
                ) {
                    Text(if (running) "実行中" else "実行")
                }
            }
        }
    }

    @Composable
    private fun ChokeControlCard(
        chokeA: EngineAction,
        chokeB: EngineAction,
        chokeASeconds: String,
        chokeBSeconds: String,
        enabled: Boolean,
        runningTitle: String?,
        modifier: Modifier = Modifier
    ) {
        Card(modifier = modifier) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Column(
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        text = "チョーク調整",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "A/Bのどちらかが強く、もう片方が弱くする方向",
                        style = MaterialTheme.typography.bodySmall
                    )
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    ChokeDirectionButton(
                        label = "A方向",
                        action = chokeA,
                        secondsText = chokeASeconds,
                        enabled = enabled,
                        running = runningTitle == chokeA.title,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight(),
                        onRun = {
                            runTimedAction(
                                action = chokeA,
                                secondsText = chokeASeconds
                            )
                        }
                    )

                    ChokeDirectionButton(
                        label = "B方向",
                        action = chokeB,
                        secondsText = chokeBSeconds,
                        enabled = enabled,
                        running = runningTitle == chokeB.title,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight(),
                        onRun = {
                            runTimedAction(
                                action = chokeB,
                                secondsText = chokeBSeconds
                            )
                        }
                    )
                }
            }
        }
    }

    @Composable
    private fun ChokeDirectionButton(
        label: String,
        action: EngineAction,
        secondsText: String,
        enabled: Boolean,
        running: Boolean,
        modifier: Modifier = Modifier,
        onRun: () -> Unit
    ) {
        Button(
            onClick = onRun,
            modifier = modifier,
            enabled = enabled
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Text(
                    text = label,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center
                )
                Text(
                    text = "CH${action.channel}",
                    style = MaterialTheme.typography.bodySmall,
                    textAlign = TextAlign.Center
                )
                Text(
                    text = if (running) "実行中" else "${secondsText.ifBlank { "?" }}秒",
                    style = MaterialTheme.typography.bodySmall,
                    textAlign = TextAlign.Center
                )
            }
        }
    }

    @Composable
    private fun ChannelStateMiniCard(modifier: Modifier = Modifier) {
        val visibleChannels = (1..8).toList()

        Card(modifier = modifier) {
            Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = "CH状態 1〜8",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )

                visibleChannels.chunked(4).forEach { rowChannels ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(1.dp)
                    ) {
                        rowChannels.forEach { ch ->
                            Box(modifier = Modifier.weight(1f)) {
                                ChannelStateChip(
                                    ch = ch,
                                    state = relayStates[ch - 1]
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun SettingsPane(modifier: Modifier = Modifier) {
        var remoteTokenVisible by remember { mutableStateOf(false) }

        LazyColumn(
            modifier = modifier,
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item(key = "camera_settings") { CameraSettingsPane { relayService?.cameraManager } }
            item(key = "battery_settings") { BatterySettingsPane(relayService?.battery) }
            item(key = "remote_settings") {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        SectionTitle("Cloudflare遠隔待受")
                        Text("接続タブでBluetooth機器を選び、公開したサイトURLと端末キーを設定してください。")
                        OutlinedTextField(value = remoteUrl, onValueChange = { remoteUrl = it }, label = { Text("サイトURL（https://…）") }, singleLine = true, enabled = !remoteRunning, modifier = Modifier.fillMaxWidth())
                        OutlinedTextField(value = remoteDeviceId, onValueChange = { remoteDeviceId = it }, label = { Text("端末ID") }, singleLine = true, enabled = !remoteRunning, modifier = Modifier.fillMaxWidth())
                        OutlinedTextField(
                            value = remoteToken,
                            onValueChange = { remoteToken = it },
                            label = { Text("端末キー") },
                            singleLine = true,
                            visualTransformation = if (remoteTokenVisible) VisualTransformation.None else PasswordVisualTransformation(),
                            trailingIcon = {
                                TextButton(onClick = { remoteTokenVisible = !remoteTokenVisible }) {
                                    Text(if (remoteTokenVisible) "非表示" else "表示")
                                }
                            },
                            enabled = !remoteRunning,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Text(remoteStatus, style = MaterialTheme.typography.bodySmall)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = { startRemoteReceiver() }, enabled = !remoteRunning && !engineActionRunning) { Text("保存して待受開始") }
                            OutlinedButton(onClick = { relayService?.stopRemote() }, enabled = remoteRunning) { Text("待受停止・全OFF") }
                        }
                        Text("待受中は画面を閉じても動作します。端末の再起動後は手動で待受を開始してください。", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
            item {
                InfoCard("各操作のON時間を設定するよ。操作画面のボタンはこの秒数で動作する。入力値は0.1〜5.0秒に丸める。")
            }

            item {
                SectionTitle("動作秒数")
            }

            items(
                items = engineActions.mapIndexed { index, action -> index to action },
                key = { (_, action) -> "settings-${action.channel}" }
            ) { (index, action) ->
                SettingSecondsCard(
                    action = action,
                    secondsText = actionSeconds[index],
                    onSecondsChange = { actionSeconds[index] = it }
                )
            }
        }
    }

    @Composable
    private fun SettingSecondsCard(
        action: EngineAction,
        secondsText: String,
        onSecondsChange: (String) -> Unit
    ) {
        Card(
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = action.title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )

                Text(action.summary)

                OutlinedTextField(
                    value = secondsText,
                    onValueChange = onSecondsChange,
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("動作秒数") },
                    placeholder = { Text(action.defaultSeconds) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal)
                )
            }
        }
    }

    @Composable
    private fun LogPane(
        latestLogs: List<String>,
        modifier: Modifier = Modifier
    ) {
        LazyColumn(
            modifier = modifier,
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item(key = "log_title") {
                SectionTitle("ログ")
            }

            if (latestLogs.isEmpty()) {
                item(key = "log_empty") {
                    InfoCard("まだログなし")
                }
            } else {
                items(
                    items = latestLogs.mapIndexed { index, line -> index to line },
                    key = { (index, line) -> "log-$index-$line" }
                ) { (_, line) ->
                    LogCard(line)
                }
            }
        }
    }
}

@Composable
private fun PaneSwitcher(
    currentPane: EnginePane,
    onPaneSelected: (EnginePane) -> Unit
) {
    NavigationBar {
        EnginePane.entries.forEach { pane ->
            NavigationBarItem(
                selected = currentPane == pane,
                onClick = { onPaneSelected(pane) },
                icon = {},
                label = { Text(pane.title, maxLines = 1) }
            )
        }
    }
}

@Composable
private fun SectionTitle(title: String) {
    Text(
        text = title,
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.Bold
    )
}

@Composable
private fun InfoCard(message: String) {
    Card(
        modifier = Modifier.fillMaxWidth()
    ) {
        Text(
            text = message,
            modifier = Modifier.padding(16.dp)
        )
    }
}

@Composable
private fun LogCard(message: String) {
    Card(
        modifier = Modifier.fillMaxWidth()
    ) {
        Text(
            text = message,
            modifier = Modifier.padding(12.dp),
            style = MaterialTheme.typography.bodyMedium
        )
    }
}

@Composable
private fun CompactStatusHeader(
    isConnected: Boolean,
    permissionGranted: Boolean,
    statusText: String,
    selectedDeviceName: String
) {
    Card(
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically
            ) {
                ConnectionDot(isConnected = isConnected)
                Spacer(modifier = Modifier.width(8.dp))
                Column {
                    Text(
                        text = if (isConnected) "接続中" else "未接続",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = selectedDeviceName,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }

            Column(
                horizontalAlignment = Alignment.End
            ) {
                StatusChip("権限: ${if (permissionGranted) "OK" else "未許可"}")
                Text(
                    text = statusText,
                    style = MaterialTheme.typography.bodySmall
                )
            }
        }
    }
}

@Composable
private fun ConnectionDot(isConnected: Boolean) {
    Box(
        modifier = Modifier
            .size(14.dp)
            .clip(CircleShape)
            .background(
                if (isConnected) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.error
                }
            )
    )
}

@Composable
private fun StatusChip(text: String) {
    Surface(
        shape = RoundedCornerShape(999.dp),
        tonalElevation = 2.dp
    ) {
        Text(
            text = text,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
            style = MaterialTheme.typography.bodySmall
        )
    }
}

@Composable
private fun ChannelStateChip(
    ch: Int,
    state: RelayChannelState
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(999.dp),
        tonalElevation = if (state == RelayChannelState.ON) 4.dp else 1.dp
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center
        ) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(
                        when (state) {
                            RelayChannelState.ON -> MaterialTheme.colorScheme.primary
                            RelayChannelState.OFF -> MaterialTheme.colorScheme.outline
                            RelayChannelState.UNKNOWN -> MaterialTheme.colorScheme.error
                        }
                    )
            )

            Spacer(modifier = Modifier.width(4.dp))

            Text(
                text = "CH$ch ${when (state) {
                    RelayChannelState.ON -> "ON"
                    RelayChannelState.OFF -> "OFF"
                    RelayChannelState.UNKNOWN -> "不明"
                }}",
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.Bold,
                fontSize = 10.sp,
            )
        }
    }
}

@Composable
private fun DeviceCard(
    device: DeviceUi,
    selected: Boolean,
    onSelect: () -> Unit
) {
    val borderModifier = if (selected) {
        Modifier.border(
            width = 2.dp,
            color = MaterialTheme.colorScheme.primary,
            shape = RoundedCornerShape(12.dp)
        )
    } else {
        Modifier
    }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .then(borderModifier)
            .clickable { onSelect() }
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            RadioButton(
                selected = selected,
                onClick = onSelect
            )

            Spacer(modifier = Modifier.width(8.dp))

            Column {
                Text(
                    text = device.name,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = device.address,
                    style = MaterialTheme.typography.bodySmall
                )
            }
        }
    }
}
