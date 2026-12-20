package com.catapk.michi

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/** Estados posibles de la máquina de estados de Michi. */
enum class CatState {
    IDLE, WALK, RUN, SIT, SLEEP, PLAY, STRETCH,
    CROUCH, AIRBORNE, SLIDE, LANDING, DRAGGED, PETTED,
    STALK, POUNCE_STRIKE, YAWN, SCARED, MEOW,
}

/**
 * Lógica pura de Kotlin (sin dependencias de Android) de Michi:
 * máquina de estados, movimiento libre en 2D o solo por el borde inferior,
 * persecución de juguetes, gestos y vigilante anti-bloqueo.
 *
 * Coordenadas en píxeles de pantalla:
 * - [x], [y] representan el centro visual del gato sobre el plano 2D (en modo
 *   [MotionMode.BOTTOM_ONLY], cuando está en el suelo su base descansa en `bounds.bottom`).
 * - [hopZ] es la altura de salto por encima del plano 2D (solo positiva en un salto en 2D).
 */
class CatBrain(
    private val hasExtraSheet: Boolean,
    private val hasTopSheet: Boolean,
    private val rng: Random = Random.Default,
    private val isNightProvider: () -> Boolean = { false },
    private val onToyInteract: ((catX: Float, catY: Float, facingRight: Boolean, isAirborne: Boolean) -> Unit)? = null,
    private val onWatchdogReset: ((stuckState: CatState, now: Long) -> Unit)? = null,
) {
    private enum class Plan { NONE, SLEEP, JUMP, POUNCE_TOY, YAWN_THEN_SLEEP }

    val orientation = CatOrientation()

    var mode: MotionMode = MotionMode.FULL_SCREEN
        private set
    var bounds: WorldBounds = WorldBounds(0f, 0f, 1080f, 1920f)
        private set
    var density: Float = 3f
        private set
    var sizeFactor: Float = 1f
        private set
    var speedFactor: Float = 1f
        private set
    var catHalfWidthPx: Float = 90f
        private set
    var catHalfHeightPx: Float = 80f
        private set
    var standingHeightPx: Float = 160f
        private set

    var x: Float = 540f
        private set
    var y: Float = 960f
        private set
    var vx: Float = 0f
        private set
    var vy: Float = 0f
    /** Altura visual de un salto corto sobre el suelo 2D (en píxeles >= 0). */
    var hopZ: Float = 0f
        private set
    private var hopVz: Float = 0f

    var state: CatState = CatState.IDLE
        private set
    var clip: Clip = Clips.IDLE
        private set
    var clipStart: Long = 0L
        private set
    var stateStart: Long = 0L
        private set
    var stateEnd: Long = Long.MAX_VALUE
        private set

    /** 1 = descansado, 0 = agotado. Baja con la actividad y se recupera durmiendo. */
    var energy: Float = 0.85f
        private set

    var targetX: Float = 540f
        private set
    var targetY: Float = 960f
        private set

    private var plan: Plan = Plan.NONE
    private var jumpForward: Boolean = true
    private var airPouncing: Boolean = false
    private var hardThrow: Boolean = false
    private var watchingToyUp: Boolean = false
    private var pettingHead: Boolean = false
    private var toyPounceX: Float = 0f
    private var toyPounceY: Float = 0f
    private var lastToyHitTime: Long = 0L
    private var lastToyCheckTime: Long = 0L
    private var lastStalkTime: Long = 0L
    private var lastTickTime: Long = 0L

    // Vigilante anti-bloqueo (8 s en mismo estado y mismo fotograma no esperado)
    private var watchdogState: CatState = CatState.IDLE
    private var watchdogAnim: Anim = Anim.IDLE
    private var watchdogFrame: Int = -1
    private var watchdogSinceMs: Long = 0L

    // ---------------------------------------------------------------------------------
    // Configuración e inicialización
    // ---------------------------------------------------------------------------------

    fun configure(
        bounds: WorldBounds,
        density: Float,
        sizeFactor: Float,
        speedFactor: Float,
        mode: MotionMode,
        catHalfWidthPx: Float,
        catHalfHeightPx: Float,
        standingHeightPx: Float,
    ) {
        this.bounds = bounds
        this.density = density.coerceAtLeast(0.75f)
        this.sizeFactor = sizeFactor.coerceIn(0.4f, 2.5f)
        this.speedFactor = speedFactor.coerceIn(0.4f, 2.5f)
        this.mode = mode
        this.catHalfWidthPx = catHalfWidthPx.coerceAtLeast(16f)
        this.catHalfHeightPx = catHalfHeightPx.coerceAtLeast(16f)
        this.standingHeightPx = standingHeightPx.coerceAtLeast(32f)
        if (mode == MotionMode.BOTTOM_ONLY) {
            orientation.forceSide()
        }
    }

    fun start(now: Long) {
        lastTickTime = now
        watchdogSinceMs = now
        val (loX, hiX) = horizontalLimits()
        x = lerp(loX, hiX, 0.25f + rng.nextFloat() * 0.5f)
        orientation.forceSide(right = rng.nextBoolean())
        vx = 0f
        vy = 0f
        hopZ = 0f
        hopVz = 0f
        plan = Plan.NONE

        if (mode == MotionMode.FULL_SCREEN) {
            val (loY, hiY) = verticalLimits()
            y = lerp(loY, hiY, 0.35f + rng.nextFloat() * 0.35f)
            enter(CatState.LANDING, now)
        } else {
            y = bounds.top + catHalfHeightPx + bounds.height * 0.1f
            enter(CatState.AIRBORNE, now)
        }
    }

    fun setMotionMode(newMode: MotionMode, now: Long) {
        if (mode == newMode) return
        mode = newMode
        if (newMode == MotionMode.BOTTOM_ONLY) {
            orientation.forceSide()
            if (state != CatState.DRAGGED && y < bottomGroundY() - 6f) {
                vx = 0f
                vy = 0f
                hopZ = 0f
                hopVz = 0f
                plan = Plan.NONE
                enter(CatState.AIRBORNE, now)
            } else {
                y = bottomGroundY()
            }
        } else {
            clampPositionToBounds()
        }
    }

    /** Recalcula posición relativa al cambiar de tamaño/rotación o al abrirse el teclado. */
    fun onBoundsUpdated(newBounds: WorldBounds, now: Long) {
        if (newBounds.isEmpty) return
        val old = bounds
        val keyboardRose = old.bottom - newBounds.bottom > 90f * density
        bounds = newBounds

        val fx = if (old.width > 0f) ((x - old.left) / old.width).coerceIn(0f, 1f) else 0.5f
        val fy = if (old.height > 0f) ((y - old.top) / old.height).coerceIn(0f, 1f) else 0.5f

        x = newBounds.left + fx * newBounds.width
        if (mode == MotionMode.BOTTOM_ONLY && isGrounded()) {
            y = bottomGroundY()
        } else {
            y = newBounds.top + fy * newBounds.height
        }
        clampPositionToBounds()

        if (state == CatState.WALK || state == CatState.RUN) {
            targetX = clampX(targetX)
            targetY = if (mode == MotionMode.FULL_SCREEN) clampY(targetY) else bottomGroundY()
        }

        // Si el teclado en pantalla reduce la zona inferior, el gato se aparta hacia arriba.
        if (keyboardRose && state != CatState.DRAGGED && state != CatState.PETTED) {
            if (mode == MotionMode.FULL_SCREEN) {
                val (loY, hiY) = verticalLimits()
                if (y > hiY - 40f * density && hiY > loY + 40f * density) {
                    val destY = (hiY - (70f + rng.nextFloat() * 90f) * density).coerceAtLeast(loY)
                    startMoveTo(clampX(x), destY, run = false, now = now)
                }
            } else if (isGrounded()) {
                y = bottomGroundY()
            }
        }
    }

    fun onResumeFromAway(awayMs: Long, now: Long) {
        lastTickTime = now
        watchdogSinceMs = now
        if (awayMs > 60_000L && state != CatState.DRAGGED) {
            energy = (energy + awayMs / 1000f * SLEEP_RECOVERY_PER_S).coerceAtMost(1f)
            vx = 0f
            vy = 0f
            hopZ = 0f
            hopVz = 0f
            plan = Plan.NONE
            if (mode == MotionMode.BOTTOM_ONLY) y = bottomGroundY()
            enter(CatState.SLEEP, now)
        }
    }

    fun onToySpawned(userSummoned: Boolean, now: Long) {
        lastToyCheckTime = 0L
        if (userSummoned && state == CatState.SLEEP) {
            plan = Plan.NONE
            enter(CatState.IDLE, now, customDurationMs = 200L)
        }
    }

    // ---------------------------------------------------------------------------------
    // Bucle principal y vigilante
    // ---------------------------------------------------------------------------------

    fun tick(now: Long, toy: ToyTarget?) {
        val rawDt = (now - lastTickTime).coerceAtLeast(0L)
        lastTickTime = now
        val dt = min(rawDt, 50L) / 1000f
        updateEnergy(rawDt / 1000f)

        // Si hay juguete activo, reacciona o actualiza destino sin reentrar en el mismo estado.
        if (toy != null) {
            maybeReactToToy(toy, now)
        }

        when (state) {
            CatState.WALK, CatState.RUN -> moveStep(dt, now, toy)
            CatState.AIRBORNE -> airStep(dt, now, toy)
            CatState.SLIDE -> slideStep(dt, now)
            else -> Unit
        }

        // Comprueba finalización del clip o vencimiento de tiempo del estado.
        val elapsed = animElapsed(now)
        when {
            state == CatState.SLEEP && energy >= 1f && now - stateStart > MIN_SLEEP_MS -> wakeUp(now)
            clip.isFinished(elapsed) -> onStateFinished(now, toy)
            now >= stateEnd -> onStateTimeout(now, toy)
        }

        checkWatchdog(now)
    }

    /** Indica si el estado actual requiere refresco continuo (vsync). */
    fun isContinuous(): Boolean =
        state == CatState.WALK ||
            state == CatState.RUN ||
            state == CatState.AIRBORNE ||
            state == CatState.SLIDE ||
            (state == CatState.LANDING && mode == MotionMode.FULL_SCREEN)

    fun isGrounded(): Boolean = state != CatState.AIRBORNE && state != CatState.DRAGGED

    fun isBusyForAutoToy(): Boolean =
        state == CatState.SLEEP || state == CatState.DRAGGED || state == CatState.PETTED

    /** Milisegundos recomendados hasta el siguiente tick en estados estacionarios. */
    fun nextStationaryDelayMs(now: Long, hasToy: Boolean): Long {
        var delay = 4_000L // permite al vigilante comprobar con margen sin gastar batería
        val rate = animRate()
        val elapsed = animElapsed(now)
        clip.timeToNextChange(elapsed)?.let {
            val realMs = (it / rate).toLong().coerceAtLeast(16L)
            delay = min(delay, realMs)
        }
        if (stateEnd != Long.MAX_VALUE) {
            delay = min(delay, (stateEnd - now).coerceAtLeast(16L))
        }
        if (hasToy && state != CatState.PETTED && state != CatState.SLEEP && state != CatState.DRAGGED) {
            delay = min(delay, 180L)
        }
        return delay.coerceAtLeast(16L)
    }

    fun animRate(): Float =
        if (state == CatState.WALK || state == CatState.RUN) speedFactor else 1f

    fun animElapsed(now: Long): Long =
        (((now - clipStart).coerceAtLeast(0L)) * animRate()).toLong()

    fun currentFrame(now: Long): Int = clip.frameAt(animElapsed(now))

    /** Ligero rebote de escala al aterrizar o elevarse en un salto en modo 2D. */
    fun visualScaleMultiplier(now: Long): Float {
        if (mode != MotionMode.FULL_SCREEN) return 1f
        return when (state) {
            CatState.LANDING -> {
                val t = ((now - stateStart).toFloat() / clip.totalDurationMs.toFloat()).coerceIn(0f, 1f)
                1f + (sin(t * PI * 2.0) * 0.10 * (1.0 - t)).toFloat()
            }
            CatState.AIRBORNE -> {
                val lift = (hopZ / (standingHeightPx * 0.9f).coerceAtLeast(1f)).coerceIn(0f, 1f)
                1f + lift * 0.14f
            }
            else -> 1f
        }
    }

    /** Desplazamiento vertical visual (negativo hacia arriba) para saltos en modo 2D. */
    fun visualOffsetY(): Float = if (mode == MotionMode.FULL_SCREEN) -hopZ else 0f

    private fun checkWatchdog(now: Long) {
        val frame = currentFrame(now)
        if (state != watchdogState || clip.anim != watchdogAnim || frame != watchdogFrame) {
            watchdogState = state
            watchdogAnim = clip.anim
            watchdogFrame = frame
            watchdogSinceMs = now
            return
        }
        val expectedStatic = state == CatState.SLEEP ||
            state == CatState.SIT ||
            state == CatState.PETTED ||
            state == CatState.DRAGGED
        if (!expectedStatic && now - watchdogSinceMs > WATCHDOG_TIMEOUT_MS) {
            val stuck = state
            plan = Plan.NONE
            vx = 0f
            vy = 0f
            hopZ = 0f
            hopVz = 0f
            airPouncing = false
            hardThrow = false
            enter(CatState.IDLE, now)
            watchdogState = state
            watchdogAnim = clip.anim
            watchdogFrame = currentFrame(now)
            watchdogSinceMs = now
            onWatchdogReset?.invoke(stuck, now)
        }
    }

    // ---------------------------------------------------------------------------------
    // Transiciones de estado (regla: nunca reentrar innecesariamente en el mismo estado)
    // ---------------------------------------------------------------------------------

    private fun enter(newState: CatState, now: Long, customDurationMs: Long? = null) {
        state = newState
        stateStart = now
        clipStart = now
        stateEnd = Long.MAX_VALUE
        watchingToyUp = false

        // Estados expresivos de cara siempre muestran la vista lateral para mayor claridad.
        if (newState == CatState.PETTED ||
            newState == CatState.YAWN ||
            newState == CatState.SCARED ||
            newState == CatState.MEOW ||
            newState == CatState.DRAGGED
        ) {
            orientation.forceSide()
        }

        val useTop = mode == MotionMode.FULL_SCREEN &&
            hasTopSheet &&
            orientation.perspective == ViewPerspective.TOP

        clip = when (newState) {
            CatState.IDLE -> {
                stateEnd = now + (customDurationMs ?: rnd(2_200, 5_800))
                if (useTop) Clips.TOP_IDLE else Clips.IDLE
            }
            CatState.WALK -> {
                stateEnd = now + MAX_MOVE_DURATION_MS
                if (useTop) Clips.TOP_WALK else Clips.WALK
            }
            CatState.RUN -> {
                stateEnd = now + MAX_MOVE_DURATION_MS
                if (useTop) Clips.TOP_RUN else Clips.RUN
            }
            CatState.SIT -> {
                stateEnd = now + (customDurationMs ?: if (plan == Plan.SLEEP || plan == Plan.YAWN_THEN_SLEEP) {
                    rnd(1_100, 2_100)
                } else {
                    rnd(4_000, 10_000)
                })
                if (useTop) Clips.TOP_SIT else Clips.SIT
            }
            CatState.SLEEP -> {
                stateEnd = now + (customDurationMs ?: (rnd(60_000, 150_000) * if (isNightProvider()) 2 else 1))
                if (useTop) Clips.TOP_SLEEP else Clips.SLEEP
            }
            CatState.PLAY -> {
                stateEnd = now + (customDurationMs ?: rnd(1_800, 3_600))
                if (useTop) Clips.TOP_PLAY else Clips.PLAY
            }
            CatState.STRETCH -> {
                val c = if (useTop) Clips.TOP_STRETCH else Clips.STRETCH
                stateEnd = now + c.totalDurationMs + 100L
                c
            }
            CatState.CROUCH -> {
                val c = when {
                    useTop -> Clips.TOP_CROUCH
                    plan == Plan.POUNCE_TOY && hasExtraSheet -> Clips.STALK_CROUCH
                    else -> Clips.CROUCH
                }
                stateEnd = now + c.totalDurationMs + 100L
                c
            }
            CatState.AIRBORNE -> {
                stateEnd = now + 4_500L // seguridad por si algo raro pasara
                when {
                    useTop -> Clips.TOP_POUNCE_AIR
                    airPouncing && hasExtraSheet -> Clips.POUNCE_AIR
                    vy < 0f || hopVz > 0f -> Clips.RISING
                    else -> Clips.FALLING
                }
            }
            CatState.SLIDE -> {
                stateEnd = now + 4_500L
                if (useTop) Clips.TOP_POUNCE_AIR else Clips.FALLING
            }
            CatState.LANDING -> {
                val c = if (useTop) Clips.TOP_LANDING else Clips.LANDING
                stateEnd = now + c.totalDurationMs + 80L
                c
            }
            CatState.DRAGGED -> Clips.HELD
            CatState.PETTED -> selectPetClip()
            CatState.STALK -> {
                stateEnd = now + (customDurationMs ?: rnd(520, 950))
                when {
                    useTop -> Clips.TOP_STALK
                    hasExtraSheet -> Clips.STALK
                    else -> Clips.CROUCH_HOLD
                }
            }
            CatState.POUNCE_STRIKE -> {
                val c = when {
                    useTop -> Clips.TOP_PLAY
                    hasExtraSheet -> Clips.POUNCE_STRIKE
                    else -> Clips.PLAY
                }
                stateEnd = now + (customDurationMs ?: if (c.loop) 520L else c.totalDurationMs + 80L)
                c
            }
            CatState.YAWN -> {
                val c = if (hasExtraSheet) Clips.YAWN else Clips.SIT
                stateEnd = now + if (c.loop) 400L else c.totalDurationMs + 80L
                c
            }
            CatState.SCARED -> {
                val c = if (hasExtraSheet) Clips.SCARED else Clips.IDLE
                stateEnd = now + if (c.loop) 650L else c.totalDurationMs + 80L
                c
            }
            CatState.MEOW -> {
                val c = if (hasExtraSheet) Clips.MEOW else Clips.PLAY
                stateEnd = now + if (c.loop) 650L else c.totalDurationMs + 80L
                c
            }
        }
    }

    private fun enterWatchUp(now: Long, durationMs: Long) {
        orientation.forceSide()
        enter(CatState.SIT, now, customDurationMs = durationMs)
        clip = Clips.WATCH_UP
        watchingToyUp = true
    }

    private fun selectPetClip(): Clip = when {
        pettingHead -> Clips.PET_LOOK_UP
        hasExtraSheet -> Clips.PURR
        else -> Clips.PET_EYES_CLOSED
    }

    private fun onStateFinished(now: Long, toy: ToyTarget?) {
        when (state) {
            CatState.CROUCH -> {
                if (plan == Plan.POUNCE_TOY) {
                    plan = Plan.NONE
                    launchPounce(toyPounceX, toyPounceY, now)
                } else {
                    launchJump(now)
                }
            }
            CatState.YAWN -> {
                if (plan == Plan.YAWN_THEN_SLEEP) {
                    plan = Plan.NONE
                    enter(CatState.SLEEP, now)
                } else {
                    enter(CatState.STRETCH, now)
                }
            }
            CatState.STALK -> {
                // Cuando termina el acecho (clip corto en cenital o temporizador), continúa la acción.
                chooseNext(now, toy)
            }
            CatState.STRETCH, CatState.LANDING, CatState.SCARED, CatState.MEOW, CatState.POUNCE_STRIKE -> {
                chooseNext(now, toy)
            }
            else -> chooseNext(now, toy)
        }
    }

    private fun onStateTimeout(now: Long, toy: ToyTarget?) {
        when (state) {
            CatState.SLEEP -> wakeUp(now)
            CatState.SIT -> when (plan) {
                Plan.SLEEP -> {
                    if (hasExtraSheet) {
                        plan = Plan.YAWN_THEN_SLEEP
                        enter(CatState.YAWN, now)
                    } else {
                        plan = Plan.NONE
                        enter(CatState.SLEEP, now)
                    }
                }
                Plan.YAWN_THEN_SLEEP -> {
                    plan = Plan.NONE
                    enter(CatState.SLEEP, now)
                }
                else -> chooseNext(now, toy)
            }
            CatState.PETTED -> enter(CatState.SIT, now)
            CatState.CROUCH -> onStateFinished(now, toy)
            CatState.AIRBORNE, CatState.SLIDE -> land(now)
            else -> chooseNext(now, toy)
        }
    }

    /**
     * Elige siempre un nuevo estado válido al finalizar el estado anterior.
     * Garantía: nunca devuelve sin haber entrado en un estado con salida definida.
     */
    private fun chooseNext(now: Long, toy: ToyTarget?) {
        if (toy != null) {
            decideToyTransition(toy, now)
            return
        }

        if (energy < TIRED && state != CatState.SLEEP) {
            goToSleep(now)
            return
        }

        val from = state
        val e = energy
        val tired = 1f - energy
        val meowWeight = if (hasExtraSheet) 6f else 0f

        val options: List<Pair<CatState, Float>> = when (from) {
            CatState.IDLE -> listOf(
                CatState.WALK to 38f, CatState.RUN to 10f * e, CatState.SIT to 20f + 10f * tired,
                CatState.PLAY to 7f * e, CatState.STRETCH to 5f, CatState.CROUCH to 5f * e,
                CatState.MEOW to meowWeight, CatState.IDLE to 8f,
            )
            CatState.WALK, CatState.RUN -> listOf(
                CatState.IDLE to 34f, CatState.SIT to 28f, CatState.WALK to 18f,
                CatState.PLAY to 8f * e, CatState.CROUCH to 7f * e, CatState.MEOW to meowWeight * 0.5f,
            )
            CatState.SIT -> listOf(
                CatState.IDLE to 20f, CatState.WALK to 26f, CatState.SLEEP to 28f * tired,
                CatState.PLAY to 9f * e, CatState.STRETCH to 10f, CatState.MEOW to meowWeight, CatState.SIT to 6f,
            )
            CatState.PLAY -> listOf(CatState.SIT to 38f, CatState.IDLE to 30f, CatState.RUN to 16f * e, CatState.CROUCH to 10f * e)
            CatState.STRETCH -> listOf(CatState.WALK to 50f, CatState.IDLE to 32f, CatState.RUN to 10f * e, CatState.SIT to 8f)
            CatState.LANDING, CatState.SCARED -> listOf(CatState.IDLE to 42f, CatState.WALK to 28f, CatState.SIT to 22f, CatState.STRETCH to 8f)
            CatState.MEOW -> listOf(CatState.IDLE to 36f, CatState.SIT to 30f, CatState.WALK to 26f, CatState.PLAY to 8f * e)
            else -> listOf(CatState.IDLE to 1f)
        }

        when (val next = pick(options)) {
            CatState.WALK -> {
                val (tx, ty) = pickAutonomousTarget(MIN_WALK_DP, MAX_WALK_DP)
                startMoveTo(tx, ty, run = false, now = now)
            }
            CatState.RUN -> {
                plan = if (rng.nextFloat() < 0.25f) Plan.JUMP else Plan.NONE
                val (tx, ty) = pickAutonomousTarget(MIN_RUN_DP, MAX_RUN_DP)
                startMoveTo(tx, ty, run = true, now = now)
            }
            CatState.CROUCH -> startJump(forward = true, now = now)
            CatState.IDLE -> {
                if (from == CatState.IDLE && rng.nextFloat() < 0.45f) {
                    orientation.setFacingRight(!orientation.facingRight)
                }
                enter(CatState.IDLE, now)
            }
            CatState.SLEEP -> {
                if (hasExtraSheet) {
                    plan = Plan.YAWN_THEN_SLEEP
                    enter(CatState.YAWN, now)
                } else {
                    enter(CatState.SLEEP, now)
                }
            }
            else -> enter(next, now)
        }
    }

    /** Cuando se cansa busca un borde o esquina para estorbar lo menos posible al dormir. */
    private fun goToSleep(now: Long) {
        plan = Plan.SLEEP
        val (loX, hiX) = horizontalLimits()
        val wantsEdge = rng.nextFloat() < 0.82f
        val (tx, ty) = if (mode == MotionMode.FULL_SCREEN) {
            val (loY, hiY) = verticalLimits()
            val nearLeft = x - loX < hiX - x
            val nearTop = y - loY < hiY - y
            val edgeX = if (nearLeft) loX else hiX
            val edgeY = if (nearTop) loY else hiY
            if (rng.nextFloat() < 0.65f) {
                // Esquina más cercana
                edgeX to edgeY
            } else if (abs(x - edgeX) < abs(y - edgeY)) {
                edgeX to y.coerceIn(loY, hiY)
            } else {
                x.coerceIn(loX, hiX) to edgeY
            }
        } else {
            val edgeX = if (x - loX < hiX - x) loX else hiX
            edgeX to bottomGroundY()
        }

        if (!wantsEdge || hypot(tx - x, ty - y) < 42f * density) {
            orientation.setFacingRight(x < bounds.centerX)
            enter(CatState.SIT, now)
        } else {
            startMoveTo(tx, ty, run = false, now = now)
        }
    }

    private fun wakeUp(now: Long) {
        plan = Plan.NONE
        if (hasExtraSheet) {
            enter(CatState.YAWN, now)
        } else {
            enter(CatState.STRETCH, now)
        }
    }

    // ---------------------------------------------------------------------------------
    // Interacción con juguetes (sin reentradas, sin bloqueos, sin recursión infinita)
    // ---------------------------------------------------------------------------------

    /**
     * Comprobación durante el tick cuando ya estamos en un estado:
     * solo interrumpe estados ociosos/caminando, y si ya está persiguiendo únicamente
     * actualiza el destino sin reiniciar `clipStart` ni `stateEnd`.
     */
    private fun maybeReactToToy(toy: ToyTarget, now: Long) {
        when (state) {
            CatState.DRAGGED, CatState.PETTED, CatState.AIRBORNE, CatState.SLIDE,
            CatState.LANDING, CatState.CROUCH, CatState.POUNCE_STRIKE, CatState.SCARED,
            CatState.YAWN, CatState.MEOW, CatState.SLEEP, CatState.STALK -> return
            CatState.WALK, CatState.RUN -> {
                if (now - lastToyCheckTime < 140L) return
                lastToyCheckTime = now
                updateChaseTargetInPlace(toy, now)
                return
            }
            CatState.IDLE, CatState.SIT, CatState.PLAY, CatState.STRETCH -> {
                if (now - lastToyCheckTime < 220L) return
                lastToyCheckTime = now
                if (state == CatState.PLAY && now - stateStart < 500L) return
                if (watchingToyUp && now - stateStart < 500L) return
                decideToyTransition(toy, now)
            }
        }
    }

    /**
     * Actualiza el destino de una persecución en curso (`WALK`/`RUN`) SIN llamar a [enter]
     * si seguimos en el mismo estado, evitando reiniciar `clipStart` y congelar la animación.
     */
    private fun updateChaseTargetInPlace(toy: ToyTarget, now: Long) {
        val (clampedTx, clampedTy) = toyChasePoint(toy)
        val distToClamped = distanceTo(clampedTx, clampedTy)
        val stopRange = toyStopRange(toy)

        if (distToClamped <= stopRange) {
            // Ya estamos al alcance: dejamos que decida el golpe/salto ahora.
            decideToyTransition(toy, now)
            return
        }

        // Actualizamos destino y orientación manteniendo clipStart intacto.
        targetX = clampedTx
        targetY = clampedTy
        val prevPerspective = orientation.perspective
        orientation.updateFromMovement(targetX - x, targetY - y, mode, hasTopSheet)
        if (orientation.perspective != prevPerspective) {
            // Solo cambia la hoja lateral <-> cenital si cambió la perspectiva por histéresis.
            val useTop = mode == MotionMode.FULL_SCREEN && hasTopSheet && orientation.perspective == ViewPerspective.TOP
            clip = when (state) {
                CatState.RUN -> if (useTop) Clips.TOP_RUN else Clips.RUN
                else -> if (useTop) Clips.TOP_WALK else Clips.WALK
            }
        }
        // Si caminaba despacio pero el juguete está lejos o rápido, pasa a correr (cambio real de estado).
        if (state == CatState.WALK && (distToClamped > 105f * density || hypot(toy.vx, toy.vy) > 65f * density)) {
            enter(CatState.RUN, now)
        }
    }

    /**
     * Decide una transición concreta ante [toy] cuando el estado anterior ha terminado
     * o cuando interrumpimos un estado ocioso. SIEMPRE deja al gato en un estado vivo
     * con salida garantizada (nunca devuelve dejando un clip acabado).
     */
    private fun decideToyTransition(toy: ToyTarget, now: Long) {
        val fromState = state
        val (clampedTx, clampedTy) = toyChasePoint(toy)
        val dxToToy = toy.x - x
        val dyToToy = toy.y - y
        val distToClamped = distanceTo(clampedTx, clampedTy)
        val stopRange = toyStopRange(toy)
        val heightAboveFloor = bounds.bottom - toy.y

        orientation.updateFromMovement(dxToToy, dyToToy, mode, hasTopSheet)

        // Si el juguete aún está fuera de alcance (y el punto alcanzable está lejos), corre hacia él.
        if (distToClamped > stopRange) {
            val shouldStalk = fromState != CatState.STALK &&
                now - lastStalkTime > 4_000L &&
                distToClamped in (95f * density)..(230f * density) &&
                rng.nextFloat() < (if (toy.type == ToyType.BUTTERFLY) 0.42f else 0.28f)
            if (shouldStalk) {
                lastStalkTime = now
                plan = Plan.NONE
                enter(CatState.STALK, now)
                return
            }
            val shouldRun = toy.type != ToyType.YARN || distToClamped > 95f * density || hypot(toy.vx, toy.vy) > 55f * density
            plan = Plan.NONE
            startMoveTo(clampedTx, clampedTy, run = shouldRun, now = now)
            return
        }

        // Ya está al alcance (o tan cerca como permiten los bordes de la pantalla).
        val cooldownReady = now - lastToyHitTime > toyHitCooldownMs(toy.type)

        when (toy.type) {
            ToyType.LASER -> {
                if (cooldownReady && fromState != CatState.POUNCE_STRIKE) {
                    val wantPounce = (mode == MotionMode.BOTTOM_ONLY && heightAboveFloor > standingHeightPx * 0.7f) ||
                        (distToClamped > 22f * density && rng.nextFloat() < 0.65f)
                    if (wantPounce) {
                        toyPounceX = clampedTx
                        toyPounceY = if (mode == MotionMode.FULL_SCREEN) clampedTy else toy.y
                        plan = Plan.POUNCE_TOY
                        enter(CatState.CROUCH, now)
                    } else {
                        lastToyHitTime = now
                        onToyInteract?.invoke(x, y, orientation.facingRight, false)
                        plan = Plan.NONE
                        enter(CatState.POUNCE_STRIKE, now)
                    }
                } else {
                    plan = Plan.NONE
                    enter(CatState.STALK, now, customDurationMs = 420L)
                }
            }

            ToyType.YARN -> {
                if (mode == MotionMode.BOTTOM_ONLY && heightAboveFloor > standingHeightPx * 0.85f && cooldownReady) {
                    toyPounceX = clampedTx
                    toyPounceY = toy.y
                    plan = Plan.POUNCE_TOY
                    enter(CatState.CROUCH, now)
                } else if (cooldownReady && fromState != CatState.PLAY) {
                    lastToyHitTime = now
                    onToyInteract?.invoke(x, y, orientation.facingRight, false)
                    plan = Plan.NONE
                    enter(CatState.PLAY, now, customDurationMs = 720L)
                } else {
                    plan = Plan.NONE
                    enter(CatState.SIT, now, customDurationMs = 480L)
                }
            }

            ToyType.FEATHER -> {
                if (mode == MotionMode.BOTTOM_ONLY && heightAboveFloor > standingHeightPx * 3.4f) {
                    plan = Plan.NONE
                    enterWatchUp(now, durationMs = 850L)
                } else if (cooldownReady && fromState != CatState.PLAY &&
                    (mode == MotionMode.FULL_SCREEN || heightAboveFloor > standingHeightPx * 0.8f)
                ) {
                    if (rng.nextFloat() < 0.6f || (mode == MotionMode.BOTTOM_ONLY && heightAboveFloor > standingHeightPx * 0.85f)) {
                        toyPounceX = clampedTx
                        toyPounceY = if (mode == MotionMode.FULL_SCREEN) clampedTy else toy.y
                        plan = Plan.POUNCE_TOY
                        enter(CatState.CROUCH, now)
                    } else {
                        lastToyHitTime = now
                        onToyInteract?.invoke(x, y, orientation.facingRight, false)
                        plan = Plan.NONE
                        enter(CatState.PLAY, now, customDurationMs = 720L)
                    }
                } else if (cooldownReady && fromState != CatState.PLAY) {
                    lastToyHitTime = now
                    onToyInteract?.invoke(x, y, orientation.facingRight, false)
                    plan = Plan.NONE
                    enter(CatState.PLAY, now, customDurationMs = 720L)
                } else {
                    plan = Plan.NONE
                    enter(CatState.STALK, now, customDurationMs = 460L)
                }
            }

            ToyType.BUTTERFLY -> {
                if (mode == MotionMode.BOTTOM_ONLY && heightAboveFloor > standingHeightPx * 3.3f) {
                    plan = Plan.NONE
                    enterWatchUp(now, durationMs = 850L)
                } else if (fromState == CatState.STALK || (cooldownReady && rng.nextFloat() < 0.65f)) {
                    toyPounceX = clampedTx
                    toyPounceY = if (mode == MotionMode.FULL_SCREEN) clampedTy else toy.y
                    plan = Plan.POUNCE_TOY
                    enter(CatState.CROUCH, now)
                } else if (cooldownReady) {
                    lastStalkTime = now
                    plan = Plan.NONE
                    enter(CatState.STALK, now, customDurationMs = 560L)
                } else {
                    plan = Plan.NONE
                    enterWatchUp(now, durationMs = 620L)
                }
            }
        }
    }

    /** Punto alcanzable al que debe correr Michi para acercarse a [toy] sin salirse de los bordes. */
    private fun toyChasePoint(toy: ToyTarget): Pair<Float, Float> {
        return if (mode == MotionMode.FULL_SCREEN) {
            clampX(toy.x) to clampY(toy.y)
        } else {
            clampX(toy.x) to bottomGroundY()
        }
    }

    private fun toyStopRange(toy: ToyTarget): Float = when (toy.type) {
        ToyType.LASER -> 40f * density
        ToyType.YARN -> 44f * density + toy.radius
        ToyType.FEATHER -> if (mode == MotionMode.FULL_SCREEN) 48f * density + toy.radius else 78f * density
        ToyType.BUTTERFLY -> if (mode == MotionMode.FULL_SCREEN) 64f * density + toy.radius else 96f * density
    }

    private fun toyHitCooldownMs(type: ToyType): Long = when (type) {
        ToyType.LASER -> 520L
        ToyType.YARN -> 620L
        ToyType.FEATHER -> 620L
        ToyType.BUTTERFLY -> 900L
    }

    // ---------------------------------------------------------------------------------
    // Movimiento y física (2D libre y modo inferior clásico)
    // ---------------------------------------------------------------------------------

    private fun startMoveTo(destX: Float, destY: Float, run: Boolean, now: Long) {
        targetX = clampX(destX)
        targetY = if (mode == MotionMode.FULL_SCREEN) clampY(destY) else bottomGroundY()
        val dist = distanceTo(targetX, targetY)
        if (dist < 4f) {
            // Nunca recursa hacia chooseNext: entra directamente en reposo breve o ejecuta el plan.
            onArriveDestination(now, toy = null)
            return
        }
        orientation.updateFromMovement(targetX - x, targetY - y, mode, hasTopSheet)
        enter(if (run) CatState.RUN else CatState.WALK, now)
    }

    private fun moveStep(dt: Float, now: Long, toy: ToyTarget?) {
        val baseSpeed = if (state == CatState.RUN) RUN_DP else WALK_DP
        val step = baseSpeed * density * speedFactor * sizeFactor * dt
        val dx = targetX - x
        val dy = if (mode == MotionMode.FULL_SCREEN) targetY - y else 0f
        val dist = hypot(dx, dy)

        if (dist <= step || dist < 1f) {
            x = targetX
            y = if (mode == MotionMode.FULL_SCREEN) targetY else bottomGroundY()
            onArriveDestination(now, toy)
        } else {
            val ux = dx / dist
            val uy = dy / dist
            x = clampX(x + ux * step)
            y = if (mode == MotionMode.FULL_SCREEN) clampY(y + uy * step) else bottomGroundY()
            val prevPersp = orientation.perspective
            orientation.updateFromMovement(dx, dy, mode, hasTopSheet)
            if (orientation.perspective != prevPersp) {
                val useTop = mode == MotionMode.FULL_SCREEN && hasTopSheet && orientation.perspective == ViewPerspective.TOP
                clip = if (state == CatState.RUN) {
                    if (useTop) Clips.TOP_RUN else Clips.RUN
                } else {
                    if (useTop) Clips.TOP_WALK else Clips.WALK
                }
            }
        }
    }

    private fun onArriveDestination(now: Long, toy: ToyTarget?) {
        when (plan) {
            Plan.SLEEP -> {
                orientation.setFacingRight(x < bounds.centerX)
                enter(CatState.SIT, now)
            }
            Plan.JUMP -> {
                plan = Plan.NONE
                startJump(forward = true, now = now)
            }
            else -> {
                if (toy != null) {
                    decideToyTransition(toy, now)
                } else if (state == CatState.WALK || state == CatState.RUN) {
                    chooseNext(now, toy = null)
                } else {
                    enter(CatState.IDLE, now)
                }
            }
        }
    }

    private fun startJump(forward: Boolean, now: Long) {
        jumpForward = forward
        vx = 0f
        vy = 0f
        hopZ = 0f
        hopVz = 0f
        enter(CatState.CROUCH, now)
    }

    private fun launchJump(now: Long) {
        airPouncing = false
        hardThrow = false
        val g = GRAVITY_DP * density
        if (mode == MotionMode.FULL_SCREEN) {
            val height = JUMP_HEIGHT_2D * standingHeightPx
            hopZ = 0f
            hopVz = sqrt(2f * g * height)
            if (jumpForward) {
                val hop = HOP_DP * density * speedFactor * sizeFactor
                val angle = currentForwardAngleRad()
                vx = cos(angle).toFloat() * hop
                vy = sin(angle).toFloat() * hop
            } else {
                vx = 0f
                vy = 0f
            }
            enter(CatState.AIRBORNE, now)
        } else {
            val height = JUMP_HEIGHT * standingHeightPx
            vy = -sqrt(2f * g * height)
            vx = 0f
            if (jumpForward) {
                val (lo, hi) = horizontalLimits()
                if (orientation.facingRight && hi - x < 60f * density) orientation.setFacingRight(false)
                else if (!orientation.facingRight && x - lo < 60f * density) orientation.setFacingRight(true)
                val hop = HOP_DP * density * speedFactor * sizeFactor
                vx = if (orientation.facingRight) hop else -hop
            }
            enter(CatState.AIRBORNE, now)
        }
    }

    private fun launchPounce(tx: Float, ty: Float, now: Long) {
        airPouncing = true
        hardThrow = false
        val g = GRAVITY_DP * density
        if (mode == MotionMode.FULL_SCREEN) {
            val dx = tx - x
            val dy = ty - y
            orientation.updateFromMovement(dx, dy, mode, hasTopSheet)
            val height = JUMP_HEIGHT_2D * standingHeightPx
            hopZ = 0f
            hopVz = sqrt(2f * g * height)
            val flightTime = (2f * hopVz / g).coerceIn(0.24f, 0.55f)
            val maxSpeed = 520f * density
            val dist = hypot(dx, dy)
            if (dist > 4f) {
                val desiredSpeed = (dist / flightTime).coerceAtMost(maxSpeed)
                vx = (dx / dist) * desiredSpeed
                vy = (dy / dist) * desiredSpeed
            } else {
                vx = 0f
                vy = 0f
            }
            enter(CatState.AIRBORNE, now)
        } else {
            val desiredApex = ((bounds.bottom - ty) + standingHeightPx * 0.45f)
                .coerceIn(standingHeightPx * 0.55f, min(bounds.height * 0.62f, standingHeightPx * 3.1f))
            vy = -sqrt(2f * g * desiredApex)
            val flightTime = (2f * abs(vy) / g).coerceIn(0.28f, 0.9f)
            val maxVx = 560f * density
            vx = ((tx - x) / (flightTime * 0.65f)).coerceIn(-maxVx, maxVx)
            orientation.forceSide(right = tx >= x)
            enter(CatState.AIRBORNE, now)
        }
    }

    private fun airStep(dt: Float, now: Long, toy: ToyTarget?) {
        if (mode == MotionMode.FULL_SCREEN) {
            hopVz -= GRAVITY_DP * density * dt
            hopZ += hopVz * dt
            vx *= (1f - AIR_DRAG * dt).coerceAtLeast(0f)
            vy *= (1f - AIR_DRAG * dt).coerceAtLeast(0f)
            x += vx * dt
            y += vy * dt
            bounceIn2D(restitution = 0.55f)

            if (toy != null && now - lastToyHitTime > 420L) {
                val reach = max(catHalfWidthPx, catHalfHeightPx) * 1.15f + toy.radius
                if (hypot(toy.x - x, toy.y - y) <= reach) {
                    lastToyHitTime = now
                    onToyInteract?.invoke(x, y, orientation.facingRight, true)
                }
            }

            if (hopZ <= 0f) {
                hopZ = 0f
                hopVz = 0f
                land(now)
            }
            return
        }

        // Modo solo parte inferior (gravedad vertical clásica)
        vy += GRAVITY_DP * density * dt
        vx *= (1f - AIR_DRAG * dt).coerceAtLeast(0f)
        x += vx * dt
        y += vy * dt

        if (toy != null && now - lastToyHitTime > 420L) {
            val reach = max(catHalfWidthPx, catHalfHeightPx) * 1.15f + toy.radius
            if (hypot(toy.x - x, toy.y - y) <= reach) {
                lastToyHitTime = now
                onToyInteract?.invoke(x, y, orientation.facingRight, true)
            }
        }

        val (loX, hiX) = horizontalLimits()
        if (x < loX) {
            x = loX
            vx = abs(vx) * BOUNCE
        } else if (x > hiX) {
            x = hiX
            vx = -abs(vx) * BOUNCE
        }
        if (abs(vx) > 40f * density) orientation.forceSide(right = vx > 0f)

        val minY = bounds.top + catHalfHeightPx
        if (y < minY) {
            y = minY
            if (vy < 0f) vy = 0f
        }
        val floorY = bottomGroundY()
        if (y >= floorY) {
            y = floorY
            land(now)
            return
        }
        if (!airPouncing || !hasExtraSheet) {
            clip = if (vy < 0f) Clips.RISING else Clips.FALLING
        }
    }

    /** Deslizamiento sobre el suelo visto desde arriba al lanzar a Michi en modo 2D. */
    private fun slideStep(dt: Float, now: Long) {
        x += vx * dt
        y += vy * dt
        bounceIn2D(restitution = 0.65f)

        val speed = hypot(vx, vy)
        val decel = SLIDE_FRICTION_DP * density * dt
        if (speed <= decel || speed < SLIDE_STOP_DP * density) {
            vx = 0f
            vy = 0f
            land(now)
        } else {
            val factor = (speed - decel) / speed
            vx *= factor
            vy *= factor
            orientation.updateFromMovement(vx, vy, mode, hasTopSheet)
        }
    }

    private fun bounceIn2D(restitution: Float) {
        val (loX, hiX) = horizontalLimits()
        val (loY, hiY) = verticalLimits()
        if (x < loX) {
            x = loX
            vx = abs(vx) * restitution
        } else if (x > hiX) {
            x = hiX
            vx = -abs(vx) * restitution
        }
        if (y < loY) {
            y = loY
            vy = abs(vy) * restitution
        } else if (y > hiY) {
            y = hiY
            vy = -abs(vy) * restitution
        }
    }

    private fun land(now: Long) {
        val wasHard = hardThrow
        vx = 0f
        vy = 0f
        hopZ = 0f
        hopVz = 0f
        airPouncing = false
        hardThrow = false
        if (mode == MotionMode.BOTTOM_ONLY) y = bottomGroundY()

        when {
            plan == Plan.SLEEP -> goToSleep(now)
            wasHard && hasExtraSheet -> {
                plan = Plan.NONE
                enter(CatState.SCARED, now)
            }
            else -> {
                plan = Plan.NONE
                enter(CatState.LANDING, now)
            }
        }
    }

    // ---------------------------------------------------------------------------------
    // Gestos del usuario (siempre responden, incluso con juguetes en pantalla)
    // ---------------------------------------------------------------------------------

    fun startDrag(now: Long, dragX: Float, dragY: Float) {
        plan = Plan.NONE
        vx = 0f
        vy = 0f
        hopZ = 0f
        hopVz = 0f
        airPouncing = false
        hardThrow = false
        x = clampX(dragX)
        y = clampY(dragY)
        enter(CatState.DRAGGED, now)
    }

    fun moveDrag(dragX: Float, dragY: Float, dxFromDown: Float, touchSlop: Float) {
        x = clampX(dragX)
        y = clampY(dragY)
        if (abs(dxFromDown) > touchSlop) {
            orientation.forceSide(right = dxFromDown >= 0f)
        }
    }

    fun releaseDrag(velX: Float, velY: Float, now: Long) {
        val maxV = MAX_THROW_DP * density
        vx = velX.coerceIn(-maxV, maxV)
        vy = velY.coerceIn(-maxV, maxV)
        val speed = hypot(vx, vy)
        hardThrow = speed > HARD_THROW_DP * density
        plan = Plan.NONE
        airPouncing = false
        hopZ = 0f
        hopVz = 0f
        lastTickTime = now

        if (mode == MotionMode.FULL_SCREEN) {
            if (speed >= SLIDE_START_DP * density) {
                orientation.updateFromMovement(vx, vy, mode, hasTopSheet)
                enter(CatState.SLIDE, now)
            } else {
                // Al soltarlo en el sitio: aterrizaje suave sin caer hacia abajo.
                vx = 0f
                vy = 0f
                enter(CatState.LANDING, now)
            }
        } else {
            enter(CatState.AIRBORNE, now)
        }
    }

    fun startPetting(onHead: Boolean, now: Long) {
        if (state == CatState.SLEEP) return
        plan = Plan.NONE
        vx = 0f
        vy = 0f
        hopZ = 0f
        hopVz = 0f
        pettingHead = onHead
        enter(CatState.PETTED, now)
    }

    fun updatePetting(onHead: Boolean, fellAsleep: Boolean, now: Long) {
        if (state == CatState.SLEEP) return
        if (fellAsleep) {
            plan = Plan.NONE
            enter(CatState.SLEEP, now)
            return
        }
        if (state != CatState.PETTED) {
            startPetting(onHead, now)
            return
        }
        if (onHead != pettingHead) {
            pettingHead = onHead
            clip = selectPetClip()
            clipStart = now
        }
    }

    fun endPetting(now: Long) {
        if (state == CatState.PETTED) {
            stateEnd = now + rnd(1_400, 2_200)
        }
    }

    /** Toque simple: responde siempre salvo si está en brazos o en pleno vuelo. */
    fun onSingleTap(rapidBurstCount: Int, now: Long) {
        when (state) {
            CatState.DRAGGED -> return
            CatState.AIRBORNE, CatState.SLIDE -> return
            CatState.SLEEP -> wakeUp(now)
            else -> {
                plan = Plan.NONE
                energy = (energy + 0.03f).coerceAtMost(1f)
                if (hasExtraSheet && rapidBurstCount >= 2) {
                    enter(CatState.MEOW, now)
                } else {
                    enter(if (rng.nextFloat() < 0.6f) CatState.PLAY else CatState.STRETCH, now)
                }
            }
        }
    }

    /** Doble toque: salta (o maúlla si se toca sin parar; sentado duerme; dormido despierta). */
    fun onDoubleTap(rapidBurstCount: Int, now: Long) {
        when (state) {
            CatState.DRAGGED, CatState.AIRBORNE, CatState.SLIDE -> return
            CatState.SLEEP -> wakeUp(now)
            else -> {
                if (hasExtraSheet && (rapidBurstCount >= 3 || state == CatState.PLAY || state == CatState.STRETCH)) {
                    plan = Plan.NONE
                    enter(CatState.MEOW, now)
                } else if (state == CatState.SIT) {
                    plan = Plan.NONE
                    if (hasExtraSheet) {
                        plan = Plan.YAWN_THEN_SLEEP
                        enter(CatState.YAWN, now)
                    } else {
                        enter(CatState.SLEEP, now)
                    }
                } else {
                    plan = Plan.NONE
                    startJump(forward = state == CatState.WALK || state == CatState.RUN, now = now)
                }
            }
        }
    }

    // ---------------------------------------------------------------------------------
    // Utilidades geométricas y de energía
    // ---------------------------------------------------------------------------------

    private fun updateEnergy(seconds: Float) {
        val rate = when (state) {
            CatState.SLEEP -> -SLEEP_RECOVERY_PER_S
            CatState.RUN -> 0.012f
            CatState.PLAY, CatState.POUNCE_STRIKE -> 0.010f
            CatState.AIRBORNE, CatState.SLIDE, CatState.CROUCH, CatState.LANDING -> 0.006f
            CatState.WALK, CatState.STALK -> 0.004f
            CatState.DRAGGED -> 0.002f
            CatState.IDLE, CatState.STRETCH, CatState.YAWN, CatState.SCARED, CatState.MEOW -> 0.0015f
            CatState.SIT, CatState.PETTED -> 0.0005f
        }
        val nightFactor = if (rate > 0f && isNightProvider()) 2f else 1f
        energy = (energy - rate * nightFactor * seconds).coerceIn(0f, 1f)
    }

    private fun pickAutonomousTarget(minDp: Float, maxDp: Float): Pair<Float, Float> {
        val (loX, hiX) = horizontalLimits()
        if (mode == MotionMode.BOTTOM_ONLY) {
            val distance = (minDp + rng.nextFloat() * (maxDp - minDp)) * density * sizeFactor
            val roomRight = hiX - x
            val roomLeft = x - loX
            val goRight = when {
                roomRight < distance && roomLeft >= distance -> false
                roomLeft < distance && roomRight >= distance -> true
                else -> if (roomRight < distance && roomLeft < distance) roomRight > roomLeft else rng.nextBoolean()
            }
            return clampX(if (goRight) x + distance else x - distance) to bottomGroundY()
        }

        // En 2D elige un destino cercano/medio sin cruzar toda la pantalla cada vez.
        val (loY, hiY) = verticalLimits()
        val maxSpan = hypot(hiX - loX, hiY - loY) * 0.45f
        val wantedDist = (minDp + rng.nextFloat() * (maxDp - minDp)) * density * sizeFactor
        val dist = min(wantedDist, max(maxSpan, 80f * density))

        // Prueba varios ángulos para encontrar un punto que no quede pegado al sitio actual.
        var bestX = clampX(x)
        var bestY = clampY(y)
        var bestDist = 0f
        repeat(6) {
            val angle = rng.nextFloat() * (2.0 * PI)
            val cx = clampX(x + (cos(angle) * dist).toFloat())
            val cy = clampY(y + (sin(angle) * dist).toFloat())
            val d = hypot(cx - x, cy - y)
            if (d > bestDist) {
                bestDist = d
                bestX = cx
                bestY = cy
            }
            if (d >= dist * 0.65f) return cx to cy
        }
        return bestX to bestY
    }

    private fun currentForwardAngleRad(): Double {
        if (orientation.perspective == ViewPerspective.TOP) {
            return if (orientation.topFlipY) {
                PI / 2.0 // hacia abajo (+Y)
            } else {
                // headingDeg es horario desde arriba (-Y), en polares estándar (desde +X) es heading - 90°.
                (orientation.topRotationDeg - 90f) * PI / 180.0
            }
        }
        return if (orientation.facingRight) 0.0 else PI
    }

    private fun distanceTo(tx: Float, ty: Float): Float =
        if (mode == MotionMode.FULL_SCREEN) hypot(tx - x, ty - y) else abs(tx - x)

    fun horizontalLimits(): Pair<Float, Float> {
        val lo = bounds.left + catHalfWidthPx
        val hi = bounds.right - catHalfWidthPx
        return if (hi > lo) lo to hi else bounds.centerX to bounds.centerX
    }

    fun verticalLimits(): Pair<Float, Float> {
        val lo = bounds.top + catHalfHeightPx
        val hi = bounds.bottom - catHalfHeightPx
        return if (hi > lo) lo to hi else bounds.centerY to bounds.centerY
    }

    fun bottomGroundY(): Float = (bounds.bottom - catHalfHeightPx).coerceAtLeast(bounds.top + catHalfHeightPx)

    private fun clampX(v: Float): Float {
        val (lo, hi) = horizontalLimits()
        return v.coerceIn(lo, hi)
    }

    private fun clampY(v: Float): Float {
        val (lo, hi) = verticalLimits()
        return v.coerceIn(lo, hi)
    }

    private fun clampPositionToBounds() {
        x = clampX(x)
        y = if (mode == MotionMode.BOTTOM_ONLY && isGrounded()) bottomGroundY() else clampY(y)
    }

    private fun rnd(from: Int, until: Int): Long = rng.nextInt(from, until).toLong()

    private fun <T> pick(options: List<Pair<T, Float>>): T {
        val total = options.sumOf { max(0f, it.second).toDouble() }.toFloat()
        if (total <= 0f) return options.first().first
        var r = rng.nextFloat() * total
        for ((value, weight) in options) {
            r -= max(0f, weight)
            if (r <= 0f) return value
        }
        return options.last().first
    }

    private fun lerp(a: Float, b: Float, t: Float): Float = if (b > a) a + (b - a) * t else (a + b) / 2f

    /** Solo para tests unitarios: fuerza un estado arbitrario para probar el vigilante. */
    internal fun forceStateForTest(newState: CatState, newClip: Clip, newStateEnd: Long, now: Long) {
        state = newState
        clip = newClip
        stateStart = now
        clipStart = now
        stateEnd = newStateEnd
        lastTickTime = now
        watchdogState = newState
        watchdogAnim = newClip.anim
        watchdogFrame = newClip.frameAt(0L)
        watchdogSinceMs = now
    }

    companion object {
        const val WATCHDOG_TIMEOUT_MS = 8_000L
        private const val MAX_MOVE_DURATION_MS = 14_000L
        private const val WALK_DP = 58f
        private const val RUN_DP = 175f
        private const val HOP_DP = 150f
        private const val GRAVITY_DP = 2600f
        private const val MAX_THROW_DP = 2400f
        private const val HARD_THROW_DP = 1350f
        private const val SLIDE_START_DP = 180f
        private const val SLIDE_STOP_DP = 28f
        private const val SLIDE_FRICTION_DP = 1350f
        private const val JUMP_HEIGHT = 0.8f
        private const val JUMP_HEIGHT_2D = 0.35f
        private const val BOUNCE = 0.45f
        private const val AIR_DRAG = 0.6f
        private const val MIN_WALK_DP = 85f
        private const val MAX_WALK_DP = 280f
        private const val MIN_RUN_DP = 150f
        private const val MAX_RUN_DP = 460f
        private const val TIRED = 0.22f
        private const val SLEEP_RECOVERY_PER_S = 0.012f
        private const val MIN_SLEEP_MS = 30_000L
    }
}
