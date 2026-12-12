package com.catapk.michi

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.SystemClock
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import kotlin.math.min

/**
 * Vista previa de la pantalla de ajustes: muestra a Michi al tamaño real elegido
 * y va pasando por sus animaciones. Tocarla salta a la siguiente.
 */
class CatPreviewView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    private val sprites = CatSprites.get(context)
    private val density = resources.displayMetrics.density
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
    private val dst = RectF()

    private val demo = listOf(
        Clips.IDLE to 4_000L,
        Clips.WALK to 2_400L,
        Clips.SIT to 5_000L,
        Clips.PLAY to 2_400L,
        Clips.RUN to 1_600L,
        Clips.STRETCH to 3_000L,
        Clips.SLEEP to 4_500L,
    )
    private var index = 0
    private var segmentStart = SystemClock.uptimeMillis()

    var sizePercent: Int = 100
        set(value) {
            field = value
            invalidate()
        }

    init {
        isClickable = true
    }

    override fun onDraw(canvas: Canvas) {
        val now = SystemClock.uptimeMillis()
        if (now - segmentStart >= demo[index].second) nextClip(now)
        val clip = demo[index].first
        val elapsed = now - segmentStart
        val box = sprites.box(clip.anim)

        val margin = 16f * density
        val wanted = PetPrefs.BASE_HEIGHT_DP * density * (sizePercent / 100f) / sprites.standingHeight
        // Si el gato es más grande que la tarjeta, se reduce para que quepa.
        val fit = min(
            (height - 2 * margin) / (sprites.box(Anim.JUMP).height().coerceAtLeast(sprites.standingHeight)),
            (width - 2 * margin) / (2 * sprites.maxHalfWidth),
        )
        val scale = min(wanted, fit)

        val cx = width / 2f
        val baseline = height - margin
        dst.set(
            cx + (box.left - sprites.anchorX) * scale,
            baseline - box.height() * scale,
            cx + (box.right - sprites.anchorX) * scale,
            baseline,
        )
        canvas.drawBitmap(sprites.frame(clip.anim, clip.frameAt(elapsed)), null, dst, paint)

        val untilFrame = clip.timeToNextChange(elapsed) ?: Long.MAX_VALUE
        val untilSegment = demo[index].second - elapsed
        postInvalidateDelayed(min(untilFrame, untilSegment).coerceIn(16L, 1_000L))
    }

    private fun nextClip(now: Long) {
        index = (index + 1) % demo.size
        segmentStart = now
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_UP) {
            nextClip(SystemClock.uptimeMillis())
            invalidate()
            performClick()
        }
        return true
    }
}
