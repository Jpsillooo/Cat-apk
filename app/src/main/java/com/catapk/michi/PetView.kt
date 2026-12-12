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
 * estirado para ocupar toda la ventana (que mide exactamente lo que mide el gato).
 */
@SuppressLint("ViewConstructor")
class PetView(
    context: Context,
    private val touchHandler: (MotionEvent) -> Boolean,
) : View(context) {

    private val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
    private val dst = RectF()
    private var bitmap: Bitmap? = null
    private var flipped = false

    init {
        // El gato no necesita foco ni accesibilidad de teclado: es decorativo.
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    /** Cambia el fotograma; solo redibuja si algo ha cambiado. */
    fun show(frame: Bitmap, flip: Boolean) {
        if (frame !== bitmap || flip != flipped) {
            bitmap = frame
            flipped = flip
            invalidate()
        }
    }

    override fun onDraw(canvas: Canvas) {
        val bmp = bitmap ?: return
        dst.set(0f, 0f, width.toFloat(), height.toFloat())
        if (flipped) {
            val save = canvas.save()
            canvas.scale(-1f, 1f, width / 2f, 0f)
            canvas.drawBitmap(bmp, null, dst, paint)
            canvas.restoreToCount(save)
        } else {
            canvas.drawBitmap(bmp, null, dst, paint)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean = touchHandler(event)
}
