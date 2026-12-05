package com.drivetracker.auto

import android.content.Intent
import android.content.pm.ApplicationInfo
import androidx.car.app.CarAppService
import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.Session
import androidx.car.app.model.*
import androidx.car.app.validation.HostValidator
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import com.drivetracker.R
import com.drivetracker.sensors.DriveTrackingService
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.sample
import kotlinx.coroutines.launch

class DriveCarAppService : CarAppService() {
    override fun createHostValidator(): HostValidator {
        // Debug builds accept any host (needed for the Desktop Head Unit); release builds
        // accept only Android Auto / Automotive hosts signed by Google.
        return if (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0) {
            HostValidator.ALLOW_ALL_HOSTS_VALIDATOR
        } else {
            HostValidator.Builder(applicationContext)
                .addAllowedHosts(androidx.car.app.R.array.hosts_allowlist_sample)
                .build()
        }
    }

    override fun onCreateSession(): Session = DriveCarSession()
}

class DriveCarSession : Session() {
    init {
        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) { CarConnectionMonitor.carScreenActive = true }
            override fun onStop(owner: LifecycleOwner) { CarConnectionMonitor.carScreenActive = false }
            override fun onCreate(owner: LifecycleOwner) {
                CarConnectionMonitor.carScreenActive = true
                // A live car session means Android Auto is connected; this is the most reliable
                // trigger because the host is bound to us (we're allowed to start the service).
                CarConnectionMonitor.start(carContext)
                CarConnectionMonitor.onCarScreenOpened(carContext)
            }
        })
    }

    override fun onCreateScreen(intent: Intent): Screen = DriveCarScreen(carContext)
}

class DriveCarScreen(carContext: CarContext) : Screen(carContext) {
    init {
        lifecycleScope.launch {
            // Hosts throttle template updates; refresh at most once every 2 s.
            val scanner = dagger.hilt.android.EntryPointAccessors
                .fromApplication(carContext.applicationContext, TpmsEntryPoint::class.java).scanner()
            combine(
                DriveTrackingService.liveData,
                DriveTrackingService.isTracking,
                DriveTrackingService.isPaused,
                DriveTrackingService.stopPrompt,
                scanner.sensors
            ) { arr -> arr.toList() }
                .sample(2_000L)
                .collect { invalidate() }
        }
    }

    private fun icon(res: Int, tint: CarColor? = null): CarIcon =
        CarIcon.Builder(androidx.core.graphics.drawable.IconCompat.createWithResource(carContext, res))
            .apply { if (tint != null) setTint(tint) }.build()

    private fun row(title: CharSequence, text: CharSequence, res: Int, tint: CarColor) =
        Row.Builder().setTitle(title).addText(text).setImage(icon(res, tint), Row.IMAGE_TYPE_ICON).build()

    /** Non-clickable tyre summary for the home pane. Null if no tyre mapped/seen. */
    private fun tyreInfoRow(): Row? {
        val ep = dagger.hilt.android.EntryPointAccessors
            .fromApplication(carContext.applicationContext, TpmsEntryPoint::class.java)
        val now = System.currentTimeMillis()
        val tyres = ep.scanner().sensors.value
            .filter { it.wheel != com.drivetracker.tpms.Wheel.OTHER && now - it.lastSeenMs < 120_000 }
        if (tyres.isEmpty()) return null
        val cfg = ep.store().config.value
        val summary = tyres.joinToString("  ·  ") { "${it.wheel.code} ${it.reading.pressurePsi}" }
        val anyBad = tyres.any { cfg.outOfBand(it.reading.pressurePsi) }
        return row("Tyres (PSI)", summary, R.drawable.ic_car_tyre, if (anyBad) CarColor.RED else CarColor.GREEN)
    }


    private fun scoreColor(score: Int) = when {
        score >= 85 -> CarColor.GREEN
        score >= 70 -> CarColor.YELLOW
        else -> CarColor.RED
    }

    private fun formatDuration(ms: Long): String {
        val m = ms / 60_000
        return if (m >= 60) "${m / 60} h ${m % 60} min" else "$m min"
    }

    override fun onGetTemplate(): Template {
        val isTracking = DriveTrackingService.isTracking.value
        val isPaused = DriveTrackingService.isPaused.value
        val data = DriveTrackingService.liveData.value
        val pane = Pane.Builder()
        val supportsImage = carContext.carAppApiLevel >= androidx.car.app.versioning.CarAppApiLevels.LEVEL_4

        if (!DriveTrackingService.hasLocationPermission(carContext)) {
            pane.addRow(row("Location permission needed",
                "Open DriveTracker on your phone (when parked) to allow location.",
                R.drawable.ic_car_warning, CarColor.YELLOW))
            return PaneTemplate.Builder(pane.build()).setTitle("DriveTracker").setHeaderAction(Action.APP_ICON).build()
        }

        val mode = when {
            !isTracking -> CarDashboardRenderer.Mode.IDLE
            isPaused -> CarDashboardRenderer.Mode.PAUSED
            else -> CarDashboardRenderer.Mode.RECORDING
        }
        if (supportsImage) {
            val caption = when (mode) {
                CarDashboardRenderer.Mode.RECORDING -> "● Recording"
                CarDashboardRenderer.Mode.PAUSED -> "Paused"
                CarDashboardRenderer.Mode.IDLE -> "Ready"
            }
            pane.setImage(
                CarIcon.Builder(androidx.core.graphics.drawable.IconCompat.createWithBitmap(
                    CarDashboardRenderer.render(data.speedKmh, mode, caption)
                )).build()
            )
        }

        // Controls live in the header action strip (compact icon buttons, top-right) instead of
        // Pane actions, which hosts render as huge full-width buttons.
        val strip = ActionStrip.Builder()
        if (isTracking) {
            pane.addRow(row(
                "${"%.1f".format(data.distanceKm)} km  ·  ${formatDuration(data.durationMs)}",
                "Avg ${data.avgSpeedKmh.toInt()} km/h  ·  ${data.stopsCount} stops" +
                    if (!supportsImage) "  ·  now ${data.speedKmh.toInt()} km/h" else "",
                R.drawable.ic_car_route, CarColor.BLUE
            ))
            // Shield tint carries the grade (colour spans aren't allowed in pane rows).
            // Pane allows few rows, so score + harsh-event counts share one row.
            val sc = scoreColor(data.safetyScore)
            pane.addRow(row(
                "Safety score  ${data.safetyScore}/100",
                "${data.brakeEvents} brakes · ${data.sharpTurns} turns · ${data.hardAccels} launches",
                R.drawable.ic_car_shield, sc
            ))
            tyreInfoRow()?.let { pane.addRow(it) }
            // Strip holds max 2 actions: Pause/Resume + Tyres (so tyres are reachable while
            // recording). Stop is a single prominent pane action.
            strip.addAction(
                Action.Builder()
                    .setIcon(icon(
                        if (isPaused) R.drawable.ic_car_play else R.drawable.ic_car_pause,
                        if (isPaused) CarColor.GREEN else null
                    ))
                    .setOnClickListener {
                        if (isPaused) DriveTrackingService.resume(carContext) else DriveTrackingService.pause(carContext)
                    }.build()
            )
            strip.addAction(
                Action.Builder()
                    .setIcon(icon(R.drawable.ic_car_tyre))
                    .setOnClickListener { screenManager.push(DriveCarTyreScreen(carContext)) }
                    .build()
            )
            pane.addAction(
                Action.Builder()
                    .setIcon(icon(R.drawable.ic_car_stop, CarColor.RED))
                    .setTitle("Stop")
                    .setBackgroundColor(CarColor.RED)
                    .setOnClickListener { DriveTrackingService.stop(carContext) }
                    .build()
            )
        } else {
            val auto = CarConnectionMonitor.isAutoStartEnabled(carContext)
            pane.addRow(row(
                "Ready to record",
                if (auto) "Auto-start is on — trips begin when Android Auto connects"
                else "Tap Start trip to record this drive",
                R.drawable.ic_car_route, CarColor.BLUE
            ))
            pane.addRow(row(
                "Drive smoothly",
                "Hard brakes, sharp turns and launches lower your score",
                R.drawable.ic_car_shield, CarColor.GREEN
            ))
            strip.addAction(
                Action.Builder()
                    .setIcon(icon(R.drawable.ic_car_play, CarColor.GREEN))
                    .setTitle("Start")
                    .setOnClickListener { DriveTrackingService.start(carContext, auto = false) }
                    .build()
            )
            strip.addAction(
                Action.Builder()
                    .setIcon(icon(R.drawable.ic_car_tyre))
                    .setOnClickListener { screenManager.push(DriveCarTyreScreen(carContext)) }
                    .build()
            )
        }

        val title = when (mode) {
            CarDashboardRenderer.Mode.RECORDING -> "DriveTracker  ·  Recording"
            CarDashboardRenderer.Mode.PAUSED -> "DriveTracker  ·  Paused"
            CarDashboardRenderer.Mode.IDLE -> "DriveTracker"
        }
        return PaneTemplate.Builder(pane.build())
            .setTitle(title)
            .setHeaderAction(Action.APP_ICON)
            .setActionStrip(strip.build())
            .build()
    }
}

/** Dedicated graphical Tyres screen on Android Auto: a rendered top-down car diagram. */
class DriveCarTyreScreen(carContext: CarContext) : Screen(carContext) {
    private val ep = androidx.car.app.CarContext::class.let {
        dagger.hilt.android.EntryPointAccessors.fromApplication(
            carContext.applicationContext, TpmsEntryPoint::class.java)
    }

    init {
        lifecycleScope.launch {
            ep.scanner().sensors.sample(2_000L).collect { invalidate() }
        }
    }

    override fun onGetTemplate(): Template {
        val now = System.currentTimeMillis()
        val cfg = ep.store().config.value
        val sensors = ep.scanner().sensors.value
        fun cell(w: com.drivetracker.tpms.Wheel): com.drivetracker.auto.TyreCell {
            val s = sensors.firstOrNull { it.wheel == w && now - it.lastSeenMs < 120_000 }
            val psi = s?.reading?.pressurePsi
            val state = when {
                psi == null -> TyreState.MISSING
                cfg.tooLow(psi) -> TyreState.LOW
                cfg.tooHigh(psi) -> TyreState.HIGH
                else -> TyreState.OK
            }
            return TyreCell(w.code, psi, state)
        }
        val order = com.drivetracker.tpms.Wheel.ROAD + com.drivetracker.tpms.Wheel.SPARE
        val cells = order.map { cell(it) }
        val img = CarIcon.Builder(
            androidx.core.graphics.drawable.IconCompat.createWithBitmap(CarTyreRenderer.render(cells))
        ).build()

        val pane = Pane.Builder().setImage(img)
        val assigned = cells.filter { it.psi != null }
        if (assigned.isEmpty()) {
            pane.addRow(Row.Builder().setTitle("No tyre sensors yet")
                .addText("Open DriveTracker on your phone and assign wheels.").build())
        } else {
            val bad = assigned.filter { it.state == TyreState.LOW || it.state == TyreState.HIGH }
            pane.addRow(
                Row.Builder()
                    .setTitle(if (bad.isEmpty()) "All tyres OK" else bad.joinToString(", ") { "${it.code} ${it.state}" })
                    .addText("Target ${cfg.targetPsi} · ok ${cfg.low()}–${if (cfg.highAlertEnabled) cfg.high().toString() else "∞"} PSI")
                    .build()
            )
        }
        return PaneTemplate.Builder(pane.build())
            .setTitle("Tyre Pressure")
            .setHeaderAction(Action.BACK)
            .build()
    }
}

@dagger.hilt.EntryPoint
@dagger.hilt.InstallIn(dagger.hilt.components.SingletonComponent::class)
interface TpmsEntryPoint {
    fun scanner(): com.drivetracker.tpms.TpmsScanner
    fun alerts(): com.drivetracker.tpms.TpmsAlerts
    fun store(): com.drivetracker.tpms.TpmsStore
}
