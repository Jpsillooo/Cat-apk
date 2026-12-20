package com.catapk.michi

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Rect

/**
 * Animaciones del gato.
 *
 * Las 8 primeras pertenecen a la hoja principal (`cat_sprite_sheet.png`) y las 8
 * siguientes a la segunda hoja opcional (`cat_sprite_sheet_2.png`), en el mismo orden
 * que las filas de cada imagen. Todos los sprites miran a la derecha.
 */
enum class Anim(val sheet: Int, val row: Int, val fallback: Int = 0) {
    // Hoja principal (obligatoria)
    IDLE(0, 0),      // De pie y parpadeando
    WALK(0, 1),      // Andando
    RUN(0, 2),       // Corriendo
    SIT(0, 3),       // Sentado
    SLEEP(0, 4),     // Durmiendo (hecho una bola)
    JUMP(0, 5),      // Saltando
    PLAY(0, 6),      // Jugando con las patitas
    STRETCH(0, 7),   // Estirándose

    // Segunda hoja (opcional: res/drawable-nodpi/cat_sprite_sheet_2.png)
    CLIMB(1, 0, fallback = 1),   // 1. Trepar por la pared
    HANG(1, 1, fallback = 1),    // 2. Colgar del techo
    STALK(1, 2, fallback = 5),   // 3. Acechar agachado
    POUNCE(1, 3, fallback = 5),  // 4. Atacar o lanzarse
    PURR(1, 4, fallback = 3),    // 5. Ronronear al acariciarlo
    YAWN(1, 5, fallback = 3),    // 6. Bostezar
    SCARED(1, 6, fallback = 0),  // 7. Asustado
    MEOW(1, 7, fallback = 3),    // 8. Maullar
}

/**
 * Recorta la hoja de sprites principal (4 columnas x 8 filas) y, si existe, la segunda
 * hoja opcional (`res/drawable-nodpi/cat_sprite_sheet_2.png`) una sola vez por proceso.
 *
 * Para cada fila se calcula la caja que envuelve sus 4 fotogramas (ignorando píxeles
 * transparentes). Así la ventana flotante se ajusta exactamente al gato y todos los
 * fotogramas de una animación comparten origen: no hay saltos entre fotogramas y los
 * pies quedan alineados con su superficie.
 *
 * Si la segunda hoja tiene distinta resolución que la primera, [scaleMultiplier] iguala
 * automáticamente el tamaño visual del gato entre ambas hojas.
 */
class CatSprites private constructor(
    private val main: SheetData,
    private val extra: SheetData?,
    private val extraScale: Float,
) {
    /** Indica si la segunda hoja opcional (`cat_sprite_sheet_2.png`) está disponible. */
    val hasExtra: Boolean = extra != null

    val cellWidth: Int get() = main.cellWidth
    val cellHeight: Int get() = main.cellHeight

    /** Centro horizontal de la celda en la hoja principal. */
    val anchorX: Float get() = main.anchorX

    /** Altura del gato de pie (hoja principal): referencia para el tamaño en pantalla. */
    val standingHeight: Int = main.boxes[Anim.IDLE.row].height()

    /**
     * Mitad de anchura más grande entre todas las animaciones (en píxeles equivalentes
     * a la hoja principal), para mantener al gato siempre dentro de la pantalla.
     */
    val maxHalfWidth: Float = run {
        val mainMax = main.boxes.maxOf { maxOf(main.anchorX - it.left, it.right - main.anchorX) }
        val extraMax = extra?.boxes?.maxOf {
            maxOf(extra.anchorX - it.left, it.right - extra.anchorX) * extraScale
        } ?: 0f
        maxOf(mainMax, extraMax)
    }

    fun isAvailable(anim: Anim): Boolean = anim.sheet == 0 || extra != null

    fun anchorX(anim: Anim): Float =
        if (anim.sheet == 1 && extra != null) extra.anchorX else main.anchorX

    /** Factor relativo de escala respecto a la hoja principal (1f en hoja 1). */
    fun scaleMultiplier(anim: Anim): Float =
        if (anim.sheet == 1 && extra != null) extraScale else 1f

    fun box(anim: Anim): Rect =
        if (anim.sheet == 1 && extra != null) extra.boxes[anim.row]
        else main.boxes[if (anim.sheet == 0) anim.row else anim.fallback]

    fun frame(anim: Anim, index: Int): Bitmap {
        val col = index.coerceIn(0, COLUMNS - 1)
        return if (anim.sheet == 1 && extra != null) extra.frames[anim.row][col]
        else main.frames[if (anim.sheet == 0) anim.row else anim.fallback][col]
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
        const val COLUMNS = 4
        const val ROWS = 8
        /** Por debajo de este alfa un píxel se considera fondo. */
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
            val main = decodeSheet(context, R.drawable.cat_sprite_sheet)
                ?: error("No se pudo cargar cat_sprite_sheet.png")

            val extraId = context.resources.getIdentifier(
                "cat_sprite_sheet_2", "drawable", context.packageName
            )
            val extra = if (extraId != 0) decodeSheet(context, extraId) else null
            val extraScale = if (extra != null && extra.cellHeight > 0) {
                main.cellHeight.toFloat() / extra.cellHeight.toFloat()
            } else {
                1f
            }
            return CatSprites(main, extra, extraScale)
        }

        private fun decodeSheet(context: Context, resId: Int): SheetData? {
            val options = BitmapFactory.Options().apply {
                inScaled = false
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val sheet = try {
                BitmapFactory.decodeResource(context.resources, resId, options)
            } catch (_: RuntimeException) {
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

            // Si la hoja tiene exactamente 8 franjas horizontales separadas por transparencia
            // (por ejemplo, cuando una animación vertical como trepar supera 1/8 de altura),
            // respetamos sus límites reales para no cortar la cola ni mezclar filas.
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

        /**
         * Detecta las franjas verticales ocupadas en la hoja; solo se usa si hay
         * exactamente [ROWS] bandas limpiamente separadas.
         */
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

/**
 * Una secuencia de fotogramas de una fila, con la duración de cada uno.
 * Permite repetir fotogramas (p. ej. ida y vuelta) y mantener algunos más tiempo,
 * que es lo que hace que el gato parezca natural en lugar de un bucle mecánico.
 */
class Clip(
    val anim: Anim,
    private val frames: IntArray,
    private val durations: IntArray,
    val loop: Boolean,
) {
    private val total: Long = durations.sum().toLong()

    /** Columna (0..3) que toca mostrar tras [elapsed] ms. */
    fun frameAt(elapsed: Long): Int = frames[indexAt(elapsed)]

    /** ¿Ha terminado un clip que no se repite? */
    fun isFinished(elapsed: Long): Boolean = !loop && elapsed >= total

    /** Milisegundos (de clip) hasta el próximo cambio de fotograma; null si ya no cambia. */
    fun timeToNextChange(elapsed: Long): Long? {
        if (frames.size <= 1 && loop) return null
        if (!loop && elapsed >= total) return null
        val t = if (loop) elapsed % total else elapsed
        var acc = 0L
        for (d in durations) {
            acc += d
            if (t < acc) return acc - t
        }
        return null
    }

    private fun indexAt(elapsed: Long): Int {
        if (frames.size == 1) return 0
        val t = if (loop) elapsed % total else elapsed.coerceAtMost(total - 1)
        var acc = 0L
        for (i in durations.indices) {
            acc += durations[i]
            if (t < acc) return i
        }
        return durations.size - 1
    }

    companion object {
        /** Crea un clip a partir de pares (columna, duración en ms). */
        fun of(anim: Anim, loop: Boolean, vararg steps: Pair<Int, Int>) = Clip(
            anim,
            IntArray(steps.size) { steps[it].first },
            IntArray(steps.size) { steps[it].second },
            loop,
        )
    }
}

/** Coreografía de cada animación. */
object Clips {
    // Hoja principal
    val IDLE = Clip.of(
        Anim.IDLE, true,
        0 to 1600, 2 to 420, 3 to 480, 2 to 420, 0 to 1100, 1 to 130, 0 to 900, 1 to 120, 0 to 140, 1 to 120,
    )
    val WALK = Clip.of(Anim.WALK, true, 0 to 150, 1 to 150, 2 to 150, 3 to 150)
    val RUN = Clip.of(Anim.RUN, true, 0 to 90, 1 to 90, 2 to 90, 3 to 90)

    // Sentado: parpadea, mira hacia arriba y se lame la patita.
    val SIT = Clip.of(
        Anim.SIT, true,
        0 to 1800, 1 to 140, 0 to 1300, 2 to 1100, 0 to 1500, 1 to 140, 0 to 800,
        3 to 380, 1 to 260, 3 to 380, 1 to 260, 3 to 420, 1 to 500, 0 to 1200,
    )

    // Caricias (hoja principal): ojos cerrados (fotograma 2 = col 1) y mirando arriba (fotograma 3 = col 2).
    val PET_EYES_CLOSED = Clip.of(Anim.SIT, true, 1 to 1000)
    val PET_LOOK_UP = Clip.of(Anim.SIT, true, 2 to 1000)
    val WATCH_UP = Clip.of(Anim.SIT, true, 2 to 1400, 0 to 450, 2 to 1100, 1 to 140)

    // Durmiendo: respiración lenta de ida y vuelta.
    val SLEEP = Clip.of(Anim.SLEEP, true, 0 to 650, 1 to 600, 2 to 650, 3 to 900, 2 to 600, 1 to 600)

    val PLAY = Clip.of(Anim.PLAY, true, 0 to 170, 1 to 150, 2 to 150, 3 to 200, 2 to 150, 1 to 150)

    // Estiramiento completo, una sola vez.
    val STRETCH = Clip.of(Anim.STRETCH, false, 0 to 300, 1 to 650, 2 to 1200, 1 to 350, 3 to 450)

    // Salto por fases: agacharse (fotograma 1 = col 0), subir, caer, aterrizar.
    val CROUCH = Clip.of(Anim.JUMP, false, 0 to 180)
    val CROUCH_HOLD = Clip.of(Anim.JUMP, true, 0 to 600)
    val RISING = Clip.of(Anim.JUMP, true, 1 to 1000)
    val FALLING = Clip.of(Anim.JUMP, true, 2 to 1000)
    val LANDING = Clip.of(Anim.JUMP, false, 3 to 230)

    // En brazos: patitas estiradas colgando.
    val HELD = Clip.of(Anim.JUMP, true, 1 to 1000)

    // Segunda hoja opcional (cat_sprite_sheet_2.png)
    val CLIMB_UP = Clip.of(Anim.CLIMB, true, 0 to 150, 1 to 150, 2 to 150, 3 to 150)
    val CLIMB_DOWN = Clip.of(Anim.CLIMB, true, 3 to 185, 2 to 185, 1 to 185, 0 to 185)
    val CLIMB_IDLE = Clip.of(Anim.CLIMB, true, 0 to 1700, 1 to 550, 0 to 1300, 2 to 500)

    val HANG_MOVE = Clip.of(Anim.HANG, true, 0 to 190, 1 to 190, 2 to 190, 1 to 190)
    val HANG_IDLE = Clip.of(Anim.HANG, true, 0 to 1400, 1 to 650, 2 to 900, 1 to 650)
    val HANG_DROP = Clip.of(Anim.HANG, false, 3 to 210)

    val STALK = Clip.of(Anim.STALK, true, 0 to 210, 1 to 190, 2 to 190, 3 to 220)
    val STALK_CROUCH = Clip.of(Anim.STALK, false, 0 to 140, 3 to 200)
    val POUNCE_AIR = Clip.of(Anim.POUNCE, true, 1 to 200, 2 to 200)
    val POUNCE_STRIKE = Clip.of(Anim.POUNCE, false, 0 to 110, 1 to 150, 2 to 150, 3 to 160)

    val PURR = Clip.of(Anim.PURR, true, 0 to 460, 1 to 520, 2 to 520, 3 to 460)
    val YAWN = Clip.of(Anim.YAWN, false, 0 to 260, 1 to 720, 2 to 420, 3 to 360)
    val SCARED = Clip.of(Anim.SCARED, false, 0 to 150, 1 to 190, 2 to 340, 3 to 380, 2 to 230, 1 to 190)
    val MEOW = Clip.of(Anim.MEOW, false, 0 to 190, 1 to 320, 2 to 360, 3 to 240)
}
