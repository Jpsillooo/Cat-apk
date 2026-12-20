package com.catapk.michi

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.sqrt

/**
 * Tests unitarios de [CatOrientation]: selección lateral/cenital con histéresis (~35°),
 * volteo vertical al bajar, giro en diagonales, conservación en parado y caja girada.
 */
class CatOrientationTest {

    @Test
    fun movimientoHorizontalUsaVistaLateralYVolteaIzquierda() {
        val ori = CatOrientation()
        // Hacia la derecha con ligera inclinación (20° < 35°)
        ori.updateFromMovement(dx = 100f, dy = 36f, mode = MotionMode.FULL_SCREEN, hasTopSheet = true)
        assertEquals(ViewPerspective.SIDE, ori.perspective)
        val rightTf = ori.transformFor(Anim.WALK)
        assertFalse(rightTf.flipX)
        assertFalse(rightTf.flipY)
        assertEquals(0f, rightTf.rotationDeg, 0.01f)

        // Hacia la izquierda
        ori.updateFromMovement(dx = -100f, dy = -20f, mode = MotionMode.FULL_SCREEN, hasTopSheet = true)
        assertEquals(ViewPerspective.SIDE, ori.perspective)
        val leftTf = ori.transformFor(Anim.WALK)
        assertTrue(leftTf.flipX)
        assertFalse(leftTf.flipY)
        assertEquals(0f, leftTf.rotationDeg, 0.01f)
    }

    @Test
    fun movimientoVerticalYDiagonalUsaVistaCenitalConVolteoYGiro() {
        val ori = CatOrientation()

        // Subiendo recto (cabeza arriba: sin volteo ni giro)
        ori.updateFromMovement(dx = 0f, dy = -100f, mode = MotionMode.FULL_SCREEN, hasTopSheet = true)
        assertEquals(ViewPerspective.TOP, ori.perspective)
        val upTf = ori.transformFor(Anim.TOP_WALK)
        assertFalse(upTf.flipX)
        assertFalse(upTf.flipY)
        assertEquals(0f, upTf.rotationDeg, 0.01f)

        // Bajando recto: volteo vertical limpio
        ori.updateFromMovement(dx = 0f, dy = 100f, mode = MotionMode.FULL_SCREEN, hasTopSheet = true)
        assertEquals(ViewPerspective.TOP, ori.perspective)
        val downTf = ori.transformFor(Anim.TOP_WALK)
        assertFalse(downTf.flipX)
        assertTrue(downTf.flipY)
        assertEquals(0f, downTf.rotationDeg, 0.01f)

        // Diagonal arriba-derecha (45°)
        ori.updateFromMovement(dx = 100f, dy = -100f, mode = MotionMode.FULL_SCREEN, hasTopSheet = true)
        assertEquals(ViewPerspective.TOP, ori.perspective)
        val diagUpRight = ori.transformFor(Anim.TOP_WALK)
        assertFalse(diagUpRight.flipY)
        assertEquals(45f, diagUpRight.rotationDeg, 0.5f)

        // Diagonal abajo-izquierda (-135°)
        ori.updateFromMovement(dx = -100f, dy = 100f, mode = MotionMode.FULL_SCREEN, hasTopSheet = true)
        assertEquals(ViewPerspective.TOP, ori.perspective)
        val diagDownLeft = ori.transformFor(Anim.TOP_WALK)
        assertFalse(diagDownLeft.flipY)
        assertEquals(-135f, diagDownLeft.rotationDeg, 0.5f)
    }

    @Test
    fun histeresisEvitaParpadeoAlrededorDe35Grados() {
        val ori = CatOrientation()
        assertEquals(ViewPerspective.SIDE, ori.perspective)

        // A 35° desde lateral todavía NO cambia a cenital (umbral entrada = 39°)
        ori.updateFromMovement(dx = 100f, dy = -70f, mode = MotionMode.FULL_SCREEN, hasTopSheet = true) // ~35°
        assertEquals(ViewPerspective.SIDE, ori.perspective)

        // A 45° sí entra en cenital
        ori.updateFromMovement(dx = 100f, dy = -100f, mode = MotionMode.FULL_SCREEN, hasTopSheet = true) // 45°
        assertEquals(ViewPerspective.TOP, ori.perspective)

        // Al volver a 35° desde cenital permanece en cenital (umbral salida = 31°)
        ori.updateFromMovement(dx = 100f, dy = -70f, mode = MotionMode.FULL_SCREEN, hasTopSheet = true) // ~35°
        assertEquals(ViewPerspective.TOP, ori.perspective)

        // Al bajar a ~24° vuelve a vista lateral
        ori.updateFromMovement(dx = 100f, dy = -45f, mode = MotionMode.FULL_SCREEN, hasTopSheet = true) // ~24.2°
        assertEquals(ViewPerspective.SIDE, ori.perspective)
    }

    @Test
    fun mantieneOrientacionCuandoSeDetiene() {
        val ori = CatOrientation()
        ori.updateFromMovement(dx = 80f, dy = -120f, mode = MotionMode.FULL_SCREEN, hasTopSheet = true)
        assertEquals(ViewPerspective.TOP, ori.perspective)
        val savedRot = ori.topRotationDeg

        // Vector nulo: mantiene perspectiva y ángulo
        ori.updateFromMovement(dx = 0f, dy = 0f, mode = MotionMode.FULL_SCREEN, hasTopSheet = true)
        assertEquals(ViewPerspective.TOP, ori.perspective)
        assertEquals(savedRot, ori.topRotationDeg, 0.01f)
    }

    @Test
    fun sinHojaCenitalOEnModoInferiorNuncaRotaNiEntraEnCenital() {
        val ori = CatOrientation()
        ori.updateFromMovement(dx = 0f, dy = -150f, mode = MotionMode.FULL_SCREEN, hasTopSheet = false)
        assertEquals(ViewPerspective.SIDE, ori.perspective)
        assertEquals(0f, ori.transformFor(Anim.WALK).rotationDeg, 0.01f)

        ori.updateFromMovement(dx = 0f, dy = -150f, mode = MotionMode.BOTTOM_ONLY, hasTopSheet = true)
        assertEquals(ViewPerspective.SIDE, ori.perspective)
        assertEquals(0f, ori.transformFor(Anim.WALK).rotationDeg, 0.01f)
    }

    @Test
    fun cajaGiradaCalculaEnvolventeExacta() {
        val (w0, h0) = CatOrientation.rotatedBoxSize(100f, 200f, 0f)
        assertEquals(100f, w0, 0.01f)
        assertEquals(200f, h0, 0.01f)

        val (w90, h90) = CatOrientation.rotatedBoxSize(100f, 200f, 90f)
        assertEquals(200f, w90, 0.01f)
        assertEquals(100f, h90, 0.01f)

        val (w45, h45) = CatOrientation.rotatedBoxSize(100f, 200f, 45f)
        val expected45 = (100f + 200f) / sqrt(2f)
        assertEquals(expected45, w45, 0.05f)
        assertEquals(expected45, h45, 0.05f)
    }
}
