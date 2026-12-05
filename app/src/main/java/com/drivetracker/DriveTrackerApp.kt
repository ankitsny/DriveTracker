package com.drivetracker

import android.app.Application
import com.drivetracker.auto.CarConnectionMonitor
import com.drivetracker.sensors.DriveTrackingService
import dagger.hilt.android.HiltAndroidApp

@HiltAndroidApp
class DriveTrackerApp : Application() {
    override fun onCreate() {
        super.onCreate()
        DriveTrackingService.createNotificationChannels(this)
        // Watch for Android Auto connect/disconnect for as long as the process lives.
        CarConnectionMonitor.start(this)
    }
}
