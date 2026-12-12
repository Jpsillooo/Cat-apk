package com.catapk.michi

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Rect

/**
 * Las 8 filas de la hoja de sprites, en el mismo orden que la imagen.
 * Todos los sprites miran a la derecha; para ir a la izquierda se voltean.
 */
enum class Anim(val row: Int) {
    IDLE(0),      // De pie y parpadeando
    WALK(1),      // Andando
    RUN(2),       // Corriendo
    SIT(3),       // Sentado
    SLEEP(4),     // Durmiendo (hecho una bola)
    JUMP(5),      // Saltando
    PLAY(6),      // Jugando con las patitas
    STRETCH(7),   // Estirándose
}

/**
 * Recorta la hoja de sprites (4 columnas x 8 filas) una sola vez por proceso.
 *
 * Para cada fila se calcula la caja que envuelve sus 4 fotogramas (ignorando los
 * píxeles transparentes). Así la ventana flotante puede ajustarse exactamente al
 * gato y todos los fotogramas de una animación comparten origen: no hay saltos
 * entre fotogramas y los pies quedan siempre en la misma línea (la base de la caja).
 *
 * Coordenadas de "celda": (0,0) es la esquina superior izquierda de la celda del
 * sprite en la hoja. El punto de anclaje horizontal del gato es el centro de la celda.
 */
class CatSprites private constructor(
    val cellWidth: Int,
    val cellHeight: Int,
    private val frames: Array<Array<Bitmap>>,
    private val boxes: Array<Rect>,
) {
    /** Centro horizontal de la celda: el gato "está" ahí aunque se voltee. */
    val anchorX: Float = cellWidth / 2f

    /** Mitad de anchura más grande entre todas las animaciones (para no salirse de la pantalla). */
    val maxHalfWidth: Float = boxes.maxOf { maxOf(anchorX - it.left, it.right - anchorX) }

    /** Altura del gato de pie: referencia para el tamaño en pantalla. */
    val standingHeight: Int = boxes[Anim.IDLE.row].height()

    fun box(anim: Anim): Rect = boxes[anim.row]

    fun frame(anim: Anim, index: Int): Bitmap = frames[anim.row][index.coerceIn(0, COLUMNS - 1)]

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

        private fun load(context: Context): CatSprites {
            val options = BitmapFactory.Options().apply {
                inScaled = false // la hoja está en drawable-nodpi, pero por si acaso
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val sheet = BitmapFactory.decodeResource(context.resources, R.drawable.cat_sprite_sheet, options)
            val cellW = sheet.width / COLUMNS
            val cellH = sheet.height / ROWS
            val pixels = IntArray(cellW * cellH)

            val boxes = Array(ROWS) { row ->
                var left = cellW
                var top = cellH
                var right = 0
                var bottom = 0
                for (col in 0 until COLUMNS) {
                    sheet.getPixels(pixels, 0, cellW, col * cellW, row * cellH, cellW, cellH)
                    for (y in 0 until cellH) {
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
                if (right <= left || bottom <= top) {
                    Rect(0, 0, cellW, cellH) // fila vacía: no debería pasar
                } else {
                    Rect(
                        (left - PADDING).coerceAtLeast(0),
                        (top - PADDING).coerceAtLeast(0),
                        (right + PADDING).coerceAtMost(cellW),
                        // La base de la caja es la línea del suelo: los pies tocan aquí.
                        bottom,
                    )
                }
            }

            val frames = Array(ROWS) { row ->
                val box = boxes[row]
                Array(COLUMNS) { col ->
                    Bitmap.createBitmap(
                        sheet,
                        col * cellW + box.left,
                        row * cellH + box.top,
                        box.width(),
                        box.height(),
                    ).apply {
                        // Mipmaps: se ve bien incluso a tamaños pequeños.
                        setHasMipMap(true)
                        prepareToDraw()
                    }
                }
            }
            sheet.recycle()
            return CatSprites(cellW, cellH, frames, boxes)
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
    // De pie: mira, mueve la cola y parpadea de vez en cuando.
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

    // Durmiendo: respiración lenta de ida y vuelta.
    val SLEEP = Clip.of(Anim.SLEEP, true, 0 to 650, 1 to 600, 2 to 650, 3 to 900, 2 to 600, 1 to 600)

    val PLAY = Clip.of(Anim.PLAY, true, 0 to 170, 1 to 150, 2 to 150, 3 to 200, 2 to 150, 1 to 150)

    // Estiramiento completo, una sola vez.
    val STRETCH = Clip.of(Anim.STRETCH, false, 0 to 300, 1 to 650, 2 to 1200, 1 to 350, 3 to 450)

    // Salto por fases: agacharse, subir, caer, aterrizar.
    val CROUCH = Clip.of(Anim.JUMP, false, 0 to 180)
    val RISING = Clip.of(Anim.JUMP, true, 1 to 1000)
    val FALLING = Clip.of(Anim.JUMP, true, 2 to 1000)
    val LANDING = Clip.of(Anim.JUMP, false, 3 to 230)

    // En brazos: patitas estiradas colgando.
    val HELD = Clip.of(Anim.JUMP, true, 1 to 1000)
}
