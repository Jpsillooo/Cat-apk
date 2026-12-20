package com.catapk.michi

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.os.Build
import android.os.SystemClock
import android.util.Log
import android.view.Choreographer
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

/**
 * Ventana superpuesta aparte y NO táctil (`FLAG_NOT_TOUCHABLE`) que muestra pequeños
 * corazones en pixel art subiendo y desvaneciéndose mientras se acaricia a Michi.
 *
 * Solo permanece añadida al [WindowManager] mientras haya corazones activos; al
 * terminar el último se retira y deja de consumir fotogramas.
 */
class HeartsOverlay(
    context: Context,
    private val windowManager: WindowManager,
) {
    private class Heart(
        var x: Float,
        var y: Float,
        val birthTime: Long,
        val durationMs: Long,
        val risePx: Float,
        val swayPx: Float,
        val phase: Float,
        val sizePx: Float,
    )

    private val density = context.resources.displayMetrics.density
    private val choreographer = Choreographer.getInstance()
    private val rng = Random(SystemClock.uptimeMillis() xor 0x5A3CL)
    private val hearts = ArrayList<Heart>(12)

    private val windowW = (116f * density).roundToInt()
    private val windowH = (104f * density).roundToInt()

    private val view = HeartsView(context)
    private val params = WindowManager.LayoutParams(
        windowW, windowH,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
            WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
        PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        title = "MichiHearts"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
    }

    private var attached = false
    private var paused = false
    private var frameScheduled = false
    private var lastFrameMs = 0L

    private val frameCallback = Choreographer.FrameCallback {
        frameScheduled = false
        step()
    }

    /**
     * Lanza un corazón pequeño sobre el punto ([anchorX], [anchorY]) en coordenadas de pantalla.
     * [bounds] delimita el área visible para que los corazones no se corten arriba.
     */
    fun spawn(anchorX: Float, anchorY: Float, bounds: Rect) {
        if (paused) return
        val now = SystemClock.uptimeMillis()

        val targetLeft = (anchorX - windowW / 2f)
            .coerceIn(bounds.left.toFloat(), (bounds.right - windowW).coerceAtLeast(bounds.left).toFloat())
            .roundToInt()
        val targetTop = (anchorY - windowH * 0.78f)
            .coerceIn(bounds.top.toFloat(), (bounds.bottom - windowH).coerceAtLeast(bounds.top).toFloat())
            .roundToInt()

        if (!attached) {
            params.x = targetLeft
            params.y = targetTop
            try {
                windowManager.addView(view, params)
                attached = true
            } catch (e: RuntimeException) {
                Log.w(TAG, "No se pudo añadir la ventana de corazones", e)
                attached = false
                hearts.clear()
                return
            }
        } else if (params.x != targetLeft || params.y != targetTop) {
            val dx = (params.x - targetLeft).toFloat()
            val dy = (params.y - targetTop).toFloat()
            for (h in hearts) {
                h.x += dx
                h.y += dy
            }
            params.x = targetLeft
            params.y = targetTop
            try {
                windowManager.updateViewLayout(view, params)
            } catch (e: RuntimeException) {
                Log.w(TAG, "Error moviendo la ventana de corazones; se retira", e)
                clear()
                return
            }
        }

        val localX = (anchorX - params.x) + (rng.nextFloat() - 0.5f) * 36f * density
        val localY = (anchorY - params.y).coerceIn(windowH * 0.55f, windowH - 12f * density)
        val size = (13f + rng.nextFloat() * 5f) * density
        hearts.add(
            Heart(
                x = localX.coerceIn(size, windowW - size),
                y = localY,
                birthTime = now,
                durationMs = 950L + rng.nextInt(300),
                risePx = (48f + rng.nextFloat() * 24f) * density,
                swayPx = (6f + rng.nextFloat() * 7f) * density,
                phase = rng.nextFloat() * 6.283f,
                sizePx = size,
            )
        )
        if (hearts.size > 12) hearts.removeAt(0)
        view.invalidate()
        scheduleFrame()
    }

    fun pause() {
        paused = true
        clear()
    }

    fun resume() {
        paused = false
    }

    fun destroy() {
        paused = true
        clear()
    }

    private fun clear() {
        cancelFrame()
        hearts.clear()
        detach()
    }

    private fun detach() {
        if (attached) {
            attached = false
            try {
                windowManager.removeViewImmediate(view)
            } catch (e: RuntimeException) {
                Log.w(TAG, "Error retirando la ventana de corazones", e)
            }
        }
    }

    private fun step() {
        if (paused || !attached) return
        val now = SystemClock.uptimeMillis()
        if (now - lastFrameMs < 24L) {
            scheduleFrame()
            return
        }
        lastFrameMs = now
        val it = hearts.iterator()
        while (it.hasNext()) {
            val h = it.next()
            if (now - h.birthTime >= h.durationMs) it.remove()
        }
        if (hearts.isEmpty()) {
            detach()
            return
        }
        view.invalidate()
        scheduleFrame()
    }

    private fun scheduleFrame() {
        if (!frameScheduled && attached && !paused) {
            frameScheduled = true
            choreographer.postFrameCallback(frameCallback)
        }
    }

    private fun cancelFrame() {
        if (frameScheduled) {
            frameScheduled = false
            choreographer.removeFrameCallback(frameCallback)
        }
    }

    @SuppressLint("ViewConstructor")
    private inner class HeartsView(context: Context) : View(context) {
        private val paint = Paint().apply {
            isFilterBitmap = false
            isAntiAlias = false
        }
        private val dst = RectF()

        init {
            isFocusable = false
            isClickable = false
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }

        override fun onDraw(canvas: Canvas) {
            if (hearts.isEmpty()) return
            val bmp = ToySprites.heart
            val aspect = bmp.height.toFloat() / bmp.width.toFloat()
            val now = SystemClock.uptimeMillis()
            for (h in hearts) {
                val t = ((now - h.birthTime).toFloat() / h.durationMs).coerceIn(0f, 1f)
                val pop = if (t < 0.18f) 0.55f + (t / 0.18f) * 0.55f else 1.1f - (t - 0.18f) * 0.2f
                val alpha = when {
                    t < 0.15f -> (t / 0.15f * 255f)
                    t > 0.62f -> ((1f - t) / 0.38f * 255f)
                    else -> 255f
                }.roundToInt().coerceIn(0, 255)
                val cx = h.x + sin((t * 5.2f + h.phase).toDouble()).toFloat() * h.swayPx
                val cy = h.y - t * h.risePx
                val w = h.sizePx * pop
                val hh = w * aspect
                paint.alpha = alpha
                dst.set(cx - w / 2f, cy - hh / 2f, cx + w / 2f, cy + hh / 2f)
                canvas.drawBitmap(bmp, null, dst, paint)
            }
        }
    }

    private companion object {
        const val TAG = "HeartsOverlay"
    }
}
