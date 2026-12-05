package com.drivetracker.auto

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface

/**
 * Draws the speed gauge shown as the Pane image on the car screen.
 * Templates can't host custom views, but a Pane may carry one large image; rendering the
 * gauge to a bitmap is the sanctioned way to get a dashboard look on Android Auto.
 */
object CarDashboardRenderer {
    private const val SIZE = 480
    private const val SWEEP = 260f
    private const val START = 140f
    private const val MAX_KMH = 160f

    private val TEAL = Color.parseColor("#5AD8CC")
    private val AMBER = Color.parseColor("#FF9F0A")
    private val RED = Color.parseColor("#FF453A")
    private val TRACK = Color.parseColor("#33FFFFFF")
    private val DIM = Color.parseColor("#99FFFFFF")

    enum class Mode { RECORDING, PAUSED, IDLE }

    fun render(speedKmh: Float, mode: Mode, caption: String): Bitmap {
        val bmp = Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val cx = SIZE / 2f
        val stroke = 34f
        val r = SIZE / 2f - stroke
        val arc = RectF(cx - r, cx - r, cx + r, cx + r)

        val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeWidth = stroke; strokeCap = Paint.Cap.ROUND
        }
        ring.color = TRACK
        c.drawArc(arc, START, SWEEP, false, ring)

        // Tick marks every 20 km/h.
        val tick = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = DIM; strokeWidth = 4f; strokeCap = Paint.Cap.ROUND }
        for (k in 0..8) {
            val a = Math.toRadians((START + SWEEP * k / 8f).toDouble())
            val r1 = r - stroke / 2 - 14; val r2 = r1 - (if (k % 2 == 0) 22 else 12)
            c.drawLine(
                cx + (r1 * Math.cos(a)).toFloat(), cx + (r1 * Math.sin(a)).toFloat(),
                cx + (r2 * Math.cos(a)).toFloat(), cx + (r2 * Math.sin(a)).toFloat(), tick
            )
        }

        val accent = when {
            mode == Mode.PAUSED -> AMBER
            mode == Mode.IDLE -> DIM
            speedKmh > 120f -> RED
            else -> TEAL
        }
        val frac = (speedKmh / MAX_KMH).coerceIn(0f, 1f)
        if (mode != Mode.IDLE && frac > 0.005f) {
            ring.color = accent
            c.drawArc(arc, START, SWEEP * frac, false, ring)
        }

        val big = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE; textAlign = Paint.Align.CENTER
            typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
            textSize = 168f
        }
        val label = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = DIM; textAlign = Paint.Align.CENTER; textSize = 40f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
        val center = if (mode == Mode.IDLE) "—" else speedKmh.toInt().toString()
        c.drawText(center, cx, cx + 50f, big)
        c.drawText("km/h", cx, cx + 110f, label)

        // Status pill at the bottom of the gauge opening.
        val pill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = accent; textAlign = Paint.Align.CENTER; textSize = 36f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            letterSpacing = 0.12f
        }
        c.drawText(caption.uppercase(), cx, SIZE - 36f, pill)
        return bmp
    }
}
