package com.drivetracker

import android.Manifest
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.drivetracker.data.model.LiveDriveData
import com.drivetracker.sensors.DriveTrackingService
import com.drivetracker.ui.history.HistoryScreen
import com.drivetracker.ui.history.TripDetailScreen
import com.drivetracker.ui.ongoing.OngoingTripScreen
import com.drivetracker.ui.profile.ProfileScreen
import com.drivetracker.ui.theme.DarkBackground
import com.drivetracker.ui.theme.DriveTrackerTheme
import com.google.accompanist.permissions.ExperimentalPermissionsApi
import com.google.accompanist.permissions.rememberMultiplePermissionsState
import dagger.hilt.android.AndroidEntryPoint
import org.osmdroid.config.Configuration

@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Configuration.getInstance().userAgentValue = packageName
        enableEdgeToEdge()
        setContent {
            DriveTrackerTheme {
                val liveData by DriveTrackingService.liveData.collectAsState()
                val isTracking by DriveTrackingService.isTracking.collectAsState()
                val stopPrompt by DriveTrackingService.stopPrompt.collectAsState()
                val ctx = this@MainActivity

                DriveTrackerApp(
                    isTracking = isTracking,
                    liveData = liveData,
                    onStartTracking = { DriveTrackingService.start(ctx) },
                    onStopTracking = { DriveTrackingService.stop(ctx) },
                    onPauseTracking = { DriveTrackingService.pause(ctx) },
                    onResumeTracking = { DriveTrackingService.resume(ctx) }
                )

                if (stopPrompt && isTracking) {
                    AlertDialog(
                        onDismissRequest = { DriveTrackingService.keepTracking(ctx) },
                        title = { Text("Android Auto disconnected") },
                        text = { Text("Stop and save this trip? (${"%.1f".format(liveData.distanceKm)} km so far)") },
                        confirmButton = {
                            TextButton(onClick = { DriveTrackingService.stop(ctx) }) { Text("Stop & save") }
                        },
                        dismissButton = {
                            TextButton(onClick = { DriveTrackingService.keepTracking(ctx) }) { Text("Keep tracking") }
                        }
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalPermissionsApi::class)
@Composable
fun DriveTrackerApp(
    isTracking: Boolean,
    liveData: LiveDriveData,
    onStartTracking: () -> Unit,
    onStopTracking: () -> Unit,
    onPauseTracking: () -> Unit,
    onResumeTracking: () -> Unit
) {
    val permissions = mutableListOf(
        Manifest.permission.ACCESS_FINE_LOCATION,
        Manifest.permission.ACCESS_COARSE_LOCATION
    )
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        permissions.add(Manifest.permission.POST_NOTIFICATIONS)
    }

    val locationPermissions = rememberMultiplePermissionsState(permissions = permissions)

    Scaffold(
        modifier = Modifier
            .fillMaxSize()
            .background(DarkBackground),
        containerColor = DarkBackground
    ) { paddingValues ->
        Box(modifier = Modifier.padding(paddingValues)) {
            if (!locationPermissions.allPermissionsGranted) {
                PermissionScreen(onRequestPermission = { locationPermissions.launchMultiplePermissionRequest() })
            } else {
                val navController = rememberNavController()

                NavHost(navController = navController, startDestination = "profile") {
                    composable("profile") {
                        ProfileScreen(
                            liveSpeed = liveData.speedKmh,
                            isTracking = isTracking,
                            onContinue = { navController.navigate("history") },
                            onStartTrip = {
                                onStartTracking()
                                navController.navigate("ongoing")
                            },
                            onResumeTrip = {
                                navController.navigate("ongoing")
                            },
                            onOpenTpms = { navController.navigate("tpms") }
                        )
                    }
                    composable("tpms") {
                        com.drivetracker.tpms.TpmsScreen(onBack = { navController.popBackStack() })
                    }
                    composable("history") {
                        HistoryScreen(
                            onBack = { navController.popBackStack() },
                            onTripClick = { sessionId ->
                                navController.navigate("trip_detail/$sessionId")
                            }
                        )
                    }
                    composable("ongoing") {
                        val isPaused by DriveTrackingService.isPaused.collectAsState()
                        OngoingTripScreen(
                            liveData = liveData,
                            isPaused = isPaused,
                            onPauseToggle = {
                                if (isPaused) onResumeTracking()
                                else onPauseTracking()
                            },
                            onStopTrip = {
                                onStopTracking()
                                navController.popBackStack("profile", false)
                            }
                        )
                    }
                    composable("trip_detail/{sessionId}") { backStackEntry ->
                        val sessionId = backStackEntry.arguments?.getString("sessionId")?.toLongOrNull() ?: 0L
                        TripDetailScreen(
                            sessionId = sessionId,
                            onBack = { navController.popBackStack() }
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun PermissionScreen(onRequestPermission: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(DarkBackground)
            .padding(32.dp),
        verticalArrangement = Arrangement.Center
    ) {
        Text(
            "Permission Required",
            color = Color.White,
            style = MaterialTheme.typography.headlineSmall
        )
        Spacer(Modifier.height(12.dp))
        Text(
            "DriveTracker needs location access to track your drives, measure speed, and calculate distance. It also needs notification access to run in the background.",
            color = Color(0xFF8E8E93),
            style = MaterialTheme.typography.bodyMedium
        )
        Spacer(Modifier.height(24.dp))
        Button(
            onClick = onRequestPermission,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("Grant Permissions")
        }
    }
}
