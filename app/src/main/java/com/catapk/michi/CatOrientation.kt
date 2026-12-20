package com.catapk.michi

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/** Transformación visual aplicada al fotograma actual del gato. */
data class SpriteTransform(
    val flipX: Boolean,
    val flipY: Boolean,
    val rotationDeg: Float,
)

/**
 * Decide la perspectiva (lateral o cenital) y la orientación del sprite según el vector de
 * movimiento, con histéresis alrededor de 35° respecto a la horizontal para evitar parpadeos.
 *
 * - Movimiento horizontal (<= ~35°): vista lateral, volteada en X si va hacia la izquierda.
 * - Movimiento vertical o diagonal marcado (> ~35°) cuando existe la hoja cenital: vista cenital
 *   con la cabeza apuntando hacia arriba; al bajar recto se voltea verticalmente (`flipY = true`),
 *   y en diagonales se gira exactamente al ángulo de desplazamiento.
 * - Si no existe la hoja cenital, siempre usa la vista lateral sin rotar.
 * - Al detenerse mantiene la última orientación elegida.
 */
class CatOrientation {
    var perspective: ViewPerspective = ViewPerspective.SIDE
        private set
    var facingRight: Boolean = true
        private set
    var topFlipY: Boolean = false
        private set
    var topRotationDeg: Float = 0f
        private set

    fun setFacingRight(right: Boolean) {
        facingRight = right
    }

    /** Fuerza vista lateral (p. ej. modo inferior, caricias, bostezo, maullido o en brazos). */
    fun forceSide(right: Boolean? = null) {
        perspective = ViewPerspective.SIDE
        topFlipY = false
        topRotationDeg = 0f
        if (right != null) facingRight = right
    }

    /**
     * Actualiza la perspectiva y la rotación a partir del desplazamiento ([dx], [dy]).
     * Si el vector es prácticamente nulo, conserva la orientación actual.
     */
    fun updateFromMovement(dx: Float, dy: Float, mode: MotionMode, hasTopSheet: Boolean) {
        val dist = hypot(dx, dy)
        if (dist < MIN_VECTOR) return

        if (abs(dx) > 0.5f) {
            facingRight = dx > 0f
        }

        if (mode == MotionMode.BOTTOM_ONLY || !hasTopSheet) {
            perspective = ViewPerspective.SIDE
            topFlipY = false
            topRotationDeg = 0f
            return
        }

        // Ángulo respecto a la horizontal en [0°, 90°].
        val angleFromHorizDeg = (atan2(abs(dy).toDouble(), abs(dx).toDouble()) * 180.0 / PI).toFloat()

        // Histéresis centrada en ~35°: entra a cenital a partir de 39°, sale por debajo de 31°.
        perspective = when (perspective) {
            ViewPerspective.SIDE -> if (angleFromHorizDeg >= ENTER_TOP_DEG) ViewPerspective.TOP else ViewPerspective.SIDE
            ViewPerspective.TOP -> if (angleFromHorizDeg <= EXIT_TOP_DEG) ViewPerspective.SIDE else ViewPerspective.TOP
        }

        if (perspective == ViewPerspective.TOP) {
            // La hoja cenital tiene la cabeza hacia ARRIBA (0, -1).
            // Ángulo horario desde arriba en (-180°, +180°].
            val headingDeg = (atan2(dx.toDouble(), (-dy).toDouble()) * 180.0 / PI).toFloat()
            when {
                abs(headingDeg) >= STRAIGHT_DOWN_MIN_DEG -> {
                    topFlipY = true
                    topRotationDeg = 0f
                }
                abs(headingDeg) <= STRAIGHT_UP_MAX_DEG -> {
                    topFlipY = false
                    topRotationDeg = 0f
                }
                else -> {
                    topFlipY = false
                    topRotationDeg = headingDeg
                }
            }
        } else {
            topFlipY = false
            topRotationDeg = 0f
        }
    }

    /** Calcula el volteo y giro concretos para el sprite [anim] que se va a dibujar. */
    fun transformFor(anim: Anim): SpriteTransform {
        return if (anim.sheet == 2) {
            SpriteTransform(flipX = false, flipY = topFlipY, rotationDeg = topRotationDeg)
        } else {
            SpriteTransform(flipX = !facingRight, flipY = false, rotationDeg = 0f)
        }
    }

    /** Comprueba si el punto ([localX], [localY]) cae en el tercio delantero (cabeza) de la caja. */
    fun isOverHead(localX: Float, localY: Float, width: Float, height: Float, anim: Anim): Boolean {
        if (width <= 0f || height <= 0f) return false
        if (anim.sheet != 2) {
            return if (facingRight) localX >= width * (2f / 3f) else localX <= width * (1f / 3f)
        }
        val cx = width / 2f
        val cy = height / 2f
        val relX = localX - cx
        val relY = localY - cy
        val fwdX: Float
        val fwdY: Float
        if (topFlipY) {
            fwdX = 0f
            fwdY = 1f
        } else {
            val rad = topRotationDeg * PI / 180.0
            fwdX = sin(rad).toFloat()
            fwdY = -cos(rad).toFloat()
        }
        val proj = relX * fwdX + relY * fwdY
        val halfSpan = abs(fwdX) * cx + abs(fwdY) * cy
        return proj >= halfSpan * (1f / 3f)
    }

    companion object {
        private const val MIN_VECTOR = 0.5f
        /** Entra en vista cenital al superar 39° sobre la horizontal (histéresis alrededor de 35°). */
        const val ENTER_TOP_DEG = 39f
        /** Vuelve a vista lateral al bajar de 31° sobre la horizontal. */
        const val EXIT_TOP_DEG = 31f
        /** Margen angular para usar volteo vertical limpio al bajar recto. */
        const val STRAIGHT_DOWN_MIN_DEG = 168f
        /** Margen angular para no rotar al subir recto. */
        const val STRAIGHT_UP_MAX_DEG = 12f

        /** Caja envolvente exacta (anchura, altura) de un rectángulo girado [rotationDeg] grados. */
        fun rotatedBoxSize(width: Float, height: Float, rotationDeg: Float): Pair<Float, Float> {
            if (rotationDeg == 0f) return width to height
            val rad = abs(rotationDeg).toDouble() * PI / 180.0
            val c = abs(cos(rad)).toFloat()
            val s = abs(sin(rad)).toFloat()
            return (width * c + height * s) to (width * s + height * c)
        }
    }
}
