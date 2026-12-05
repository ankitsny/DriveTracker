package com.drivetracker.tpms

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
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

    fun startScan() = scanner.start()
    fun stopScan() = scanner.stop()
    fun assign(mac: String, wheel: Wheel) = store.assign(mac, wheel)
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalPermissionsApi::class)
@Composable
fun TpmsScreen(onBack: () -> Unit, viewModel: TpmsViewModel = hiltViewModel()) {
    val sensors by viewModel.sensors.collectAsState()

    // Android 12+ needs BLUETOOTH_SCAN; older versions scan under the location grant the app
    // already holds, so no extra runtime prompt there.
    val needsScanPerm = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    val scanPerm = if (needsScanPerm)
        rememberPermissionState(android.Manifest.permission.BLUETOOTH_SCAN) else null
    val granted = scanPerm?.status?.isGranted ?: true

    // Scan only while this screen is on-screen and permitted.
    DisposableEffect(granted) {
        if (granted) viewModel.startScan()
        onDispose { viewModel.stopScan() }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Tyre Pressure", color = TextPrimary, fontWeight = FontWeight.Bold) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.Filled.ArrowBack, "Back", tint = TextPrimary)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = DarkBackground),
            )
        },
        containerColor = DarkBackground,
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize().padding(horizontal = 16.dp)) {
            if (!granted) {
                PermissionPrompt { scanPerm?.launchPermissionRequest() }
                return@Column
            }
            Text(
                "Reads your own TPMS sensors directly over Bluetooth. Drive or press a tyre to wake sleeping sensors.",
                color = TextSecondary, fontSize = 13.sp, modifier = Modifier.padding(vertical = 12.dp),
            )
            if (sensors.isEmpty()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        CircularProgressIndicator(color = AccentTeal)
                        Spacer(Modifier.height(16.dp))
                        Text("Scanning for sensors…", color = TextSecondary)
                    }
                }
            } else {
                LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    items(sensors, key = { it.mac }) { s ->
                        SensorCard(s, onAssign = { viewModel.assign(s.mac, it) })
                    }
                    item { Spacer(Modifier.height(24.dp)) }
                }
            }
        }
    }
}

/** PSI bands for the colour of the pressure read-out. Generic car defaults. */
private fun pressureColor(psi: Int): Color = when {
    psi < 25 -> Color(0xFFFF3B30) // under-inflated
    psi > 40 -> Color(0xFFFF9500) // over-inflated
    else -> Color(0xFF34C759)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SensorCard(s: TpmsSensor, onAssign: (Wheel) -> Unit) {
    var menuOpen by remember { mutableStateOf(false) }
    val stale = System.currentTimeMillis() - s.lastSeenMs > 60_000
    Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = CardBackground),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box {
                    AssistChip(onClick = { menuOpen = true }, label = { Text(s.wheel.label) })
                    DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                        Wheel.entries.forEach { w ->
                            DropdownMenuItem(text = { Text(w.label) }, onClick = {
                                onAssign(w); menuOpen = false
                            })
                        }
                    }
                }
                Spacer(Modifier.weight(1f))
                Text(s.mac, color = TextSecondary, fontSize = 11.sp)
            }
            Spacer(Modifier.height(12.dp))
            Row(verticalAlignment = Alignment.Bottom) {
                Text(
                    "${s.reading.pressurePsi}",
                    color = pressureColor(s.reading.pressurePsi),
                    fontSize = 40.sp, fontWeight = FontWeight.Bold,
                )
                Text(" PSI", color = TextSecondary, fontSize = 16.sp,
                    modifier = Modifier.padding(bottom = 8.dp))
                Spacer(Modifier.weight(1f))
                Column(horizontalAlignment = Alignment.End) {
                    Text("${s.reading.tempC}°C", color = TextPrimary, fontSize = 18.sp)
                    val batt = s.reading.batteryPct
                    Text(
                        (if (batt != null) "$batt% batt  ·  " else "") + "${s.rssi} dBm",
                        color = TextSecondary, fontSize = 12.sp,
                    )
                }
            }
            if (stale) {
                Spacer(Modifier.height(6.dp))
                Text("No recent update — sensor may be asleep", color = Color(0xFFFF9500), fontSize = 11.sp)
            }
        }
    }
}

@Composable
private fun PermissionPrompt(onRequest: () -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text("Bluetooth permission needed", color = TextPrimary, fontSize = 18.sp,
            fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(8.dp))
        Text("DriveTracker scans for nearby tyre sensors. It does not connect or pair.",
            color = TextSecondary, fontSize = 13.sp)
        Spacer(Modifier.height(20.dp))
        Button(onClick = onRequest,
            colors = ButtonDefaults.buttonColors(containerColor = AccentTeal)) {
            Text("Allow Bluetooth", color = Color.White)
        }
    }
}
