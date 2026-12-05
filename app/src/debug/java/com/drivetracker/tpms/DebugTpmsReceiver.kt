package com.drivetracker.tpms

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.drivetracker.auto.TpmsEntryPoint
import dagger.hilt.android.EntryPointAccessors

/**
 * Debug only. Injects synthetic tyre sensors so the UI can be seen without live hardware:
 *   adb shell am broadcast -p com.drivetracker.dev -a com.drivetracker.debug.TPMS
 */
class DebugTpmsReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        EntryPointAccessors
            .fromApplication(context.applicationContext, TpmsEntryPoint::class.java)
            .scanner().injectDemo()
    }
}
