package com.example.quietoverlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.view.MotionEvent
import android.view.View
import kotlin.math.roundToInt

/** A compact, edge-dockable volume dial inspired by Quiet Dial's visual language. */
class QuietDialView(
    context: Context,
    private val onQuietStep: (Int) -> Unit,
    private val onSystemVolume: (Int) -> Unit,
    private val onMute: () -> Unit,
    private val onClose: () -> Unit,
    private val onInfo: () -> Unit
) : View(context) {
    private val density = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var quietStep = 0
    private var streamVolume = 1
    private var minVolume = 1
    private var maxVolume = 15
    private var mediaMuted = false
    private var activeTouch = 0

    init {
        isClickable = true
        contentDescription = "Quiet Overlay 音量ダイヤル"
        setLayerType(View.LAYER_TYPE_SOFTWARE, null)
    }

    fun update(step: Int, current: Int, minimum: Int, maximum: Int, muted: Boolean) {
        quietStep = step.coerceIn(0, 6)
        streamVolume = current
        minVolume = minimum
        maxVolume = maximum.coerceAtLeast(minimum + 1)
        mediaMuted = muted
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(dp(112), dp(448))
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.save()
        canvas.scale(density, density)

        // Deep ink surface with the subtle violet rim used by the reference dial.
        paint.style = Paint.Style.FILL
        paint.color = 0xF50B0D1B.toInt()
        canvas.drawRoundRect(RectF(3f, 3f, 109f, 445f), 52f, 52f, paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1.35f
        paint.color = 0xFF4B476C.toInt()
        canvas.drawRoundRect(RectF(3.7f, 3.7f, 108.3f, 444.3f), 51f, 51f, paint)
        paint.style = Paint.Style.FILL

        drawCircleButton(canvas, 56f, 24f, 11f, "i", 0xFF29273D.toInt(), 13f)
        drawCircleButton(canvas, 33f, 54f, 13f, "−", 0xFF302E43.toInt(), 20f)
        drawCircleButton(canvas, 79f, 54f, 13f, "×", 0xFF302E43.toInt(), 19f)
        drawPillButton(canvas, RectF(28f, 73f, 84f, 102f), "⌃", 0xFF302E43.toInt(), 23f)

        // The upper bars represent Android's regular range above its minimum.
        val normalCount = 15
        val normalTop = 109f
        val normalGap = 7.6f
        val availableSteps = (maxVolume - minVolume).coerceAtLeast(1)
        val currentFraction = ((streamVolume - minVolume).toFloat() / availableSteps).coerceIn(0f, 1f)
        val activeNormal = (currentFraction * normalCount).roundToInt()
        for (index in 0 until normalCount) {
            val y = normalTop + index * normalGap
            val active = index >= normalCount - activeNormal
            paint.color = if (active) 0xFFE3E0F0.toInt() else 0xFF353346.toInt()
            canvas.drawRoundRect(RectF(20f, y, 92f, y + 5.2f), 3f, 3f, paint)
        }

        // Orange line: Android's non-muted minimum. Six bars below it are -5 to -30 dB.
        val baselineY = 232f
        paint.color = if (quietStep == 0) 0xFFFFA11A.toInt() else 0xFFFF8B00.toInt()
        canvas.drawRoundRect(RectF(20f, baselineY, 92f, baselineY + 3.2f), 1.6f, 1.6f, paint)
        val quietTop = 242f
        val quietGap = 15.2f
        for (index in 1..6) {
            val y = quietTop + (index - 1) * quietGap
            val selected = quietStep == index
            paint.color = when {
                selected -> 0xFFF5F3FF.toInt()
                index < quietStep -> 0xFFB8B5C6.toInt()
                else -> 0xFF5A5868.toInt()
            }
            canvas.drawRoundRect(RectF(20f, y, 92f, y + 11.2f), 5.6f, 5.6f, paint)
        }

        drawPillButton(canvas, RectF(28f, 341f, 84f, 370f), "⌄", 0xFF302E43.toInt(), 23f)
        drawText(canvas, "${if (quietStep == 0) "0" else "−${quietStep * 5}"} dB", 56f, 391f, 15f, 0xFF38D2E6.toInt(), true)

        // Media-only mute control; the alarm/ringer streams are not changed by this button.
        paint.color = if (mediaMuted) 0xFF3A3148.toInt() else 0xFF242337.toInt()
        canvas.drawRoundRect(RectF(24f, 405f, 88f, 432f), 13.5f, 13.5f, paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1f
        paint.color = 0xFF555168.toInt()
        canvas.drawRoundRect(RectF(24.5f, 405.5f, 87.5f, 431.5f), 13f, 13f, paint)
        paint.style = Paint.Style.FILL
        drawText(canvas, if (mediaMuted) "◖  SOUND ON" else "◖  MUTE", 56f, 422f, 9f, 0xFFE3E0F0.toInt(), true)

        canvas.restore()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val x = event.x / density
        val y = event.y / density
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                activeTouch = when {
                    y in 8f..40f && x in 40f..72f -> 1 // info
                    y in 40f..68f && x < 55f -> 2 // quieter
                    y in 40f..68f && x >= 55f -> 3 // close
                    y in 69f..106f -> 4 // quieter-volume up
                    y in 107f..230f -> 5 // normal system range
                    y in 231f..337f -> 6 // below-minimum range
                    y in 338f..378f -> 7 // quieter-volume down
                    y in 400f..437f -> 8 // mute
                    else -> 0
                }
                updateFromTouch(activeTouch, y)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (activeTouch == 5 || activeTouch == 6) updateFromTouch(activeTouch, y)
                return true
            }
            MotionEvent.ACTION_UP -> {
                when (activeTouch) {
                    1 -> onInfo()
                    2 -> onQuietStep((quietStep + 1).coerceAtMost(6))
                    3 -> onClose()
                    4 -> if (quietStep > 0) onQuietStep(quietStep - 1) else onSystemVolume((streamVolume + 1).coerceAtMost(maxVolume))
                    7 -> onQuietStep((quietStep + 1).coerceAtMost(6))
                    8 -> onMute()
                }
                activeTouch = 0
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                activeTouch = 0
                return true
            }
        }
        return true
    }

    private fun updateFromTouch(zone: Int, y: Float) {
        if (zone == 5) {
            val fraction = ((232f - y) / (232f - 109f)).coerceIn(0f, 1f)
            val volume = minVolume + (fraction * (maxVolume - minVolume)).roundToInt()
            onSystemVolume(volume)
        } else if (zone == 6) {
            val step = (((y - 242f) / 15.2f).roundToInt() + 1).coerceIn(1, 6)
            onQuietStep(step)
        }
    }

    private fun drawCircleButton(canvas: Canvas, cx: Float, cy: Float, radius: Float, text: String, color: Int, size: Float) {
        paint.color = color
        canvas.drawCircle(cx, cy, radius, paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1f
        paint.color = 0xFF57536D.toInt()
        canvas.drawCircle(cx, cy, radius - 0.4f, paint)
        paint.style = Paint.Style.FILL
        drawText(canvas, text, cx, cy + size * 0.34f, size, 0xFFF4F2FB.toInt(), false)
    }

    private fun drawPillButton(canvas: Canvas, rect: RectF, text: String, color: Int, size: Float) {
        paint.color = color
        canvas.drawRoundRect(rect, rect.height() / 2f, rect.height() / 2f, paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1f
        paint.color = 0xFF514D67.toInt()
        canvas.drawRoundRect(RectF(rect.left + .5f, rect.top + .5f, rect.right - .5f, rect.bottom - .5f), rect.height() / 2f, rect.height() / 2f, paint)
        paint.style = Paint.Style.FILL
        drawText(canvas, text, rect.centerX(), rect.centerY() + size * .34f, size, 0xFFF3F0FA.toInt(), false)
    }

    private fun drawText(canvas: Canvas, text: String, x: Float, baseline: Float, size: Float, color: Int, bold: Boolean) {
        paint.color = color
        paint.textSize = size
        paint.textAlign = Paint.Align.CENTER
        paint.typeface = if (bold) Typeface.create("sans-serif-medium", Typeface.NORMAL) else Typeface.create("sans-serif", Typeface.NORMAL)
        canvas.drawText(text, x, baseline, paint)
    }

    private fun dp(value: Int): Int = (value * density + 0.5f).toInt()
}
