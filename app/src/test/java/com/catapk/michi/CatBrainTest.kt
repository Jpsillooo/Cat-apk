package com.catapk.michi

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

/**
 * Tests unitarios de la máquina de estados ([CatBrain]), interacción con juguetes,
 * movimiento en 2D/inferior y vigilante anti-bloqueo (sin necesidad de dispositivo Android).
 */
class CatBrainTest {

    private fun createBrain(
        mode: MotionMode = MotionMode.FULL_SCREEN,
        hasExtra: Boolean = true,
        hasTop: Boolean = true,
        seed: Long = 42L,
        onToyInteract: ((Float, Float, Boolean, Boolean) -> Unit)? = null,
        onWatchdog: ((CatState, Long) -> Unit)? = null,
    ): CatBrain {
        val brain = CatBrain(
            hasExtraSheet = hasExtra,
            hasTopSheet = hasTop,
            rng = Random(seed),
            isNightProvider = { false },
            onToyInteract = onToyInteract,
            onWatchdogReset = onWatchdog,
        )
        brain.configure(
            bounds = WorldBounds(0f, 80f, 1080f, 1840f),
            density = 3f,
            sizeFactor = 1f,
            speedFactor = 1f,
            mode = mode,
            catHalfWidthPx = 95f,
            catHalfHeightPx = 85f,
            standingHeightPx = 170f,
        )
        return brain
    }

    @Test
    fun todosLosJuguetesCambianDeEstadoYNoBloqueanEnModoPantallaCompleta() {
        for (type in ToyType.values()) {
            var watchdogCalls = 0
            var hits = 0
            val brain = createBrain(
                mode = MotionMode.FULL_SCREEN,
                onToyInteract = { _, _, _, _ -> hits++ },
                onWatchdog = { _, _ -> watchdogCalls++ },
            )
            var now = 1_000L
            brain.start(now)
            brain.onToySpawned(userSummoned = true, now = now)

            val seenStates = mutableSetOf(brain.state)
            var stateChanges = 0
            var prevState = brain.state

            // Simulamos 20 segundos a pasos de 40 ms con un juguete en movimiento.
            repeat(500) { step ->
                now += 40L
                val angle = step * 0.04
                val toyX = 540f + (cos(angle) * 320.0).toFloat()
                val toyY = 900f + (sin(angle * 0.7) * 420.0).toFloat()
                val toy = ToyTarget(type, toyX, toyY, 80f, 40f, isHeld = false, radius = 40f)
                brain.tick(now, toy)
                if (brain.state != prevState) {
                    stateChanges++
                    prevState = brain.state
                    seenStates.add(brain.state)
                }
            }

            assertEquals("El vigilante no debería dispararse en operación normal con $type", 0, watchdogCalls)
            assertTrue("Con $type el gato debe cambiar de estado repetidas veces (fueron $stateChanges)", stateChanges >= 4)
            assertTrue("Con $type el gato debe pasar por varios estados (vistos: $seenStates)", seenStates.size >= 3)
            assertTrue("Con $type el gato debe llegar a interactuar (golpes: $hits)", hits >= 1)
        }
    }

    @Test
    fun todosLosJuguetesCambianDeEstadoEnModoInferiorDesdeAterrizaje() {
        // Reproduce el escenario exacto que antes bloqueaba a Michi: arranca en AIRBORNE,
        // cae en LANDING con un juguete ya activo y debe continuar persiguiéndolo sin quedarse parado.
        for (type in ToyType.values()) {
            var watchdogCalls = 0
            val brain = createBrain(
                mode = MotionMode.BOTTOM_ONLY,
                onWatchdog = { _, _ -> watchdogCalls++ },
            )
            var now = 1_000L
            brain.start(now)
            assertEquals(CatState.AIRBORNE, brain.state)
            brain.onToySpawned(userSummoned = true, now = now)

            val seenStates = mutableSetOf(brain.state)
            var stateChanges = 0
            var prevState = brain.state
            var leftLanding = false

            repeat(400) { step ->
                now += 40L
                val toyX = if ((step / 80) % 2 == 0) 260f else 820f
                val toyY = 1720f
                val toy = ToyTarget(type, toyX, toyY, 0f, 0f, isHeld = false, radius = 36f)
                brain.tick(now, toy)
                if (brain.state != prevState) {
                    if (prevState == CatState.LANDING) leftLanding = true
                    stateChanges++
                    prevState = brain.state
                    seenStates.add(brain.state)
                }
            }

            assertTrue("Debe salir de LANDING con $type activo", leftLanding)
            assertEquals("No debe dispararse el vigilante en modo inferior con $type", 0, watchdogCalls)
            assertTrue("Debe cambiar de estado varias veces con $type (cambios=$stateChanges)", stateChanges >= 4)
            assertTrue("Debe visitar varios estados con $type ($seenStates)", seenStates.size >= 3)
        }
    }

    @Test
    fun perseguirJugueteEnMovimientoNoReiniciaClipStart() {
        val brain = createBrain(mode = MotionMode.FULL_SCREEN)
        var now = 1_000L
        brain.start(now)
        // Dejamos terminar el LANDING inicial.
        repeat(15) {
            now += 30L
            brain.tick(now, null)
        }

        // Colocamos un láser lejos a la derecha y lo vamos moviendo lentamente.
        var laserX = 950f
        val laserY = 900f
        brain.onToySpawned(userSummoned = true, now = now)
        // Avanzamos hasta que entre en RUN.
        var enteredRunAt = -1L
        repeat(40) {
            now += 40L
            brain.tick(now, ToyTarget(ToyType.LASER, laserX, laserY, 100f, 0f, false, 30f))
            if (brain.state == CatState.RUN && enteredRunAt < 0L) {
                enteredRunAt = brain.clipStart
            }
        }
        assertTrue("El gato debería entrar en RUN persiguiendo el láser", enteredRunAt >= 0L)

        // Movemos el láser durante ~600 ms: targetX debe actualizarse pero clipStart NO debe reiniciarse.
        val initialClipStart = brain.clipStart
        repeat(15) {
            now += 40L
            laserX = (laserX + 8f).coerceAtMost(1020f)
            if (brain.state == CatState.RUN) {
                brain.tick(now, ToyTarget(ToyType.LASER, laserX, laserY, 120f, 0f, false, 30f))
                if (brain.state == CatState.RUN) {
                    assertEquals(
                        "Actualizar el destino del juguete no debe reiniciar clipStart",
                        initialClipStart,
                        brain.clipStart,
                    )
                }
            }
        }
    }

    @Test
    fun juguetePegadoAlBordeNoProvocaRecursionNiBloqueo() {
        for (mode in MotionMode.values()) {
            val brain = createBrain(mode = mode)
            var now = 1_000L
            brain.start(now)
            // Ponemos al gato ya pegado al borde izquierdo y un juguete justo fuera de su margen.
            brain.startDrag(now, 0f, 1750f)
            brain.releaseDrag(0f, 0f, now)

            val edgeToy = ToyTarget(ToyType.LASER, 5f, 1750f, 0f, 0f, false, 24f)
            var transitions = 0
            var prev = brain.state
            repeat(250) {
                now += 40L
                brain.tick(now, edgeToy)
                if (brain.state != prev) {
                    transitions++
                    prev = brain.state
                }
            }
            assertTrue("No debe atascarse ni fallar con juguete en el borde ($mode)", transitions >= 3)
        }
    }

    @Test
    fun gestosRespondenSiempreInclusoConJugueteActivo() {
        val brain = createBrain(mode = MotionMode.FULL_SCREEN)
        var now = 1_000L
        brain.start(now)
        val toy = ToyTarget(ToyType.LASER, 850f, 600f, 0f, 0f, false, 30f)

        // Incluso en LANDING, un toque simple debe responder inmediatamente.
        assertEquals(CatState.LANDING, brain.state)
        now += 50L
        brain.onSingleTap(rapidBurstCount = 1, now = now)
        assertTrue(
            "El toque simple debe funcionar con juguete activo y en LANDING",
            brain.state == CatState.PLAY || brain.state == CatState.STRETCH,
        )

        // Dos toques seguidos -> MEOW (con hoja extra).
        now += 100L
        brain.onSingleTap(rapidBurstCount = 2, now = now)
        assertEquals(CatState.MEOW, brain.state)

        // Caricia -> PETTED incluso con juguete activo.
        now += 100L
        brain.startPetting(onHead = false, now = now)
        assertEquals(CatState.PETTED, brain.state)
        now += 200L
        brain.tick(now, toy)
        assertEquals("El juguete no debe interrumpir una caricia", CatState.PETTED, brain.state)

        // Arrastrar -> DRAGGED y soltar suave -> LANDING en el sitio.
        now += 100L
        brain.startDrag(now, 400f, 500f)
        assertEquals(CatState.DRAGGED, brain.state)
        now += 100L
        brain.releaseDrag(0f, 0f, now)
        assertEquals(CatState.LANDING, brain.state)
    }

    @Test
    fun soltarYLanzarEnModo2DSinCaidaYConDeslizamiento() {
        val brain = createBrain(mode = MotionMode.FULL_SCREEN)
        var now = 1_000L
        brain.start(now)

        // Soltar suave en mitad de la pantalla: aterriza en el sitio sin caer hacia abajo.
        brain.startDrag(now, 500f, 600f)
        val dropY = brain.y
        now += 50L
        brain.releaseDrag(0f, 0f, now)
        assertEquals(CatState.LANDING, brain.state)
        repeat(6) {
            now += 30L
            brain.tick(now, null)
        }
        assertTrue("Al soltar en 2D no debe caer hacia abajo", abs(brain.y - dropY) < 2f)

        // Lanzamiento fuerte en diagonal: entra en SLIDE y frena con rozamiento hasta aterrizar/asustarse.
        now += 100L
        brain.startDrag(now, 500f, 600f)
        now += 50L
        brain.releaseDrag(1800f, -900f, now)
        assertEquals(CatState.SLIDE, brain.state)
        var stopped = false
        repeat(120) {
            now += 30L
            brain.tick(now, null)
            if (brain.state == CatState.LANDING || brain.state == CatState.SCARED) {
                stopped = true
            }
        }
        assertTrue("El deslizamiento debe frenar y terminar en aterrizaje o susto", stopped)
    }

    @Test
    fun vigilanteDesbloqueaEstadoAtascadoTras8SegundosPeroRespetaDormirYSentado() {
        var resetCount = 0
        var lastStuck: CatState? = null
        val brain = createBrain(
            onWatchdog = { stuck, _ ->
                resetCount++
                lastStuck = stuck
            },
        )
        var now = 1_000L
        brain.start(now)

        // 1. Estado atascado artificial (POUNCE_STRIKE con clip estático infinito): tras > 8 s debe resetear a IDLE.
        brain.forceStateForTest(CatState.POUNCE_STRIKE, Clips.HELD, Long.MAX_VALUE, now)
        repeat(90) {
            now += 100L
            brain.tick(now, null)
        }
        assertEquals("El vigilante debe dispararse una vez tras > 8 s atascado", 1, resetCount)
        assertEquals(CatState.POUNCE_STRIKE, lastStuck)
        assertEquals(CatState.IDLE, brain.state)

        // 2. Estado SLEEP con fotograma fijo durante 10 s: NO debe disparar el vigilante.
        brain.forceStateForTest(CatState.SLEEP, Clips.HELD, now + 60_000L, now)
        repeat(100) {
            now += 100L
            brain.tick(now, null)
        }
        assertEquals("El vigilante NO debe interrumpir SLEEP", 1, resetCount)
        assertEquals(CatState.SLEEP, brain.state)

        // 3. Estado SIT quieto durante 10 s: NO debe disparar el vigilante.
        brain.forceStateForTest(CatState.SIT, Clips.PET_EYES_CLOSED, now + 20_000L, now)
        repeat(100) {
            now += 100L
            brain.tick(now, null)
        }
        assertEquals("El vigilante NO debe interrumpir SIT", 1, resetCount)
    }

    @Test
    fun rotacionMantienePosicionRelativaYRespetaLimites() {
        val brain = createBrain(mode = MotionMode.FULL_SCREEN)
        val now = 1_000L
        brain.start(now)
        brain.startDrag(now, 810f, 1400f) // ~75 % X, ~75 % Y
        brain.releaseDrag(0f, 0f, now)

        // Rotamos a horizontal (1920 x 1080)
        val landscape = WorldBounds(0f, 60f, 1920f, 1020f)
        brain.onBoundsUpdated(landscape, now + 100L)

        assertTrue("Debe conservar posición relativa a la derecha", brain.x > landscape.centerX)
        assertTrue("Debe quedar estrictamente dentro del nuevo ancho", brain.x in (landscape.left + 50f)..(landscape.right - 50f))
        assertTrue("Debe quedar estrictamente dentro del nuevo alto", brain.y in (landscape.top + 50f)..(landscape.bottom - 50f))

        // Aparece el teclado reduciendo la zona visible por abajo
        val withKeyboard = WorldBounds(0f, 60f, 1920f, 540f)
        brain.onBoundsUpdated(withKeyboard, now + 200L)
        assertTrue("Debe quedar por encima del teclado", brain.y <= withKeyboard.bottom - brain.catHalfHeightPx + 1f)
    }

    @Test
    fun sinHojaCenitalNiHojaExtraFuncionaSinErrores() {
        val brain = createBrain(mode = MotionMode.FULL_SCREEN, hasExtra = false, hasTop = false)
        var now = 1_000L
        brain.start(now)
        val toy = ToyTarget(ToyType.YARN, 540f, 220f, 0f, 0f, false, 35f)
        repeat(200) {
            now += 40L
            brain.tick(now, toy)
            assertEquals(
                "Sin hoja cenital siempre debe quedarse en vista lateral",
                ViewPerspective.SIDE,
                brain.orientation.perspective,
            )
            assertEquals(
                "Sin hoja cenital no debe rotar el sprite lateral",
                0f,
                brain.orientation.transformFor(brain.clip.anim).rotationDeg,
                0.01f,
            )
        }
        assertFalse(brain.clip.anim.sheet == 2)
    }
}
