package com.catapk.michi

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Rect
import android.util.Log

/**
 * Recorta la hoja principal (`cat_sprite_sheet.png`) y, si existen, las dos hojas opcionales
 * (`cat_sprite_sheet_2.png` y `cat_sprite_sheet_top.png`) una sola vez por proceso.
 *
 * Para cada fila (4 columnas) calcula la caja común que envuelve sus fotogramas ignorando
 * los píxeles transparentes. Si las hojas opcionales tienen distinta resolución que la hoja
 * principal, [scaleMultiplier] iguala automáticamente el tamaño visual del gato.
 */
class CatSprites private constructor(
    private val main: SheetData,
    private val extra: SheetData?,
    private val extraScale: Float,
    private val top: SheetData?,
    private val topScale: Float,
) {
    /** Indica si está disponible la hoja lateral extra (`cat_sprite_sheet_2.png`). */
    val hasExtra: Boolean = extra != null

    /** Indica si está disponible la hoja cenital (`cat_sprite_sheet_top.png`). */
    val hasTop: Boolean = top != null

    val cellWidth: Int get() = main.cellWidth
    val cellHeight: Int get() = main.cellHeight

    /** Centro horizontal de la celda en la hoja principal. */
    val anchorX: Float get() = main.anchorX

    /** Altura del gato de pie (hoja principal): referencia para el tamaño en pantalla. */
    val standingHeight: Int = main.boxes[Anim.IDLE.row].height()

    /**
     * Mitad de anchura máxima entre todas las animaciones (en píxeles equivalentes a hoja 1),
     * para mantener al gato siempre dentro de la pantalla.
     */
    val maxHalfWidth: Float = run {
        val mainMax = main.boxes.maxOf { maxOf(main.anchorX - it.left, it.right - main.anchorX) }
        val extraMax = extra?.boxes?.maxOf {
            maxOf(extra.anchorX - it.left, it.right - extra.anchorX) * extraScale
        } ?: 0f
        val topMax = top?.boxes?.maxOf {
            maxOf(it.width(), it.height()) * 0.5f * topScale
        } ?: 0f
        maxOf(mainMax, extraMax, topMax)
    }

    /** Mitad de altura representativa en píxeles equivalentes a la hoja principal. */
    val typicalHalfHeight: Float = standingHeight * 0.5f

    fun isAvailable(anim: Anim): Boolean = when (anim.sheet) {
        0 -> true
        1 -> extra != null
        2 -> top != null
        else -> false
    }

    fun anchorX(anim: Anim): Float = when {
        anim.sheet == 1 && extra != null -> extra.anchorX
        anim.sheet == 2 && top != null -> top.anchorX
        else -> main.anchorX
    }

    /** Factor relativo de escala respecto a la hoja principal (1f en hoja 0). */
    fun scaleMultiplier(anim: Anim): Float = when {
        anim.sheet == 1 && extra != null -> extraScale
        anim.sheet == 2 && top != null -> topScale
        else -> 1f
    }

    fun box(anim: Anim): Rect = when {
        anim.sheet == 1 && extra != null -> extra.boxes[anim.row]
        anim.sheet == 2 && top != null -> top.boxes[anim.row]
        anim.sheet == 0 -> main.boxes[anim.row]
        else -> main.boxes[anim.fallbackRow]
    }

    fun frame(anim: Anim, index: Int): Bitmap {
        val col = index.coerceIn(0, COLUMNS - 1)
        return when {
            anim.sheet == 1 && extra != null -> extra.frames[anim.row][col]
            anim.sheet == 2 && top != null -> top.frames[anim.row][col]
            anim.sheet == 0 -> main.frames[anim.row][col]
            else -> main.frames[anim.fallbackRow][col]
        }
    }

    private class SheetData(
        val cellWidth: Int,
        val cellHeight: Int,
        val frames: Array<Array<Bitmap>>,
        val boxes: Array<Rect>,
    ) {
        val anchorX: Float = cellWidth / 2f
    }

    companion object {
        private const val TAG = "CatSprites"
        const val COLUMNS = 4
        const val ROWS = 8
        private const val ALPHA_THRESHOLD = 40
        private const val PADDING = 1

        @Volatile
        private var instance: CatSprites? = null

        fun get(context: Context): CatSprites =
            instance ?: synchronized(this) {
                instance ?: load(context.applicationContext).also { instance = it }
            }

        @SuppressLint("DiscouragedApi")
        private fun load(context: Context): CatSprites {
            val main = decodeSheet(context, R.drawable.cat_sprite_sheet, "cat_sprite_sheet")
                ?: error("No se pudo cargar cat_sprite_sheet.png")

            val extraId = context.resources.getIdentifier(
                "cat_sprite_sheet_2", "drawable", context.packageName
            )
            val extra = if (extraId != 0) decodeSheet(context, extraId, "cat_sprite_sheet_2") else null
            val extraScale = if (extra != null && extra.cellHeight > 0) {
                main.cellHeight.toFloat() / extra.cellHeight.toFloat()
            } else {
                1f
            }

            val topId = context.resources.getIdentifier(
                "cat_sprite_sheet_top", "drawable", context.packageName
            )
            val top = if (topId != 0) decodeSheet(context, topId, "cat_sprite_sheet_top") else null
            val topScale = if (top != null && top.cellHeight > 0) {
                main.cellHeight.toFloat() / top.cellHeight.toFloat()
            } else {
                1f
            }

            return CatSprites(main, extra, extraScale, top, topScale)
        }

        private fun decodeSheet(context: Context, resId: Int, name: String): SheetData? {
            val options = BitmapFactory.Options().apply {
                inScaled = false
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val sheet = try {
                BitmapFactory.decodeResource(context.resources, resId, options)
            } catch (e: RuntimeException) {
                Log.w(TAG, "Error decodificando $name", e)
                null
            } ?: return null

            val width = sheet.width
            val height = sheet.height
            val cellW = width / COLUMNS
            val cellH = height / ROWS
            if (cellW <= 0 || cellH <= 0) {
                sheet.recycle()
                return null
            }

            // Detecta las 8 franjas reales si están limpiamente separadas por transparencia.
            val rowBands = findRowBands(sheet, width, height) ?: Array(ROWS) { row ->
                IntRange(row * cellH, (row + 1) * cellH - 1)
            }

            val boxes = Array(ROWS) { Rect() }
            val frames = Array(ROWS) { row ->
                val band = rowBands[row]
                val bandTop = band.first
                val bandH = band.last - band.first + 1
                val pixels = IntArray(cellW * bandH)

                var left = cellW
                var top = bandH
                var right = 0
                var bottom = 0
                for (col in 0 until COLUMNS) {
                    sheet.getPixels(pixels, 0, cellW, col * cellW, bandTop, cellW, bandH)
                    for (y in 0 until bandH) {
                        val offset = y * cellW
                        for (x in 0 until cellW) {
                            if ((pixels[offset + x] ushr 24) > ALPHA_THRESHOLD) {
                                if (x < left) left = x
                                if (x + 1 > right) right = x + 1
                                if (y < top) top = y
                                if (y + 1 > bottom) bottom = y + 1
                            }
                        }
                    }
                }
                val box = if (right <= left || bottom <= top) {
                    Rect(0, 0, cellW, bandH)
                } else {
                    Rect(
                        (left - PADDING).coerceAtLeast(0),
                        (top - PADDING).coerceAtLeast(0),
                        (right + PADDING).coerceAtMost(cellW),
                        bottom,
                    )
                }
                boxes[row] = box

                Array(COLUMNS) { col ->
                    Bitmap.createBitmap(
                        sheet,
                        col * cellW + box.left,
                        bandTop + box.top,
                        box.width(),
                        box.height(),
                    ).apply {
                        setHasMipMap(true)
                        prepareToDraw()
                    }
                }
            }
            sheet.recycle()
            return SheetData(cellW, cellH, frames, boxes)
        }

        private fun findRowBands(sheet: Bitmap, width: Int, height: Int): Array<IntRange>? {
            val rowPixels = IntArray(width)
            val bands = ArrayList<IntRange>(ROWS + 2)
            var inBand = false
            var start = 0
            for (y in 0 until height) {
                sheet.getPixels(rowPixels, 0, width, 0, y, width, 1)
                var hasOpaque = false
                for (x in 0 until width) {
                    if ((rowPixels[x] ushr 24) > ALPHA_THRESHOLD) {
                        hasOpaque = true
                        break
                    }
                }
                if (hasOpaque && !inBand) {
                    start = y
                    inBand = true
                } else if (!hasOpaque && inBand) {
                    bands.add(IntRange(start, y - 1))
                    inBand = false
                }
            }
            if (inBand) bands.add(IntRange(start, height - 1))
            return if (bands.size == ROWS) bands.toTypedArray() else null
        }
    }
}
