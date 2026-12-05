package com.drivetracker.ui.profile

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DirectionsCar
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.PlayArrow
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
import com.drivetracker.ui.theme.AccentTeal
import com.drivetracker.ui.theme.CardBackground
import com.drivetracker.ui.theme.DarkBackground
import com.drivetracker.ui.theme.TextPrimary
import com.drivetracker.ui.theme.TextSecondary

@Composable
fun ProfileScreen(
    liveSpeed: Float = 0f,
    isTracking: Boolean = false,
    onContinue: () -> Unit = {},
    onStartTrip: () -> Unit = {},
    onResumeTrip: () -> Unit = {},
    onOpenTpms: () -> Unit = {},
    viewModel: ProfileViewModel = hiltViewModel()
) {
    val stats by viewModel.driveStats.collectAsState()

    val avgGrade = when {
        stats.avgSafetyScore >= 90 -> "A"
        stats.avgSafetyScore >= 75 -> "B"
        stats.avgSafetyScore >= 60 -> "C"
        stats.avgSafetyScore >= 45 -> "D"
        else -> "F"
    }
    val avgGradeColor = when (avgGrade) {
        "A" -> Color(0xFF34C759)
        "B" -> Color(0xFF30D158)
        "C" -> Color(0xFFFF9500)
        "D" -> Color(0xFFFF6B00)
        else -> Color(0xFFFF3B30)
    }

    Scaffold(containerColor = DarkBackground) { paddingValues ->
        Box(modifier = Modifier.fillMaxSize().padding(paddingValues)) {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 24.dp, bottom = 180.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                item {
                    Text("Dashboard", color = TextPrimary, fontSize = 32.sp, fontWeight = FontWeight.Bold)
                    Spacer(modifier = Modifier.height(16.dp))
                }

                // Safety score banner
                item {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(18.dp))
                            .background(avgGradeColor.copy(alpha = 0.12f))
                            .padding(20.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column {
                                Text("Overall Safety Score", color = TextSecondary, fontSize = 13.sp)
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    "${stats.avgSafetyScore}/100",
                                    color = avgGradeColor,
                                    fontSize = 36.sp,
                                    fontWeight = FontWeight.Bold
                                )
                                Text("Across ${stats.totalTrips} trips", color = TextSecondary, fontSize = 12.sp)
                            }
                            Box(
                                modifier = Modifier
                                    .size(72.dp)
                                    .clip(RoundedCornerShape(18.dp))
                                    .background(avgGradeColor.copy(alpha = 0.2f)),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(avgGrade, color = avgGradeColor, fontSize = 40.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }

                // Stats row 1
                item {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        StatCard("Total Distance", "%.1f".format(stats.totalDistanceKm), "km", Modifier.weight(1f))
                        StatCard("Top Speed", "${stats.topSpeedKmh.toInt()}", "km/h", Modifier.weight(1f))
                    }
                }

                // Stats row 2
                item {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        StatCard("Drive Time", formatDuration(stats.totalDurationMs), "", Modifier.weight(1f))
                        StatCard("Total Trips", "${stats.totalTrips}", "trips", Modifier.weight(1f))
                    }
                }

                // Stats row 3
                item {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        StatCard("Best 0–100", stats.formattedBest0to100.removeSuffix("s"), "s", Modifier.weight(1f))
                        StatCard("Peak G", "%.2f".format(stats.peakGForce), "G", Modifier.weight(1f))
                    }
                }

                item { Spacer(modifier = Modifier.height(8.dp)) }

                item {
                    Text("Driving Events", color = TextPrimary, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
                    Spacer(modifier = Modifier.height(8.dp))
                }

                item {
                    EventCard(
                        title = "Hard Brakes",
                        value = "${stats.totalBrakeEvents}",
                        description = "Sudden decelerations detected",
                        iconColor = Color(0xFFFF3B30)
                    )
                }

                item {
                    EventCard(
                        title = "Hard Accelerations",
                        value = "${stats.totalHardAccels}",
                        description = "Aggressive launches detected",
                        iconColor = Color(0xFFBF5AF2)
                    )
                }

                item {
                    EventCard(
                        title = "Sharp Turns",
                        value = "${stats.totalSharpTurns}",
                        description = "Fast cornering • ${stats.totalLeftTurns}L / ${stats.totalRightTurns}R turns overall",
                        iconColor = Color(0xFFFF9500)
                    )
                }

                item { AutoStartCard() }
            }

            // Buttons pinned at bottom
            Column(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .background(
                        androidx.compose.ui.graphics.Brush.verticalGradient(
                            colors = listOf(Color.Transparent, DarkBackground, DarkBackground)
                        )
                    )
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Button(
                    onClick = { if (isTracking) onResumeTrip() else onStartTrip() },
                    modifier = Modifier.fillMaxWidth().height(56.dp),
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (isTracking) Color(0xFF0A84FF) else Color(0xFF34C759)
                    )
                ) {
                    Icon(if (isTracking) Icons.Filled.PlayArrow else Icons.Filled.DirectionsCar, null)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        if (isTracking) "Ongoing Trip — View" else "Start New Trip",
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    SecondaryTile(
                        icon = Icons.Filled.History, label = "History",
                        onClick = onContinue, modifier = Modifier.weight(1f)
                    )
                    SecondaryTile(
                        icon = Icons.Filled.DirectionsCar, label = "Tyres",
                        onClick = onOpenTpms, modifier = Modifier.weight(1f)
                    )
                }
            }
        }
    }
}

fun formatDuration(ms: Long): String {
    val hours = ms / 3_600_000
    val minutes = (ms % 3_600_000) / 60_000
    return if (hours > 0) "${hours}h ${minutes}m" else "${minutes}m"
}

@Composable
fun StatCard(title: String, value: String, unit: String, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(16.dp))
            .background(CardBackground)
            .padding(16.dp)
    ) {
        Column {
            Text(title, color = TextSecondary, fontSize = 14.sp)
            Spacer(modifier = Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.Bottom) {
                Text(value, color = TextPrimary, fontSize = 28.sp, fontWeight = FontWeight.Bold)
                if (unit.isNotEmpty()) {
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(unit, color = TextSecondary, fontSize = 14.sp, modifier = Modifier.padding(bottom = 4.dp))
                }
            }
        }
    }
}

@Composable
fun EventCard(title: String, value: String, description: String, iconColor: Color) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(CardBackground)
            .padding(16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(iconColor.copy(alpha = 0.2f)),
            contentAlignment = Alignment.Center
        ) {
            Box(
                modifier = Modifier
                    .size(12.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(iconColor)
            )
        }
        Spacer(modifier = Modifier.width(16.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(title, color = TextPrimary, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            Text(description, color = TextSecondary, fontSize = 13.sp)
        }
        Text(value, color = TextPrimary, fontSize = 18.sp, fontWeight = FontWeight.Bold)
    }
}

/**
 * Auto-start toggle + hands-free setup. Android 14 only lets an app start GPS tracking with
 * nothing on screen if it has "Allow all the time" location and isn't battery-optimised;
 * without those, Android Auto connections show a one-tap "Start trip" prompt instead.
 */
@Composable
private fun AutoStartCard() {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val monitor = com.drivetracker.auto.CarConnectionMonitor
    var autoStart by remember { mutableStateOf(monitor.isAutoStartEnabled(ctx)) }
    var refresh by remember { mutableIntStateOf(0) }
    // Re-check permissions whenever we come back from a system settings screen.
    val lifecycleOwner = androidx.compose.ui.platform.LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val obs = androidx.lifecycle.LifecycleEventObserver { _, e ->
            if (e == androidx.lifecycle.Lifecycle.Event.ON_RESUME) refresh++
        }
        lifecycleOwner.lifecycle.addObserver(obs)
        onDispose { lifecycleOwner.lifecycle.removeObserver(obs) }
    }
    val bgLoc = remember(refresh) { monitor.hasBackgroundLocation(ctx) }
    val battery = remember(refresh) { monitor.isIgnoringBatteryOptimizations(ctx) }

    val bgLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission()
    ) { refresh++ }

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = CardBackground)
    ) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Auto-start with Android Auto", color = TextPrimary, fontWeight = FontWeight.SemiBold)
                    Text(
                        "Start or resume a trip when Android Auto connects; ask to stop when it disconnects.",
                        color = TextSecondary, fontSize = 12.sp
                    )
                }
                Switch(checked = autoStart, onCheckedChange = {
                    autoStart = it
                    monitor.setAutoStartEnabled(ctx, it)
                })
            }
            if (autoStart && (!bgLoc || !battery)) {
                Spacer(Modifier.height(10.dp))
                Text(
                    "For fully hands-free start (phone in pocket), allow these. Otherwise you'll get a one-tap \"Start trip\" prompt on the car screen.",
                    color = TextSecondary, fontSize = 12.sp
                )
                if (!bgLoc && android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
                    TextButton(onClick = {
                        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
                            // Android 11+ can only grant "all the time" from the settings page.
                            ctx.startActivity(
                                android.content.Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                                    .setData(android.net.Uri.fromParts("package", ctx.packageName, null))
                            )
                        } else bgLauncher.launch(android.Manifest.permission.ACCESS_BACKGROUND_LOCATION)
                    }) { Text("Location → \"Allow all the time\"") }
                }
                if (!battery) {
                    TextButton(onClick = {
                        @android.annotation.SuppressLint("BatteryLife")
                        val i = android.content.Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
                            .setData(android.net.Uri.parse("package:${ctx.packageName}"))
                        ctx.startActivity(i)
                    }) { Text("Battery → Unrestricted") }
                }
            } else if (autoStart) {
                Spacer(Modifier.height(6.dp))
                Text("✓ Hands-free start ready", color = Color(0xFF34C759), fontSize = 12.sp)
            }
        }
    }
}

@Composable
private fun SecondaryTile(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        onClick = onClick,
        modifier = modifier.height(72.dp),
        shape = RoundedCornerShape(14.dp),
        color = CardBackground,
    ) {
        Column(
            Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Icon(icon, contentDescription = null, tint = AccentTeal)
            Spacer(Modifier.height(4.dp))
            Text(label, color = TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}
