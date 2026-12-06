package com.drivetracker.tpms

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.drivetracker.auto.CarConnectionMonitor
import com.drivetracker.ui.theme.*
import com.google.accompanist.permissions.ExperimentalPermissionsApi
import com.google.accompanist.permissions.isGranted
import com.google.accompanist.permissions.rememberPermissionState
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import javax.inject.Inject

@HiltViewModel
class TpmsViewModel @Inject constructor(
    private val scanner: TpmsScanner,
    private val store: TpmsStore,
) : ViewModel() {
    val sensors: StateFlow<List<TpmsSensor>> =
        scanner.sensors.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val scanning: StateFlow<Boolean> =
        scanner.active.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)
    val carConnected: StateFlow<Boolean> =
        CarConnectionMonitor.connected.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)
    val config: StateFlow<TpmsConfig> =
        store.config.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), TpmsConfig())

    fun setManualScan(on: Boolean) = scanner.setManualScan(on)
    fun assign(mac: String, wheel: Wheel) = store.assign(mac, wheel)
    fun setConfig(c: TpmsConfig) = store.setConfig(c)
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalPermissionsApi::class)
@Composable
fun TpmsScreen(onBack: () -> Unit, viewModel: TpmsViewModel = hiltViewModel()) {
    val sensors by viewModel.sensors.collectAsState()
    val scanning by viewModel.scanning.collectAsState()
    val carConnected by viewModel.carConnected.collectAsState()
    val config by viewModel.config.collectAsState()

    val needsScanPerm = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    val scanPerm = if (needsScanPerm)
        rememberPermissionState(android.Manifest.permission.BLUETOOTH_SCAN) else null
    val granted = scanPerm?.status?.isGranted ?: true

    DisposableEffect(Unit) { onDispose { viewModel.setManualScan(false) } }

    var assignWheel by remember { mutableStateOf<Wheel?>(null) }

    // Ticks every second so each sensor's "updated Xs ago" age stays live (vendor app shows this too).
    var nowMs by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) { nowMs = System.currentTimeMillis(); kotlinx.coroutines.delay(1000) }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Tyre Pressure", color = TextPrimary, fontWeight = FontWeight.Bold) },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.Filled.ArrowBack, "Back", tint = TextPrimary) }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = DarkBackground),
            )
        },
        containerColor = DarkBackground,
    ) { pad ->
        if (!granted) {
            Box(Modifier.padding(pad).fillMaxSize()) { PermissionPrompt { scanPerm?.launchPermissionRequest() } }
            return@Scaffold
        }
        Column(
            Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp),
        ) {
            // Scan status / control.
            if (carConnected) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 12.dp)) {
                    Box(Modifier.size(8.dp).background(Color(0xFF34C759), RoundedCornerShape(4.dp)))
                    Spacer(Modifier.width(8.dp))
                    Text("Android Auto connected — scanning live", color = TextPrimary, fontSize = 13.sp)
                }
            } else {
                Button(
                    onClick = { viewModel.setManualScan(!scanning) },
                    modifier = Modifier.fillMaxWidth().height(48.dp).padding(top = 12.dp),
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = if (scanning) CardBackground else AccentTeal),
                ) {
                    if (scanning) {
                        CircularProgressIndicator(Modifier.size(18.dp), color = AccentTeal, strokeWidth = 2.dp)
                        Spacer(Modifier.width(8.dp))
                        Text("Scanning — tap to stop", color = TextPrimary, fontWeight = FontWeight.SemiBold)
                    } else {
                        Text("Scan for sensors", color = Color.White, fontWeight = FontWeight.Bold)
                    }
                }
            }

            Spacer(Modifier.height(16.dp))
            CarDiagram(sensors, config, nowMs) { assignWheel = it }

            Spacer(Modifier.height(20.dp))
            AlertSettings(config, onChange = viewModel::setConfig)

            Spacer(Modifier.height(16.dp))
            ScanSettings(config, onChange = viewModel::setConfig)

            // Other Treel sensors nearby (neighbours' cars): kept separate, never alerted on.
            val unassigned = sensors.filter { it.wheel == Wheel.OTHER }
            if (unassigned.isNotEmpty()) {
                Spacer(Modifier.height(20.dp))
                Text("Other sensors nearby (${unassigned.size})", color = TextSecondary, fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold)
                Text("Tap a wheel above to add one to your car.", color = TextSecondary, fontSize = 11.sp)
                Spacer(Modifier.height(8.dp))
                unassigned.forEach { s -> UnassignedRow(s, config) }
            }
            Spacer(Modifier.height(32.dp))
        }
    }

    // Tap a wheel slot -> choose which detected sensor feeds it.
    assignWheel?.let { wheel ->
        PickSensorDialog(
            title = "Assign ${wheel.label}",
            sensors = sensors, config = config,
            onPick = { viewModel.assign(it.mac, wheel); assignWheel = null },
            onClear = {
                sensors.firstOrNull { it.wheel == wheel }?.let { viewModel.assign(it.mac, Wheel.OTHER) }
                assignWheel = null
            },
            onDismiss = { assignWheel = null },
        )
    }
}

/** PSI colour relative to the user's target band. */
private fun bandColor(psi: Int, cfg: TpmsConfig): Color = when {
    cfg.tooLow(psi) -> Color(0xFFFF3B30)
    cfg.tooHigh(psi) -> Color(0xFFFF9500)
    else -> Color(0xFF34C759)
}

@Composable
private fun CarDiagram(sensors: List<TpmsSensor>, cfg: TpmsConfig, nowMs: Long, onTap: (Wheel) -> Unit) {
    fun of(w: Wheel) = sensors.firstOrNull { it.wheel == w }
    Card(shape = RoundedCornerShape(20.dp), colors = CardDefaults.cardColors(containerColor = CardBackground)) {
        Column(Modifier.padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                WheelSlot(Wheel.FRONT_LEFT, of(Wheel.FRONT_LEFT), cfg, nowMs, onTap)
                WheelSlot(Wheel.FRONT_RIGHT, of(Wheel.FRONT_RIGHT), cfg, nowMs, onTap)
            }
            // Car body.
            Box(
                Modifier.padding(vertical = 10.dp).width(96.dp).height(80.dp)
                    .background(DarkBackground, RoundedCornerShape(16.dp))
                    .border(1.dp, TextSecondary.copy(alpha = 0.4f), RoundedCornerShape(16.dp)),
                contentAlignment = Alignment.Center,
            ) { Text("FRONT", color = TextSecondary, fontSize = 9.sp) }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                WheelSlot(Wheel.REAR_LEFT, of(Wheel.REAR_LEFT), cfg, nowMs, onTap)
                WheelSlot(Wheel.REAR_RIGHT, of(Wheel.REAR_RIGHT), cfg, nowMs, onTap)
            }
            Spacer(Modifier.height(16.dp))
            WheelSlot(Wheel.SPARE, of(Wheel.SPARE), cfg, nowMs, onTap)
        }
    }
}

/** Short relative age: "now", "12s", "3m", "2h". */
private fun ago(ms: Long): String = when {
    ms < 2_000 -> "now"
    ms < 60_000 -> "${ms / 1000}s"
    ms < 3_600_000 -> "${ms / 60_000}m"
    else -> "${ms / 3_600_000}h"
}

@Composable
private fun WheelSlot(wheel: Wheel, s: TpmsSensor?, cfg: TpmsConfig, nowMs: Long, onTap: (Wheel) -> Unit) {
    val age = if (s == null) 0L else nowMs - s.lastSeenMs
    val stale = s != null && age > 120_000
    val color = if (s == null) TextSecondary else bandColor(s.reading.pressurePsi, cfg)
    Column(
        Modifier.width(84.dp).height(84.dp)
            .background(DarkBackground, RoundedCornerShape(14.dp))
            .border(2.dp, color.copy(alpha = if (stale) 0.35f else 1f), RoundedCornerShape(14.dp))
            .clickable { onTap(wheel) }
            .padding(6.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(wheel.code, color = TextSecondary, fontSize = 11.sp, fontWeight = FontWeight.Bold)
        if (s == null) {
            Text("tap to set", color = TextSecondary, fontSize = 10.sp, textAlign = TextAlign.Center)
        } else {
            Text("${s.reading.pressurePsi}", color = color, fontSize = 22.sp, fontWeight = FontWeight.Bold)
            Text("PSI · ${s.reading.tempC}°", color = TextSecondary, fontSize = 9.sp)
            Text(s.mac.takeLast(5), color = TextSecondary, fontSize = 8.sp)  // sensor ID, to re-map after a loss
            if (stale) Text("asleep · ${ago(age)}", color = Color(0xFFFF9500), fontSize = 8.sp)
            else Text(ago(age), color = TextSecondary, fontSize = 8.sp)
        }
    }
}

@Composable
private fun AlertSettings(cfg: TpmsConfig, onChange: (TpmsConfig) -> Unit) {
    Card(shape = RoundedCornerShape(16.dp), colors = CardDefaults.cardColors(containerColor = CardBackground)) {
        Column(Modifier.padding(16.dp)) {
            Text("Alerts", color = TextPrimary, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(12.dp))
            Stepper("Target", "${cfg.targetPsi} PSI",
                { onChange(cfg.copy(targetPsi = (cfg.targetPsi - 1).coerceAtLeast(10))) },
                { onChange(cfg.copy(targetPsi = (cfg.targetPsi + 1).coerceAtMost(80))) })
            Spacer(Modifier.height(8.dp))
            Stepper("Low warning", "below ${cfg.low()}",
                { onChange(cfg.copy(lowTolerancePsi = (cfg.lowTolerancePsi + 1).coerceAtMost(10))) },
                { onChange(cfg.copy(lowTolerancePsi = (cfg.lowTolerancePsi - 1).coerceAtLeast(1))) })
            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("High-pressure warning", color = TextPrimary, fontSize = 14.sp)
                    Text("Off ignores hot-tyre rise (low-only)", color = TextSecondary, fontSize = 11.sp)
                }
                Switch(checked = cfg.highAlertEnabled,
                    onCheckedChange = { onChange(cfg.copy(highAlertEnabled = it)) })
            }
            if (cfg.highAlertEnabled) {
                Spacer(Modifier.height(4.dp))
                Stepper("High warning", "above ${cfg.high()}",
                    { onChange(cfg.copy(highTolerancePsi = (cfg.highTolerancePsi + 1).coerceAtMost(20))) },
                    { onChange(cfg.copy(highTolerancePsi = (cfg.highTolerancePsi - 1).coerceAtLeast(2))) })
            }
            Spacer(Modifier.height(6.dp))
            Text(
                if (cfg.highAlertEnabled) "Warns below ${cfg.low()} or above ${cfg.high()} PSI"
                else "Warns below ${cfg.low()} PSI (high off)",
                color = TextSecondary, fontSize = 12.sp)
            Spacer(Modifier.height(14.dp))
            Text("Notify me", color = TextSecondary, fontSize = 12.sp)
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ModeChip("On", cfg.mode == AlertMode.ON) { onChange(cfg.copy(mode = AlertMode.ON)) }
                ModeChip("Off", cfg.mode == AlertMode.OFF) { onChange(cfg.copy(mode = AlertMode.OFF)) }
                ModeChip("Off till next AA", cfg.mode == AlertMode.OFF_UNTIL_AA) { onChange(cfg.copy(mode = AlertMode.OFF_UNTIL_AA)) }
            }
        }
    }
}

@Composable
private fun ScanSettings(cfg: TpmsConfig, onChange: (TpmsConfig) -> Unit) {
    Card(shape = RoundedCornerShape(16.dp), colors = CardDefaults.cardColors(containerColor = CardBackground)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Scanning", color = TextPrimary, fontSize = 16.sp, fontWeight = FontWeight.Bold)

            Text("Charging / Android Auto", color = TextSecondary, fontSize = 12.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ScanPower.values().forEach { p ->
                    ModeChip(p.label, cfg.scanPowerCharging == p) { onChange(cfg.copy(scanPowerCharging = p)) }
                }
            }

            Text("On battery (wireless AA, manual scan)", color = TextSecondary, fontSize = 12.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ScanPower.values().forEach { p ->
                    ModeChip(p.label, cfg.scanPowerBattery == p) { onChange(cfg.copy(scanPowerBattery = p)) }
                }
            }
        }
    }
}

@Composable
private fun Stepper(label: String, value: String, onMinus: () -> Unit, onPlus: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = TextPrimary, fontSize = 14.sp, modifier = Modifier.weight(1f))
        FilledIconButton(onClick = onMinus, modifier = Modifier.size(34.dp)) { Text("–", fontSize = 18.sp) }
        Text(value, color = TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center, modifier = Modifier.width(80.dp))
        FilledIconButton(onClick = onPlus, modifier = Modifier.size(34.dp)) { Text("+", fontSize = 18.sp) }
    }
}

@Composable
private fun ModeChip(label: String, selected: Boolean, onClick: () -> Unit) {
    FilterChip(selected = selected, onClick = onClick, label = { Text(label, fontSize = 12.sp) })
}

@Composable
private fun UnassignedRow(s: TpmsSensor, cfg: TpmsConfig) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 4.dp)
            .background(CardBackground, RoundedCornerShape(12.dp)).padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(s.mac, color = TextSecondary, fontSize = 11.sp)
            Text("${s.reading.pressurePsi} PSI · ${s.reading.tempC}° · ${s.rssi} dBm",
                color = TextPrimary, fontSize = 13.sp)
        }
    }
}

@Composable
private fun PickSensorDialog(
    title: String, sensors: List<TpmsSensor>, config: TpmsConfig,
    onPick: (TpmsSensor) -> Unit, onClear: () -> Unit, onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
        title = { Text(title) },
        text = {
            Column {
                if (sensors.isEmpty()) Text("No sensors detected yet. Tap Scan, then drive or press a tyre.")
                sensors.forEach { s ->
                    Row(
                        Modifier.fillMaxWidth().clickable { onPick(s) }.padding(vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("${s.reading.pressurePsi}", color = bandColor(s.reading.pressurePsi, config),
                            fontWeight = FontWeight.Bold, fontSize = 18.sp, modifier = Modifier.width(48.dp))
                        Column(Modifier.weight(1f)) {
                            Text(s.mac, fontSize = 12.sp, color = TextPrimary)
                            Text(if (s.wheel == Wheel.OTHER) "not assigned" else "currently ${s.wheel.label}",
                                fontSize = 11.sp, color = TextSecondary)
                        }
                    }
                }
                Divider(Modifier.padding(vertical = 4.dp))
                Text("None — clear this wheel", color = Color(0xFFFF453A), fontSize = 14.sp,
                    modifier = Modifier.fillMaxWidth().clickable { onClear() }.padding(vertical = 12.dp))
            }
        },
    )
}

private fun bandText(s: TpmsSensor, cfg: TpmsConfig) = "${s.reading.pressurePsi}"

@Composable
private fun PermissionPrompt(onRequest: () -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(24.dp),
        verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text("Bluetooth permission needed", color = TextPrimary, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(8.dp))
        Text("DriveTracker scans for your tyre sensors over Bluetooth. It never pairs or connects.",
            color = TextSecondary, textAlign = TextAlign.Center)
        Spacer(Modifier.height(16.dp))
        Button(onClick = onRequest) { Text("Grant Bluetooth") }
    }
}
