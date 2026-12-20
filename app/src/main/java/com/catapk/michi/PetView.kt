package com.catapk.michi

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs

/**
 * Vista dentro de la ventana flotante de Michi. Dibuja el fotograma actual centrado
 * con su tamaño sin rotar ([spriteDrawW] x [spriteDrawH]), aplicando el volteo, el giro
 * diagonal y el ligero rebote de escala al aterrizar o saltar en 2D.
 */
@SuppressLint("ViewConstructor")
class PetView(
    context: Context,
    private val touchHandler: (MotionEvent) -> Boolean,
) : View(context) {

    private val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
    private val dst = RectF()
    private var bitmap: Bitmap? = null
    private var flipX = false
    private var flipY = false
    private var rotationDeg = 0f
    private var spriteDrawW = 0f
    private var spriteDrawH = 0f
    private var scaleBounce = 1f

    init {
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    /** Cambia el fotograma o su transformación; solo redibuja si algo ha cambiado. */
    fun show(
        frame: Bitmap,
        flipX: Boolean,
        flipY: Boolean = false,
        rotationDeg: Float = 0f,
        drawW: Float = 0f,
        drawH: Float = 0f,
        scaleBounce: Float = 1f,
    ) {
        val changed = frame !== bitmap ||
            flipX != this.flipX ||
            flipY != this.flipY ||
            abs(rotationDeg - this.rotationDeg) > 0.25f ||
            abs(drawW - spriteDrawW) > 0.5f ||
            abs(drawH - spriteDrawH) > 0.5f ||
            abs(scaleBounce - this.scaleBounce) > 0.005f
        if (changed) {
            bitmap = frame
            this.flipX = flipX
            this.flipY = flipY
            this.rotationDeg = rotationDeg
            spriteDrawW = drawW
            spriteDrawH = drawH
            this.scaleBounce = scaleBounce
            invalidate()
        }
    }

    override fun onDraw(canvas: Canvas) {
        val bmp = bitmap ?: return
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val dw = if (spriteDrawW > 0f) spriteDrawW else w
        val dh = if (spriteDrawH > 0f) spriteDrawH else h

        if (!flipX && !flipY && rotationDeg == 0f && abs(scaleBounce - 1f) < 0.005f &&
            abs(dw - w) < 1f && abs(dh - h) < 1f
        ) {
            dst.set(0f, 0f, w, h)
            canvas.drawBitmap(bmp, null, dst, paint)
            return
        }

        dst.set(-dw / 2f, -dh / 2f, dw / 2f, dh / 2f)
        val save = canvas.save()
        canvas.translate(w / 2f, h / 2f)
        if (abs(scaleBounce - 1f) >= 0.005f) {
            canvas.scale(scaleBounce, scaleBounce)
        }
        if (rotationDeg != 0f) canvas.rotate(rotationDeg)
        if (flipX || flipY) canvas.scale(if (flipX) -1f else 1f, if (flipY) -1f else 1f)
        canvas.drawBitmap(bmp, null, dst, paint)
        canvas.restoreToCount(save)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean = touchHandler(event)
}
