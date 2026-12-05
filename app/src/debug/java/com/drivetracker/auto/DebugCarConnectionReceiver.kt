package com.drivetracker.auto

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log

/**
 * Debug builds only. Simulates Android Auto connecting/disconnecting so the trip rules can be
 * tested at a desk:
 *
 *   adb shell am broadcast -p com.drivetracker -a com.drivetracker.debug.CAR --ez connected true
 *   adb shell am broadcast -p com.drivetracker -a com.drivetracker.debug.CAR --ez connected false
 */
class DebugCarConnectionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val connected = intent.getBooleanExtra("connected", true)
        Log.i("DebugCar", "simulated car connected=$connected")
        CarConnectionMonitor.onConnectionChanged(context.applicationContext, connected)
    }
}
