package com.ntscandroid.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.Button
import kotlin.math.min
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

internal object VhsPalette {
    const val rail = 0xFF17191D.toInt()
    const val railEdge = 0xFF2B2D31.toInt()
    const val face = 0xFF303237.toInt()
    const val faceTop = 0xFF55575C.toInt()
    const val text = 0xFFF2F2F2.toInt()
    const val muted = 0xFFB8BBC0.toInt()
    const val yellow = 0xFFFFD43B.toInt()
    const val purple = 0xFFC94BEB.toInt()
    const val green = 0xFF7AD58F.toInt()
    const val red = 0xFFFF4A4A.toInt()
}

internal class VhsButton(context: Context, label: String, accent: Int = 0) : Button(context) {
    private val baseHeight = (46 * resources.displayMetrics.density).toInt()
    init {
        text = label
        isAllCaps = false
        gravity = Gravity.CENTER
        textSize = 13f
        setTextColor(VhsPalette.text)
        typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD)
        minHeight = baseHeight
        minimumHeight = baseHeight
        setPadding(4, 2, 4, 2)
        stateStyle(false, accent)
        stateListAnimator = null
    }
    fun stateStyle(active: Boolean, accent: Int = 0) {
        val c = if (active && accent != 0) accent else VhsPalette.face
        val top = if (active && accent != 0) lighten(c, 0.18f) else VhsPalette.faceTop
        background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(top, c)).apply {
            cornerRadius = 13f * resources.displayMetrics.density
            setStroke((1.2f * resources.displayMetrics.density).toInt().coerceAtLeast(1), if (active) 0xFFE9E9E9.toInt() else 0xFF08090A.toInt())
        }
        elevation = 3f * resources.displayMetrics.density
    }
    private fun lighten(color: Int, amount: Float): Int {
        val r = Color.red(color); val g = Color.green(color); val b = Color.blue(color)
        return Color.rgb((r + (255-r)*amount).toInt(), (g + (255-g)*amount).toInt(), (b + (255-b)*amount).toInt())
    }
}

internal class TrackingGestureView(
    context: Context,
    private val readLevels: () -> Pair<Float, Float>,
    private val writeLevels: (Float, Float) -> Unit
) : View(context) {
    private var startY = 0f
    private var startTracking = 0f
    private var startNoise = 0f
    private var moved = false
    init { isClickable = true; setBackgroundColor(Color.TRANSPARENT) }
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                startY = event.y
                val levels = readLevels()
                startTracking = levels.first
                startNoise = levels.second
                moved = false
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val delta = ((startY - event.y) / height.coerceAtLeast(1) * 1.35f)
                if (kotlin.math.abs(event.y - startY) > 3f) moved = true
                writeLevels((startTracking + delta).coerceIn(0f, 1f), (startNoise + delta).coerceIn(0f, 1f))
                return true
            }
            MotionEvent.ACTION_UP -> {
                if (!moved) performClick()
                return true
            }
            MotionEvent.ACTION_CANCEL -> return true
        }
        return true
    }
    override fun performClick(): Boolean { super.performClick(); return true }
}

internal class VhsOsdView(context: Context) : View(context) {
    private val font: Typeface = try { Typeface.createFromAsset(context.assets, "fonts/VCR_OSD_MONO_1.001.ttf") } catch (_: Exception) { Typeface.create("monospace", Typeface.BOLD) }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = font; textSize = 36f; strokeJoin = Paint.Join.ROUND }
    private var zoom = 1f
    private var cameraInfo = "CAM 1"
    private var tracking = 0.35f
    private var noise = 0.35f
    private var showLevelsUntil = 0L
    private var recording = false
    private var recordStartedAt = 0L
    private val tick = object : Runnable { override fun run() { invalidate(); postDelayed(this, 500) } }

    init { setLayerType(View.LAYER_TYPE_SOFTWARE, null) }
    fun setZoom(value: Float) { zoom = value; invalidate() }
    fun setCameraInfo(value: String) { cameraInfo = value; invalidate() }
    fun setLevels(track: Float, noiseValue: Float) { tracking = track; noise = noiseValue; showLevelsUntil = System.currentTimeMillis() + 2200L; invalidate() }
    fun setRecording(value: Boolean) { if (value && !recording) recordStartedAt = System.currentTimeMillis(); recording = value; invalidate() }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); removeCallbacks(tick); post(tick) }
    override fun onDetachedFromWindow() { removeCallbacks(tick); super.onDetachedFromWindow() }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val frameW = min(width.toFloat(), height.toFloat() * 4f / 3f)
        val frameH = frameW * 3f / 4f
        if (frameW <= 0f || frameH <= 0f) return
        val left = (width - frameW) / 2f
        val top = (height - frameH) / 2f
        val save = canvas.save()
        canvas.translate(left, top)
        canvas.scale(frameW / 960f, frameH / 720f)
        drawOsd(canvas)
        canvas.restoreToCount(save)
    }

    private fun drawOsd(c: Canvas) {
        // Cassette / battery indicators, top-left.
        paint.style = Paint.Style.FILL
        paint.color = 0xF2F4F4F4.toInt()
        c.drawRoundRect(RectF(88f, 76f, 146f, 108f), 3f, 3f, paint)
        paint.color = 0xFF151515.toInt()
        c.drawCircle(106f, 92f, 8f, paint); c.drawCircle(128f, 92f, 8f, paint)
        paint.color = Color.WHITE
        c.drawRect(164f, 80f, 209f, 104f, paint)
        paint.color = 0xFF202020.toInt()
        c.drawRect(168f, 84f, 205f, 100f, paint)
        paint.color = Color.WHITE
        c.drawRect(171f, 87f, 181f, 97f, paint); c.drawRect(184f, 87f, 194f, 97f, paint); c.drawRect(197f, 87f, 202f, 97f, paint)

        drawText(c, "TBC", 90f, 158f, 42f, VhsPalette.green, Paint.Align.LEFT)
        if (recording) {
            val blink = (System.currentTimeMillis() / 500L) % 2L == 0L
            if (blink) drawText(c, "● REC", 235f, 103f, 26f, VhsPalette.red, Paint.Align.LEFT)
        }

        drawText(c, "LP", 866f, 104f, 42f, Color.WHITE, Paint.Align.RIGHT)
        val elapsed = if (recording) ((System.currentTimeMillis() - recordStartedAt) / 1000L).coerceAtLeast(0L) else 0L
        val timer = String.format(Locale.US, "%d:%02d:%02d", elapsed / 3600, (elapsed / 60) % 60, elapsed % 60)
        drawText(c, timer, 866f, 158f, 39f, Color.WHITE, Paint.Align.RIGHT)

        drawText(c, "HI-FI", 92f, 602f, 22f, Color.WHITE, Paint.Align.LEFT)
        drawText(c, "TAPE", 92f, 638f, 31f, Color.WHITE, Paint.Align.LEFT)
        paint.style = Paint.Style.FILL
        paint.color = 0xFFFF5363.toInt(); c.drawRect(92f, 646f, 140f, 652f, paint)
        paint.color = 0xFF73D88B.toInt(); c.drawRect(145f, 646f, 193f, 652f, paint)
        drawText(c, cameraInfo, 92f, 690f, 18f, 0xFFD8D8D8.toInt(), Paint.Align.LEFT)

        val date = SimpleDateFormat("MMM dd ''yy", Locale.US).format(Date()).uppercase(Locale.US)
        val time = SimpleDateFormat("a  h:mm", Locale.US).format(Date()).uppercase(Locale.US)
        drawText(c, date, 560f, 588f, 39f, Color.WHITE, Paint.Align.LEFT)
        drawText(c, time, 625f, 642f, 39f, Color.WHITE, Paint.Align.LEFT)
        drawText(c, String.format(Locale.US, "%.1fX", zoom), 480f, 688f, 22f, 0xFFE6E6E6.toInt(), Paint.Align.CENTER)
        if (System.currentTimeMillis() < showLevelsUntil) drawText(c, String.format(Locale.US, "TRACK %02d   NOISE %02d", (tracking*100).toInt(), (noise*100).toInt()), 480f, 42f, 21f, 0xFFDDDDDD.toInt(), Paint.Align.CENTER)
    }

    private fun drawText(c: Canvas, text: String, x: Float, y: Float, size: Float, color: Int, align: Paint.Align) {
        paint.textSize = size
        paint.textAlign = align
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = maxOf(2.5f, size * 0.09f)
        paint.color = 0xFF161616.toInt()
        c.drawText(text, x + 1f, y + 2f, paint)
        paint.style = Paint.Style.FILL
        paint.color = color
        c.drawText(text, x, y, paint)
    }
}
