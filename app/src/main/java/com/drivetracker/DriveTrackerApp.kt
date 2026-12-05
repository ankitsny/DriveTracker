package com.drivetracker

import android.app.Application
import com.drivetracker.auto.CarConnectionMonitor
import com.drivetracker.sensors.DriveTrackingService
import com.drivetracker.tpms.TpmsAlerts
import dagger.hilt.android.HiltAndroidApp
import javax.inject.Inject

@HiltAndroidApp
class DriveTrackerApp : Application() {
    @Inject lateinit var tpmsAlerts: TpmsAlerts
    override fun onCreate() {
        super.onCreate()
        DriveTrackingService.createNotificationChannels(this)
        // Watch for Android Auto connect/disconnect for as long as the process lives.
        CarConnectionMonitor.start(this)
        tpmsAlerts.start()
    }
}
