package com.catapk.michi

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View

/**
 * La vista que vive dentro de la ventana flotante. Solo dibuja el fotograma actual,
 * ajustado a toda la ventana (que mide exactamente lo que mide el gato), con el volteo
 * y la rotación necesarios según la superficie en la que esté.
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

    init {
        // El gato no necesita foco ni accesibilidad de teclado: es decorativo.
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    /** Cambia el fotograma o su transformación; solo redibuja si algo ha cambiado. */
    fun show(frame: Bitmap, flipX: Boolean, flipY: Boolean = false, rotationDeg: Float = 0f) {
        if (frame !== bitmap || flipX != this.flipX || flipY != this.flipY || rotationDeg != this.rotationDeg) {
            bitmap = frame
            this.flipX = flipX
            this.flipY = flipY
            this.rotationDeg = rotationDeg
            invalidate()
        }
    }

    override fun onDraw(canvas: Canvas) {
        val bmp = bitmap ?: return
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        if (!flipX && !flipY && rotationDeg == 0f) {
            dst.set(0f, 0f, w, h)
            canvas.drawBitmap(bmp, null, dst, paint)
            return
        }

        val swapped = rotationDeg == 90f || rotationDeg == -90f
        val dw = if (swapped) h else w
        val dh = if (swapped) w else h
        dst.set(-dw / 2f, -dh / 2f, dw / 2f, dh / 2f)

        val save = canvas.save()
        canvas.translate(w / 2f, h / 2f)
        if (rotationDeg != 0f) canvas.rotate(rotationDeg)
        if (flipX || flipY) canvas.scale(if (flipX) -1f else 1f, if (flipY) -1f else 1f)
        canvas.drawBitmap(bmp, null, dst, paint)
        canvas.restoreToCount(save)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean = touchHandler(event)
}
