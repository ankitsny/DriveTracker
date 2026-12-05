package com.drivetracker.tpms

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.drivetracker.auto.TpmsEntryPoint
import dagger.hilt.android.EntryPointAccessors

/** Handles the Snooze actions on a tyre-pressure alert. Not exported. */
class TpmsSnoozeReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val mac = intent.getStringExtra("mac") ?: return
        val kind = intent.getStringExtra("kind") ?: return
        EntryPointAccessors
            .fromApplication(context.applicationContext, TpmsEntryPoint::class.java)
            .alerts().snooze(mac, kind)
    }
}
