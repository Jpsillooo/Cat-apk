package com.catapk.michi

/** Modo de desplazamiento de Michi sobre la pantalla. */
enum class MotionMode {
    /** Toda la pantalla es su suelo en 2D (vista lateral y vista cenital). */
    FULL_SCREEN,
    /** Modo clásico limitado al borde inferior con gravedad hacia abajo. */
    BOTTOM_ONLY,
}

/** Perspectiva visual activa para el gato. */
enum class ViewPerspective {
    SIDE,
    TOP,
}

/**
 * Animaciones del gato en las tres hojas de sprites (todas 4 columnas x 8 filas):
 * - Hoja 0 (obligatoria): `cat_sprite_sheet.png` (vista lateral mirando a la derecha).
 * - Hoja 1 (opcional): `cat_sprite_sheet_2.png` (animaciones laterales extra).
 * - Hoja 2 (opcional): `cat_sprite_sheet_top.png` (vista cenital con cabeza hacia arriba).
 */
enum class Anim(val sheet: Int, val row: Int, val fallbackRow: Int = 0) {
    // Hoja 0: vista lateral principal (obligatoria)
    IDLE(0, 0),      // De pie y parpadeando
    WALK(0, 1),      // Andando
    RUN(0, 2),       // Corriendo
    SIT(0, 3),       // Sentado
    SLEEP(0, 4),     // Durmiendo (hecho una bola)
    JUMP(0, 5),      // Saltando
    PLAY(0, 6),      // Jugando con las patitas
    STRETCH(0, 7),   // Estirándose

    // Hoja 1: vista lateral extra (opcional: res/drawable-nodpi/cat_sprite_sheet_2.png)
    CLIMB(1, 0, fallbackRow = 1),   // 1. Trepar por la pared
    HANG(1, 1, fallbackRow = 1),    // 2. Colgar del techo
    STALK(1, 2, fallbackRow = 5),   // 3. Acechar agachado
    POUNCE(1, 3, fallbackRow = 5),  // 4. Atacar o lanzarse
    PURR(1, 4, fallbackRow = 3),    // 5. Ronronear al acariciarlo
    YAWN(1, 5, fallbackRow = 3),    // 6. Bostezar
    SCARED(1, 6, fallbackRow = 0),  // 7. Asustado
    MEOW(1, 7, fallbackRow = 3),    // 8. Maullar

    // Hoja 2: vista cenital (opcional: res/drawable-nodpi/cat_sprite_sheet_top.png)
    TOP_WALK(2, 0, fallbackRow = 1),    // 1. Andar
    TOP_RUN(2, 1, fallbackRow = 2),     // 2. Correr
    TOP_IDLE(2, 2, fallbackRow = 0),    // 3. Quieto (moviendo la cola)
    TOP_SIT(2, 3, fallbackRow = 3),     // 4. Sentado
    TOP_SLEEP(2, 4, fallbackRow = 4),   // 5. Durmiendo hecho una bola
    TOP_POUNCE(2, 5, fallbackRow = 5),  // 6. Abalanzarse o saltar
    TOP_PLAY(2, 6, fallbackRow = 6),    // 7. Jugar con las patas
    TOP_STRETCH(2, 7, fallbackRow = 7), // 8. Estirarse
}

/**
 * Rectángulo puro de Kotlin (sin dependencia de Android) para la zona visible de pantalla.
 */
data class WorldBounds(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
) {
    val width: Float get() = (right - left).coerceAtLeast(0f)
    val height: Float get() = (bottom - top).coerceAtLeast(0f)
    val centerX: Float get() = (left + right) / 2f
    val centerY: Float get() = (top + bottom) / 2f
    val isEmpty: Boolean get() = right <= left || bottom <= top
}

/**
 * Secuencia de fotogramas de una fila con la duración de cada paso.
 * Permite repetir fotogramas e ida y vuelta para que las animaciones parezcan naturales.
 */
class Clip(
    val anim: Anim,
    private val frames: IntArray,
    private val durations: IntArray,
    val loop: Boolean,
) {
    val totalDurationMs: Long = durations.sum().toLong().coerceAtLeast(1L)

    /** Columna (0..3) que toca mostrar tras [elapsed] ms. */
    fun frameAt(elapsed: Long): Int = frames[indexAt(elapsed.coerceAtLeast(0L))]

    /** ¿Ha terminado un clip de una sola reproducción? */
    fun isFinished(elapsed: Long): Boolean = !loop && elapsed >= totalDurationMs

    /** Milisegundos hasta el próximo cambio de fotograma; null si ya no cambia. */
    fun timeToNextChange(elapsed: Long): Long? {
        val safeElapsed = elapsed.coerceAtLeast(0L)
        if (frames.size <= 1 && loop) return null
        if (!loop && safeElapsed >= totalDurationMs) return null
        val t = if (loop) safeElapsed % totalDurationMs else safeElapsed
        var acc = 0L
        for (d in durations) {
            acc += d
            if (t < acc) return acc - t
        }
        return null
    }

    private fun indexAt(elapsed: Long): Int {
        if (frames.size == 1) return 0
        val t = if (loop) elapsed % totalDurationMs else elapsed.coerceAtMost(totalDurationMs - 1)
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

/** Coreografía de todas las animaciones (lateral, extra y cenital). */
object Clips {
    // Hoja 0 (lateral principal)
    val IDLE = Clip.of(
        Anim.IDLE, true,
        0 to 1600, 2 to 420, 3 to 480, 2 to 420, 0 to 1100, 1 to 130, 0 to 900, 1 to 120, 0 to 140, 1 to 120,
    )
    val WALK = Clip.of(Anim.WALK, true, 0 to 150, 1 to 150, 2 to 150, 3 to 150)
    val RUN = Clip.of(Anim.RUN, true, 0 to 90, 1 to 90, 2 to 90, 3 to 90)
    val SIT = Clip.of(
        Anim.SIT, true,
        0 to 1800, 1 to 140, 0 to 1300, 2 to 1100, 0 to 1500, 1 to 140, 0 to 800,
        3 to 380, 1 to 260, 3 to 380, 1 to 260, 3 to 420, 1 to 500, 0 to 1200,
    )
    val PET_EYES_CLOSED = Clip.of(Anim.SIT, true, 1 to 1000)
    val PET_LOOK_UP = Clip.of(Anim.SIT, true, 2 to 1000)
    val WATCH_UP = Clip.of(Anim.SIT, true, 2 to 1400, 0 to 450, 2 to 1100, 1 to 140)
    val SLEEP = Clip.of(Anim.SLEEP, true, 0 to 650, 1 to 600, 2 to 650, 3 to 900, 2 to 600, 1 to 600)
    val PLAY = Clip.of(Anim.PLAY, true, 0 to 170, 1 to 150, 2 to 150, 3 to 200, 2 to 150, 1 to 150)
    val STRETCH = Clip.of(Anim.STRETCH, false, 0 to 300, 1 to 650, 2 to 1200, 1 to 350, 3 to 450)
    val CROUCH = Clip.of(Anim.JUMP, false, 0 to 180)
    val CROUCH_HOLD = Clip.of(Anim.JUMP, true, 0 to 600)
    val RISING = Clip.of(Anim.JUMP, true, 1 to 1000)
    val FALLING = Clip.of(Anim.JUMP, true, 2 to 1000)
    val LANDING = Clip.of(Anim.JUMP, false, 3 to 240)
    val HELD = Clip.of(Anim.JUMP, true, 1 to 1000)

    // Hoja 1 (lateral extra opcional)
    val STALK = Clip.of(Anim.STALK, true, 0 to 210, 1 to 190, 2 to 190, 3 to 220)
    val STALK_CROUCH = Clip.of(Anim.STALK, false, 0 to 140, 3 to 200)
    val POUNCE_AIR = Clip.of(Anim.POUNCE, true, 1 to 200, 2 to 200)
    val POUNCE_STRIKE = Clip.of(Anim.POUNCE, false, 0 to 110, 1 to 150, 2 to 150, 3 to 160)
    val PURR = Clip.of(Anim.PURR, true, 0 to 460, 1 to 520, 2 to 520, 3 to 460)
    val YAWN = Clip.of(Anim.YAWN, false, 0 to 260, 1 to 720, 2 to 420, 3 to 360)
    val SCARED = Clip.of(Anim.SCARED, false, 0 to 150, 1 to 190, 2 to 340, 3 to 380, 2 to 230, 1 to 190)
    val MEOW = Clip.of(Anim.MEOW, false, 0 to 190, 1 to 320, 2 to 360, 3 to 240)

    // Hoja 2 (vista cenital opcional: cabeza hacia arriba)
    val TOP_WALK = Clip.of(Anim.TOP_WALK, true, 0 to 150, 1 to 150, 2 to 150, 3 to 150)
    val TOP_RUN = Clip.of(Anim.TOP_RUN, true, 0 to 95, 1 to 95, 2 to 95, 3 to 95)
    val TOP_IDLE = Clip.of(
        Anim.TOP_IDLE, true,
        0 to 900, 1 to 380, 2 to 420, 3 to 380, 2 to 420, 1 to 380,
    )
    val TOP_SIT = Clip.of(
        Anim.TOP_SIT, true,
        0 to 1400, 1 to 550, 2 to 650, 3 to 550, 1 to 450,
    )
    val TOP_SLEEP = Clip.of(Anim.TOP_SLEEP, true, 0 to 650, 1 to 600, 2 to 650, 3 to 900, 2 to 600, 1 to 600)
    val TOP_CROUCH = Clip.of(Anim.TOP_POUNCE, false, 0 to 180)
    val TOP_STALK = Clip.of(Anim.TOP_POUNCE, true, 0 to 600)
    val TOP_POUNCE_AIR = Clip.of(Anim.TOP_POUNCE, true, 1 to 180, 2 to 180)
    val TOP_LANDING = Clip.of(Anim.TOP_POUNCE, false, 3 to 240)
    val TOP_PLAY = Clip.of(Anim.TOP_PLAY, true, 0 to 160, 1 to 150, 2 to 160, 3 to 170)
    val TOP_STRETCH = Clip.of(Anim.TOP_STRETCH, false, 0 to 300, 1 to 600, 2 to 950, 3 to 420)
}
