package com.catapk.michi

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.DisplayMetrics
import android.view.Choreographer
import android.view.Gravity
import android.view.MotionEvent
import android.view.Surface
import android.view.VelocityTracker
import android.view.ViewConfiguration
import android.view.WindowInsets
import android.view.WindowManager
import java.util.Calendar
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * El "cerebro" de Michi: decide qué hace en las cuatro superficies (suelo, paredes y techo),
 * lo mueve con física sencilla, gestiona los gestos (toques, caricias, coger y lanzar),
 * persigue juguetes y coloca la ventana flotante ajustada exactamente al gato.
 *
 * Coordenadas (píxeles de pantalla):
 * - En [CatSurface.FLOOR], [State.AIRBORNE] y [State.DRAGGED]: [x] es el centro horizontal
 *   del gato e [y] la línea de sus pies (base de la ventana).
 * - En [CatSurface.CEILING]: [x] es el centro horizontal e [y] es `bounds.top` (pies arriba).
 * - En [CatSurface.LEFT_WALL] / [CatSurface.RIGHT_WALL]: [x] es el borde de la pared e [y]
 *   el centro vertical del gato.
 *
 * Batería: solo pide fotogramas al ritmo de pantalla (Choreographer) mientras se mueve;
 * quieto, únicamente despierta al cambiar de fotograma o terminar el estado, y con la
 * pantalla apagada se detiene por completo.
 */
class CatController(
    private val context: Context,
    private val windowManager: WindowManager,
    private val onWindowLost: () -> Unit,
) {
    private enum class CatSurface { FLOOR, LEFT_WALL, RIGHT_WALL, CEILING }

    private enum class State {
        IDLE, WALK, RUN, SIT, SLEEP, PLAY, STRETCH,
        CROUCH, AIRBORNE, LANDING, DRAGGED, PETTED,
        WALL_CLIMB, WALL_IDLE, CEILING_MOVE, CEILING_IDLE, CEILING_DROP,
        STALK, POUNCE_STRIKE, YAWN, SCARED, MEOW,
    }

    private enum class Plan {
        NONE, SLEEP, JUMP, CLIMB_LEFT, CLIMB_RIGHT,
        WALL_TO_CEILING, WALL_TO_FLOOR, CEILING_TO_LEFT, CEILING_TO_RIGHT,
        PET_AFTER_LAND, POUNCE_TOY, YAWN_THEN_SLEEP,
    }

    private enum class TouchMode { NONE, PETTING, DRAGGING }

    private val sprites = CatSprites.get(context)
    private var density = context.resources.displayMetrics.density
    private val handler = Handler(Looper.getMainLooper())
    private val choreographer = Choreographer.getInstance()
    private val rng = Random(SystemClock.uptimeMillis())

    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private val doubleTapTimeout = ViewConfiguration.getDoubleTapTimeout().toLong()

    private val view = PetView(context, ::onTouch)
    private val heartsOverlay = HeartsOverlay(context, windowManager)

    private val params = WindowManager.LayoutParams(
        1, 1,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        // Sin foco y sin modalidad: los toques fuera del gato van a la app de debajo.
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
            WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
        PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        title = "Michi"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
    }

    // Puente opcional con el gestor de juguetes
    var toyTargetProvider: (() -> ToyTarget?)? = null
    var onToyInteract: ((catX: Float, catY: Float, facingRight: Boolean, isAirborne: Boolean) -> Unit)? = null
    var onBoundsChanged: ((Rect) -> Unit)? = null

    private var attached = false
    private var paused = false
    private var pausedAt = 0L

    // Ajustes
    private var sizeFactor = 1f
    private var speedFactor = 1f
    private var exploreFullScreen = true
    private var baseScale = 1f // píxeles de pantalla por píxel del sprite (hoja 1)

    // Mundo y límites visibles
    private val bounds = Rect()
    private var lastImeBottom = 0
    private var surface = CatSurface.FLOOR
    private var x = 0f
    private var y = 0f
    private var vx = 0f
    private var vy = 0f
    private var facingRight = true
    private var wallClimbingUp = true

    // Comportamiento
    private var state = State.IDLE
    private var clip: Clip = Clips.IDLE
    private var clipStart = 0L
    private var stateStart = 0L
    private var stateEnd = Long.MAX_VALUE
    private var targetX = 0f
    private var targetY = 0f
    private var plan = Plan.NONE
    private var jumpForward = true
    private var airPouncing = false
    private var airFromWall = false
    private var hardThrow = false
    private var ceilingSteps = 0
    private var lastToyHitTime = 0L
    private var lastToyDecisionTime = 0L
    private var lastStalkTime = 0L
    private var toyPounceX = 0f
    private var toyPounceY = 0f
    /** 1 = descansado, 0 = agotado. Baja con la actividad y se recupera durmiendo. */
    private var energy = 0.85f

    // Bucle
    private var lastTick = 0L
    private var lastMotionFrame = 0L
    private var frameScheduled = false
    private val tickRunnable = Runnable { tick() }
    private val frameCallback = Choreographer.FrameCallback {
        frameScheduled = false
        onVsync()
    }
    private val boundsRunnable = Runnable { refreshBounds() }

    // Gestos (toques, caricias y arrastre)
    private var velocityTracker: VelocityTracker? = null
    private var downRawX = 0f
    private var downRawY = 0f
    private var lastMoveX = 0f
    private var lastMoveY = 0f
    private var lastMoveTime = 0L
    private var downTime = 0L
    private var grabDx = 0f
    private var grabDy = 0f
    private var touchMode = TouchMode.NONE
    private var petAccumMs = 0L
    private var lastPetStrokeEnd = 0L
    private var petFellAsleep = false
    private var pettingHead = false
    private var lastHeartTime = 0L
    private var singleTapPending = false
    private var lastTapUp = 0L
    private var lastTapBurstTime = 0L
    private var tapBurstCount = 0

    private val longPressRunnable = Runnable { startDrag(SystemClock.uptimeMillis(), lift = true) }
    private val singleTapRunnable = Runnable {
        singleTapPending = false
        onSingleTap()
    }

    init {
        view.setOnApplyWindowInsetsListener { _, insets ->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val ime = insets.getInsets(WindowInsets.Type.ime()).bottom
                if (ime != lastImeBottom) {
                    lastImeBottom = ime
                    handler.post(boundsRunnable)
                }
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                handler.post(boundsRunnable)
            }
            insets
        }
    }

    // ---------------------------------------------------------------------------------
    // Ciclo de vida
    // ---------------------------------------------------------------------------------

    fun start(sizePercent: Int, speedPercent: Int, explore: Boolean) {
        val now = SystemClock.uptimeMillis()
        density = context.resources.displayMetrics.density
        bounds.set(computeBounds())
        onBoundsChanged?.invoke(Rect(bounds))
        setSettings(sizePercent, speedPercent, explore)

        // Entrada: Michi cae desde la parte alta y aterriza en el suelo.
        surface = CatSurface.FLOOR
        val margin = sprites.maxHalfWidth * baseScale
        x = lerp(bounds.left + margin, bounds.right - margin, 0.2f + rng.nextFloat() * 0.6f)
        y = bounds.top + sprites.box(Anim.JUMP).height() * baseScale + bounds.height() * 0.1f
        vx = 0f
        vy = 0f
        facingRight = rng.nextBoolean()
        enter(State.AIRBORNE, now)

        render(now)
        try {
            windowManager.addView(view, params)
            attached = true
        } catch (_: RuntimeException) {
            onWindowLost()
            return
        }
        lastTick = now
        scheduleNext(now)
    }

    fun destroy() {
        paused = true
        handler.removeCallbacksAndMessages(null)
        cancelFrame()
        heartsOverlay.destroy()
        velocityTracker?.recycle()
        velocityTracker = null
        if (attached) {
            attached = false
            try {
                windowManager.removeViewImmediate(view)
            } catch (_: RuntimeException) {
            }
        }
    }

    /** Pantalla apagada: Michi no gasta batería. */
    fun pause() {
        if (paused) return
        paused = true
        pausedAt = SystemClock.uptimeMillis()
        handler.removeCallbacks(tickRunnable)
        cancelFrame()
        heartsOverlay.pause()
    }

    /** Pantalla encendida. Si has estado fuera un rato, Michi se echa una siesta en el suelo. */
    fun resume() {
        if (!paused || !attached) return
        paused = false
        heartsOverlay.resume()
        val now = SystemClock.uptimeMillis()
        val away = now - pausedAt
        if (away > 60_000 && state != State.DRAGGED) {
            energy = (energy + away / 1000f * SLEEP_RECOVERY_PER_S).coerceAtMost(1f)
            vx = 0f
            vy = 0f
            surface = CatSurface.FLOOR
            y = bounds.bottom.toFloat()
            plan = Plan.NONE
            enter(State.SLEEP, now)
        }
        lastTick = now
        refreshBounds()
        render(now)
        scheduleNext(now)
    }

    fun setSettings(sizePercent: Int, speedPercent: Int, explore: Boolean) {
        sizeFactor = sizePercent / 100f
        speedFactor = speedPercent / 100f
        val exploreChanged = exploreFullScreen != explore
        exploreFullScreen = explore
        recomputeScale()
        if (attached) {
            val now = SystemClock.uptimeMillis()
            if (exploreChanged && !exploreFullScreen && surface != CatSurface.FLOOR) {
                // Al desactivar la exploración completa, baja al suelo con naturalidad.
                detachToAirborne(now, pushVx = 0f, pushVy = 0f)
            } else if (surface == CatSurface.FLOOR && isGrounded()) {
                y = bounds.bottom.toFloat()
            }
            render(now)
            scheduleNext(now)
        }
    }

    fun getVisibleBounds(): Rect = Rect(bounds)

    /** Indica si conviene no sacar una mariposa automática (p. ej. durmiendo o siendo acariciado). */
    fun isBusyForAutoToy(): Boolean =
        paused || state == State.SLEEP || state == State.DRAGGED || state == State.PETTED

    /** Avisa al controlador de que ha aparecido o cambiado un juguete. */
    fun onToyChanged(userSummoned: Boolean) {
        if (paused || !attached) return
        val now = SystemClock.uptimeMillis()
        val target = toyTargetProvider?.invoke()
        if (target != null) {
            if (userSummoned && state == State.SLEEP) {
                plan = Plan.NONE
                surface = CatSurface.FLOOR
                enter(State.IDLE, now)
            }
            lastToyDecisionTime = 0L
            scheduleNext(now)
        }
    }

    /** Rotación o cambio de pantalla: recalcula límites y escala (con un breve margen). */
    fun onScreenChanged() {
        handler.removeCallbacks(boundsRunnable)
        handler.postDelayed(boundsRunnable, 60)
        handler.postDelayed(boundsRunnable, 380)
    }

    private fun recomputeScale() {
        density = context.resources.displayMetrics.density
        baseScale = PetPrefs.baseHeightDp(context) * density * sizeFactor / sprites.standingHeight
    }

    private fun refreshBounds() {
        val oldScale = baseScale
        recomputeScale()
        val newBounds = computeBounds()
        if (newBounds.isEmpty) return
        val boundsChanged = newBounds != bounds
        if (!boundsChanged && abs(oldScale - baseScale) < 0.001f) return

        val oldBounds = Rect(bounds)
        val keyboardRose = oldBounds.bottom - newBounds.bottom > 100f * density
        bounds.set(newBounds)
        onBoundsChanged?.invoke(Rect(bounds))

        // Conserva la misma superficie y la misma posición relativa al rotar o redimensionar.
        when (surface) {
            CatSurface.FLOOR -> {
                val fx = if (oldBounds.width() > 0) ((x - oldBounds.left) / oldBounds.width()).coerceIn(0f, 1f) else 0.5f
                x = bounds.left + fx * bounds.width()
                if (isGrounded()) {
                    y = bounds.bottom.toFloat()
                } else {
                    val fy = if (oldBounds.height() > 0) ((y - oldBounds.top) / oldBounds.height()).coerceIn(0f, 1f) else 0.5f
                    y = bounds.top + fy * bounds.height()
                }
                if (state == State.WALK || state == State.RUN) targetX = clampFloorTarget(targetX)
                // Si aparece el teclado en pantalla, Michi se aparta hacia un lado o sube por encima.
                if (keyboardRose && isGrounded() && state != State.SLEEP && state != State.PETTED) {
                    val now = SystemClock.uptimeMillis()
                    if (exploreFullScreen && rng.nextFloat() < 0.45f) {
                        val goLeft = x < bounds.exactCenterX()
                        plan = if (goLeft) Plan.CLIMB_LEFT else Plan.CLIMB_RIGHT
                        val (lo, hi) = floorWalkLimits()
                        startFloorWalk(if (goLeft) lo else hi, run = true, now = now)
                    } else {
                        y = bounds.bottom.toFloat()
                    }
                }
            }
            CatSurface.CEILING -> {
                val fx = if (oldBounds.width() > 0) ((x - oldBounds.left) / oldBounds.width()).coerceIn(0f, 1f) else 0.5f
                x = bounds.left + fx * bounds.width()
                y = bounds.top.toFloat()
                if (state == State.CEILING_MOVE) targetX = clampFloorTarget(targetX)
            }
            CatSurface.LEFT_WALL -> {
                val fy = if (oldBounds.height() > 0) ((y - oldBounds.top) / oldBounds.height()).coerceIn(0f, 1f) else 0.5f
                x = bounds.left.toFloat()
                y = bounds.top + fy * bounds.height()
                if (state == State.WALL_CLIMB) targetY = clampWallTarget(targetY)
            }
            CatSurface.RIGHT_WALL -> {
                val fy = if (oldBounds.height() > 0) ((y - oldBounds.top) / oldBounds.height()).coerceIn(0f, 1f) else 0.5f
                x = bounds.right.toFloat()
                y = bounds.top + fy * bounds.height()
                if (state == State.WALL_CLIMB) targetY = clampWallTarget(targetY)
            }
        }

        if (attached && !paused) {
            val now = SystemClock.uptimeMillis()
            render(now)
            scheduleNext(now)
        }
    }

    // ---------------------------------------------------------------------------------
    // Bucle principal
    // ---------------------------------------------------------------------------------

    private fun onVsync() {
        if (paused || !attached) return
        val now = SystemClock.uptimeMillis()
        // Desplazamientos suaves a ~30 fps; saltos y caídas a refresco completo.
        val minInterval = if (state == State.AIRBORNE) 0L else MOVE_FRAME_MS
        if (now - lastMotionFrame < minInterval - 4) {
            postFrame()
            return
        }
        lastMotionFrame = now
        tick()
    }

    private fun tick() {
        if (paused || !attached) return
        val now = SystemClock.uptimeMillis()
        val rawDt = (now - lastTick).coerceAtLeast(0L)
        lastTick = now
        val dt = min(rawDt, 50L) / 1000f
        updateEnergy(rawDt / 1000f)

        val toy = toyTargetProvider?.invoke()
        if (toy != null) {
            handleToyBehavior(toy, now)
        }

        when (state) {
            State.WALK, State.RUN -> floorWalkStep(dt, now)
            State.WALL_CLIMB -> wallClimbStep(dt, now)
            State.CEILING_MOVE -> ceilingMoveStep(dt, now)
            State.AIRBORNE -> airStep(dt, now, toy)
            else -> Unit
        }

        val elapsed = now - clipStart
        when {
            state == State.SLEEP && energy >= 1f && now - stateStart > MIN_SLEEP_MS -> wakeUp(now)
            clip.isFinished(elapsed) -> onClipFinished(now)
            now >= stateEnd -> onStateTimeout(now)
        }

        render(now)
        scheduleNext(now)
    }

    private fun scheduleNext(now: Long) {
        handler.removeCallbacks(tickRunnable)
        if (paused || !attached || state == State.DRAGGED) {
            cancelFrame()
            return
        }
        if (isContinuous()) {
            postFrame()
            return
        }
        cancelFrame()
        var delay = 10_000L
        clip.timeToNextChange(now - clipStart)?.let { delay = min(delay, it) }
        if (stateEnd != Long.MAX_VALUE) delay = min(delay, stateEnd - now)
        // Si hay un juguete activo, reacciona rápido aunque esté quieto observándolo.
        if (toyTargetProvider?.invoke() != null && state != State.PETTED && state != State.SLEEP) {
            delay = min(delay, 160L)
        }
        handler.postDelayed(tickRunnable, delay.coerceAtLeast(16L))
    }

    private fun postFrame() {
        if (!frameScheduled) {
            frameScheduled = true
            choreographer.postFrameCallback(frameCallback)
        }
    }

    private fun cancelFrame() {
        if (frameScheduled) {
            frameScheduled = false
            choreographer.removeFrameCallback(frameCallback)
        }
    }

    private fun isContinuous() =
        state == State.WALK ||
            state == State.RUN ||
            state == State.AIRBORNE ||
            state == State.WALL_CLIMB ||
            state == State.CEILING_MOVE

    private fun isGrounded() = state != State.AIRBORNE && state != State.DRAGGED

    // ---------------------------------------------------------------------------------
    // Estados y transiciones entre superficies
    // ---------------------------------------------------------------------------------

    private fun enter(newState: State, now: Long) {
        state = newState
        stateStart = now
        clipStart = now
        stateEnd = Long.MAX_VALUE
        clip = when (newState) {
            State.IDLE -> Clips.IDLE.also { stateEnd = now + rnd(2_500, 6_500) }
            State.WALK -> Clips.WALK
            State.RUN -> Clips.RUN
            State.SIT -> Clips.SIT.also {
                stateEnd = now + if (plan == Plan.SLEEP || plan == Plan.YAWN_THEN_SLEEP) {
                    rnd(1_200, 2_400)
                } else {
                    rnd(4_500, 12_000)
                }
            }
            State.SLEEP -> Clips.SLEEP.also {
                stateEnd = now + (rnd(60_000, 150_000) * if (isNight()) 2 else 1)
            }
            State.PLAY -> Clips.PLAY.also { stateEnd = now + rnd(2_200, 4_500) }
            State.STRETCH -> Clips.STRETCH
            State.CROUCH -> if (plan == Plan.POUNCE_TOY && sprites.hasExtra) {
                Clips.STALK_CROUCH
            } else {
                Clips.CROUCH
            }
            State.AIRBORNE -> when {
                airPouncing && sprites.hasExtra -> Clips.POUNCE_AIR
                vy < 0 -> Clips.RISING
                else -> Clips.FALLING
            }
            State.LANDING -> Clips.LANDING
            State.DRAGGED -> Clips.HELD
            State.PETTED -> selectPetClip()
            State.WALL_CLIMB -> when {
                sprites.hasExtra -> if (wallClimbingUp) Clips.CLIMB_UP else Clips.CLIMB_DOWN
                else -> Clips.WALK
            }
            State.WALL_IDLE -> {
                stateEnd = now + rnd(2_000, 5_000)
                if (sprites.hasExtra) Clips.CLIMB_IDLE else Clips.IDLE
            }
            State.CEILING_MOVE -> if (sprites.hasExtra) Clips.HANG_MOVE else Clips.WALK
            State.CEILING_IDLE -> {
                stateEnd = now + rnd(1_400, 3_600)
                if (sprites.hasExtra) Clips.HANG_IDLE else Clips.IDLE
            }
            State.CEILING_DROP -> if (sprites.hasExtra) Clips.HANG_DROP else Clips.FALLING.also {
                stateEnd = now + 80L
            }
            State.STALK -> {
                stateEnd = now + rnd(650, 1_150)
                if (sprites.hasExtra) Clips.STALK else Clips.CROUCH_HOLD
            }
            State.POUNCE_STRIKE -> if (sprites.hasExtra) Clips.POUNCE_STRIKE else Clips.PLAY.also {
                stateEnd = now + 520L
            }
            State.YAWN -> if (sprites.hasExtra) Clips.YAWN else Clips.SIT.also {
                stateEnd = now + 400L
            }
            State.SCARED -> if (sprites.hasExtra) Clips.SCARED else Clips.IDLE.also {
                stateEnd = now + 700L
            }
            State.MEOW -> if (sprites.hasExtra) Clips.MEOW else Clips.PLAY.also {
                stateEnd = now + 700L
            }
        }
    }

    private fun selectPetClip(): Clip = when {
        pettingHead -> Clips.PET_LOOK_UP
        sprites.hasExtra -> Clips.PURR
        else -> Clips.PET_EYES_CLOSED
    }

    private fun onClipFinished(now: Long) {
        when (state) {
            State.CROUCH -> if (plan == Plan.POUNCE_TOY) {
                plan = Plan.NONE
                launchPounceToPoint(toyPounceX, toyPounceY, now)
            } else {
                launchJump(now)
            }
            State.CEILING_DROP -> detachToAirborne(now, pushVx = 0f, pushVy = 40f * density)
            State.YAWN -> if (plan == Plan.YAWN_THEN_SLEEP) {
                plan = Plan.NONE
                enter(State.SLEEP, now)
            } else {
                enter(State.STRETCH, now)
            }
            State.STRETCH, State.LANDING, State.SCARED, State.MEOW, State.POUNCE_STRIKE -> {
                if (plan == Plan.PET_AFTER_LAND) {
                    plan = Plan.NONE
                    pettingHead = false
                    enter(State.PETTED, now)
                    stateEnd = now + rnd(1_800, 2_800)
                    heartsOverlay.spawn(params.x + params.width / 2f, params.y.toFloat(), bounds)
                } else {
                    chooseNext(now)
                }
            }
            else -> Unit
        }
    }

    private fun onStateTimeout(now: Long) {
        when (state) {
            State.SLEEP -> wakeUp(now)
            State.SIT -> when (plan) {
                Plan.SLEEP -> {
                    if (sprites.hasExtra) {
                        plan = Plan.YAWN_THEN_SLEEP
                        enter(State.YAWN, now)
                    } else {
                        plan = Plan.NONE
                        enter(State.SLEEP, now)
                    }
                }
                Plan.YAWN_THEN_SLEEP -> {
                    plan = Plan.NONE
                    enter(State.SLEEP, now)
                }
                else -> chooseNext(now)
            }
            State.PETTED -> {
                if (touchMode != TouchMode.PETTING) {
                    enter(State.SIT, now)
                }
            }
            State.CEILING_DROP -> detachToAirborne(now, pushVx = 0f, pushVy = 40f * density)
            State.IDLE, State.PLAY, State.WALL_IDLE, State.CEILING_IDLE, State.STALK,
            State.POUNCE_STRIKE, State.YAWN, State.SCARED, State.MEOW -> chooseNext(now)
            else -> Unit
        }
    }

    /** Decide el siguiente comportamiento según la superficie actual y el cansancio. */
    private fun chooseNext(now: Long) {
        val toy = toyTargetProvider?.invoke()
        if (toy != null) {
            handleToyBehavior(toy, now, force = true)
            return
        }

        if (energy < TIRED && state != State.SLEEP) {
            goToSleep(now)
            return
        }

        when (surface) {
            CatSurface.FLOOR -> chooseNextOnFloor(now)
            CatSurface.LEFT_WALL, CatSurface.RIGHT_WALL -> chooseNextOnWall(now)
            CatSurface.CEILING -> chooseNextOnCeiling(now)
        }
    }

    private fun chooseNextOnFloor(now: Long) {
        ceilingSteps = 0
        val from = state
        val e = energy
        val tired = 1f - energy

        // Damos mucho más peso al suelo que a trepar por las paredes para que resulte natural.
        val canClimb = exploreFullScreen && e > 0.30f && bounds.height() > standingPx() * 2.2f
        val nearEdge = isNearFloorEdge()
        val climbChance = if (canClimb) (if (nearEdge) 0.24f else 0.14f) * e else 0f
        if (canClimb && from != State.LANDING && rng.nextFloat() < climbChance) {
            val goLeft = when {
                x - bounds.left < 90f * density -> true
                bounds.right - x < 90f * density -> false
                else -> rng.nextBoolean()
            }
            plan = if (goLeft) Plan.CLIMB_LEFT else Plan.CLIMB_RIGHT
            val (lo, hi) = floorWalkLimits()
            startFloorWalk(if (goLeft) lo else hi, run = rng.nextFloat() < 0.25f, now = now)
            return
        }

        val meowWeight = if (sprites.hasExtra) 6f else 0f
        val options: List<Pair<State, Float>> = when (from) {
            State.IDLE -> listOf(
                State.WALK to 34f, State.RUN to 9f * e, State.SIT to 22f + 10f * tired,
                State.PLAY to 7f * e, State.STRETCH to 5f, State.CROUCH to 5f * e,
                State.MEOW to meowWeight, State.IDLE to 9f,
            )
            State.WALK, State.RUN -> listOf(
                State.IDLE to 34f, State.SIT to 30f, State.WALK to 14f,
                State.PLAY to 8f * e, State.CROUCH to 7f * e, State.MEOW to meowWeight * 0.5f,
            )
            State.SIT -> listOf(
                State.IDLE to 20f, State.WALK to 22f, State.SLEEP to 28f * tired,
                State.PLAY to 9f * e, State.STRETCH to 10f, State.MEOW to meowWeight, State.SIT to 7f,
            )
            State.PLAY -> listOf(State.SIT to 40f, State.IDLE to 30f, State.RUN to 15f * e, State.CROUCH to 10f * e)
            State.STRETCH -> listOf(State.WALK to 48f, State.IDLE to 34f, State.RUN to 10f * e, State.SIT to 10f)
            State.LANDING, State.SCARED -> listOf(State.IDLE to 45f, State.WALK to 25f, State.SIT to 22f, State.STRETCH to 6f)
            State.MEOW -> listOf(State.IDLE to 38f, State.SIT to 32f, State.WALK to 22f, State.PLAY to 8f * e)
            else -> listOf(State.IDLE to 1f)
        }
        when (val next = pick(options)) {
            State.WALK -> startFloorWalk(pickFloorTarget(MIN_WALK_DP, MAX_WALK_DP), run = false, now = now)
            State.RUN -> {
                plan = if (rng.nextFloat() < 0.3f) Plan.JUMP else Plan.NONE
                startFloorWalk(pickFloorTarget(MIN_RUN_DP, MAX_RUN_DP), run = true, now = now)
            }
            State.CROUCH -> startJump(forward = true, now = now)
            State.IDLE -> {
                if (from == State.IDLE && rng.nextFloat() < 0.5f) facingRight = !facingRight
                enter(State.IDLE, now)
            }
            State.SLEEP -> {
                if (sprites.hasExtra) {
                    plan = Plan.YAWN_THEN_SLEEP
                    enter(State.YAWN, now)
                } else {
                    enter(State.SLEEP, now)
                }
            }
            else -> enter(next, now)
        }
    }

    private fun chooseNextOnWall(now: Long) {
        if (!exploreFullScreen) {
            detachToAirborne(now, pushVx = 0f, pushVy = 0f)
            return
        }
        val (topY, bottomY) = wallLimits()
        val nearTop = y - topY < 55f * density
        val nearBottom = bottomY - y < 55f * density

        // Opciones naturales en la pared: descansar, trepar, pasar al techo, bajar o saltar en diagonal.
        val r = rng.nextFloat()
        when {
            // Si está arriba del todo, puede pasar al techo (sin abusar) o bajar/saltar.
            nearTop && r < 0.28f -> {
                transitionWallToCeiling(now)
            }
            // Si está cerca del suelo, puede bajar caminando al suelo.
            nearBottom && r < 0.48f -> {
                transitionWallToFloor(now)
            }
            // Salto en diagonal desde la pared hacia el suelo o hacia la pared contraria.
            r < 0.34f -> {
                jumpFromWall(now)
            }
            // Pararse un rato quieto pegado a la pared.
            state != State.WALL_IDLE && r < 0.58f -> {
                enter(State.WALL_IDLE, now)
            }
            // Bajar por la pared hasta el suelo.
            r < 0.78f -> {
                plan = Plan.WALL_TO_FLOOR
                startWallClimb(bottomY, now)
            }
            // Trepar hacia arriba (y a veces hasta el techo).
            else -> {
                val climbToTop = rng.nextFloat() < 0.30f
                if (climbToTop) {
                    plan = Plan.WALL_TO_CEILING
                    startWallClimb(topY, now)
                } else {
                    val dest = clampWallTarget(
                        y + (if (rng.nextBoolean()) -1f else 1f) * (90f + rng.nextFloat() * 190f) * density
                    )
                    plan = Plan.NONE
                    startWallClimb(dest, now)
                }
            }
        }
    }

    private fun chooseNextOnCeiling(now: Long) {
        if (!exploreFullScreen) {
            enter(State.CEILING_DROP, now)
            return
        }
        ceilingSteps++
        val (lo, hi) = floorWalkLimits()

        // Estancias cortas en el techo: tras 1-2 pasos suele soltarse o bajar por una pared.
        val dropChance = if (ceilingSteps >= 2) 0.65f else 0.36f
        val r = rng.nextFloat()
        when {
            r < dropChance -> {
                ceilingSteps = 0
                enter(State.CEILING_DROP, now)
            }
            r < dropChance + 0.30f -> {
                val goLeft = x - lo < hi - x
                plan = if (goLeft) Plan.CEILING_TO_LEFT else Plan.CEILING_TO_RIGHT
                startCeilingMove(if (goLeft) lo else hi, now)
            }
            state != State.CEILING_IDLE && r < dropChance + 0.44f -> {
                enter(State.CEILING_IDLE, now)
            }
            else -> {
                plan = Plan.NONE
                startCeilingMove(pickFloorTarget(MIN_WALK_DP * 0.7f, MAX_WALK_DP * 0.6f), now)
            }
        }
    }

    /** Cuando está cansado prefiere el suelo y las esquinas para acurrucarse. */
    private fun goToSleep(now: Long) {
        when (surface) {
            CatSurface.CEILING -> {
                plan = Plan.SLEEP
                enter(State.CEILING_DROP, now)
                return
            }
            CatSurface.LEFT_WALL, CatSurface.RIGHT_WALL -> {
                plan = Plan.WALL_TO_FLOOR
                val (_, bottomY) = wallLimits()
                startWallClimb(bottomY, now)
                return
            }
            CatSurface.FLOOR -> Unit
        }
        plan = Plan.SLEEP
        val (lo, hi) = floorWalkLimits()
        val wantsCorner = rng.nextFloat() < 0.80f
        val target = if (x - lo < hi - x) lo else hi
        if (!wantsCorner || abs(target - x) < 42f * density) {
            facingRight = x < bounds.exactCenterX()
            enter(State.SIT, now)
        } else {
            startFloorWalk(target, run = false, now = now)
        }
    }

    private fun wakeUp(now: Long) {
        plan = Plan.NONE
        surface = CatSurface.FLOOR
        if (sprites.hasExtra) {
            enter(State.YAWN, now)
        } else {
            enter(State.STRETCH, now)
        }
    }

    // ---------------------------------------------------------------------------------
    // Movimiento en suelo, paredes, techo y aire
    // ---------------------------------------------------------------------------------

    private fun startFloorWalk(target: Float, run: Boolean, now: Long) {
        surface = CatSurface.FLOOR
        targetX = clampFloorTarget(target)
        if (abs(targetX - x) < 2f) {
            onArriveFloor(now)
            return
        }
        facingRight = targetX > x
        enter(if (run) State.RUN else State.WALK, now)
    }

    private fun floorWalkStep(dt: Float, now: Long) {
        val baseSpeed = if (state == State.RUN) RUN_DP else WALK_DP
        val step = baseSpeed * density * speedFactor * sizeFactor * dt
        val dx = targetX - x
        if (abs(dx) <= step) {
            x = targetX
            onArriveFloor(now)
        } else {
            facingRight = dx > 0
            x += if (dx > 0) step else -step
        }
    }

    private fun onArriveFloor(now: Long) {
        when (plan) {
            Plan.SLEEP -> {
                facingRight = x < bounds.exactCenterX()
                enter(State.SIT, now)
            }
            Plan.JUMP -> {
                plan = Plan.NONE
                startJump(forward = true, now = now)
            }
            Plan.CLIMB_LEFT -> {
                plan = Plan.NONE
                if (exploreFullScreen) transitionFloorToWall(CatSurface.LEFT_WALL, now)
                else chooseNext(now)
            }
            Plan.CLIMB_RIGHT -> {
                plan = Plan.NONE
                if (exploreFullScreen) transitionFloorToWall(CatSurface.RIGHT_WALL, now)
                else chooseNext(now)
            }
            else -> chooseNext(now)
        }
    }

    private fun transitionFloorToWall(wall: CatSurface, now: Long) {
        surface = wall
        val (_, bottomY) = wallLimits()
        x = if (wall == CatSurface.LEFT_WALL) bounds.left.toFloat() else bounds.right.toFloat()
        y = bottomY
        facingRight = (wall == CatSurface.RIGHT_WALL)
        val (topY, _) = wallLimits()
        val toy = toyTargetProvider?.invoke()
        val destY = if (toy != null && toy.type == ToyType.LASER) {
            clampWallTarget(toy.y)
        } else {
            val climbDist = (130f + rng.nextFloat() * 260f) * density
            clampWallTarget(bottomY - climbDist).coerceAtLeast(topY)
        }
        startWallClimb(destY, now)
    }

    private fun startWallClimb(destY: Float, now: Long) {
        targetY = clampWallTarget(destY)
        if (abs(targetY - y) < 3f) {
            onArriveWall(now)
            return
        }
        wallClimbingUp = targetY < y
        enter(State.WALL_CLIMB, now)
    }

    private fun wallClimbStep(dt: Float, now: Long) {
        val speedDp = if (wallClimbingUp) CLIMB_UP_DP else CLIMB_DOWN_DP
        val step = speedDp * density * speedFactor * sizeFactor * dt
        val dy = targetY - y
        if (abs(dy) <= step) {
            y = targetY
            onArriveWall(now)
        } else {
            wallClimbingUp = dy < 0
            y += if (dy > 0) step else -step
        }
    }

    private fun onArriveWall(now: Long) {
        when (plan) {
            Plan.WALL_TO_CEILING -> {
                plan = Plan.NONE
                transitionWallToCeiling(now)
            }
            Plan.WALL_TO_FLOOR -> {
                plan = Plan.NONE
                transitionWallToFloor(now)
                if (energy < TIRED) goToSleep(now)
            }
            else -> chooseNext(now)
        }
    }

    private fun transitionWallToFloor(now: Long) {
        val wasLeft = surface == CatSurface.LEFT_WALL
        surface = CatSurface.FLOOR
        val (lo, hi) = floorWalkLimits()
        x = if (wasLeft) lo else hi
        y = bounds.bottom.toFloat()
        facingRight = wasLeft
        enter(State.IDLE, now)
    }

    private fun transitionWallToCeiling(now: Long) {
        val wasLeft = surface == CatSurface.LEFT_WALL
        surface = CatSurface.CEILING
        ceilingSteps = 0
        val (lo, hi) = floorWalkLimits()
        x = if (wasLeft) lo else hi
        y = bounds.top.toFloat()
        facingRight = wasLeft
        val dist = (90f + rng.nextFloat() * 190f) * density
        val dest = clampFloorTarget(if (wasLeft) x + dist else x - dist)
        startCeilingMove(dest, now)
    }

    private fun startCeilingMove(destX: Float, now: Long) {
        surface = CatSurface.CEILING
        targetX = clampFloorTarget(destX)
        if (abs(targetX - x) < 3f) {
            onArriveCeiling(now)
            return
        }
        facingRight = targetX > x
        enter(State.CEILING_MOVE, now)
    }

    private fun ceilingMoveStep(dt: Float, now: Long) {
        val step = CEILING_DP * density * speedFactor * sizeFactor * dt
        val dx = targetX - x
        if (abs(dx) <= step) {
            x = targetX
            onArriveCeiling(now)
        } else {
            facingRight = dx > 0
            x += if (dx > 0) step else -step
        }
    }

    private fun onArriveCeiling(now: Long) {
        when (plan) {
            Plan.CEILING_TO_LEFT -> {
                plan = Plan.NONE
                transitionCeilingToWall(CatSurface.LEFT_WALL, now)
            }
            Plan.CEILING_TO_RIGHT -> {
                plan = Plan.NONE
                transitionCeilingToWall(CatSurface.RIGHT_WALL, now)
            }
            else -> chooseNext(now)
        }
    }

    private fun transitionCeilingToWall(wall: CatSurface, now: Long) {
        surface = wall
        val (topY, bottomY) = wallLimits()
        x = if (wall == CatSurface.LEFT_WALL) bounds.left.toFloat() else bounds.right.toFloat()
        y = topY
        val dest = clampWallTarget(topY + (110f + rng.nextFloat() * 220f) * density).coerceAtMost(bottomY)
        plan = if (rng.nextFloat() < 0.55f) Plan.WALL_TO_FLOOR else Plan.NONE
        startWallClimb(if (plan == Plan.WALL_TO_FLOOR) bottomY else dest, now)
    }

    /** Salto en diagonal desde una pared hacia el suelo o hacia la pared contraria. */
    private fun jumpFromWall(now: Long, targetXHint: Float? = null) {
        val fromLeft = surface == CatSurface.LEFT_WALL
        val dir = if (fromLeft) 1f else -1f
        val wantOppositeWall = targetXHint == null && rng.nextFloat() < 0.45f
        val horizSpeedDp = when {
            targetXHint != null -> ((abs(targetXHint - x) / density) * 1.35f).coerceIn(180f, 540f)
            wantOppositeWall -> (bounds.width() / density * 1.15f).coerceIn(320f, 680f)
            else -> (170f + rng.nextFloat() * 190f)
        }
        val upSpeedDp = if (wantOppositeWall) 460f + rng.nextFloat() * 140f else 280f + rng.nextFloat() * 160f
        facingRight = fromLeft
        airFromWall = true
        detachToAirborne(now, pushVx = dir * horizSpeedDp * density, pushVy = -upSpeedDp * density)
    }

    private fun detachToAirborne(now: Long, pushVx: Float, pushVy: Float) {
        val jumpH = sprites.box(Anim.JUMP).height() * baseScale
        val halfW = sprites.box(Anim.JUMP).width() * baseScale / 2f
        when (surface) {
            CatSurface.CEILING -> {
                y = bounds.top + jumpH
            }
            CatSurface.LEFT_WALL -> {
                x = bounds.left + halfW + 4f * density
                y = (y + jumpH / 2f).coerceIn(bounds.top + jumpH, bounds.bottom.toFloat())
            }
            CatSurface.RIGHT_WALL -> {
                x = bounds.right - halfW - 4f * density
                y = (y + jumpH / 2f).coerceIn(bounds.top + jumpH, bounds.bottom.toFloat())
            }
            CatSurface.FLOOR -> Unit
        }
        surface = CatSurface.FLOOR
        vx = pushVx
        vy = pushVy
        airPouncing = false
        hardThrow = false
        enter(State.AIRBORNE, now)
    }

    private fun startJump(forward: Boolean, now: Long) {
        jumpForward = forward
        vx = 0f
        vy = 0f
        enter(State.CROUCH, now)
    }

    private fun launchJump(now: Long) {
        val g = GRAVITY_DP * density
        val height = JUMP_HEIGHT * sprites.standingHeight * baseScale
        vy = -sqrt(2f * g * height)
        vx = 0f
        if (jumpForward) {
            val (lo, hi) = floorWalkLimits()
            if (facingRight && hi - x < 60f * density) facingRight = false
            else if (!facingRight && x - lo < 60f * density) facingRight = true
            val hop = HOP_DP * density * speedFactor * sizeFactor
            vx = if (facingRight) hop else -hop
        }
        airPouncing = false
        airFromWall = false
        hardThrow = false
        enter(State.AIRBORNE, now)
    }

    /** Lanza a Michi en un salto dirigido hacia un juguete (láser, pluma, mariposa...). */
    private fun launchPounceToPoint(tx: Float, ty: Float, now: Long) {
        val g = GRAVITY_DP * density
        val desiredApex = ((bounds.bottom - ty) + standingPx() * 0.45f)
            .coerceIn(standingPx() * 0.55f, min(bounds.height() * 0.62f, standingPx() * 3.1f))
        vy = -sqrt(2f * g * desiredApex)
        val flightTime = (2f * abs(vy) / g).coerceIn(0.28f, 0.9f)
        val maxVx = 560f * density
        vx = ((tx - x) / (flightTime * 0.65f)).coerceIn(-maxVx, maxVx)
        facingRight = tx >= x
        airPouncing = true
        airFromWall = false
        hardThrow = false
        enter(State.AIRBORNE, now)
    }

    private fun airStep(dt: Float, now: Long, toy: ToyTarget?) {
        vy += GRAVITY_DP * density * dt
        vx *= (1f - AIR_DRAG * dt).coerceAtLeast(0f)
        x += vx * dt
        y += vy * dt

        val anim = clip.anim
        val box = sprites.box(anim)
        val s = scaleFor(anim)
        val w = box.width() * s
        val h = box.height() * s
        val offset = leftOffset(anim, box, facingRight)
        val minX = bounds.left - offset
        val maxX = bounds.right - offset - w

        // Interacción en el aire con juguetes elevados (pluma, mariposa, ovillo botando, láser).
        if (toy != null && now - lastToyHitTime > 420L) {
            val catCenterY = y - h * 0.55f
            val reach = max(w, h) * 0.62f + toy.radius
            if (hypot(toy.x - x, toy.y - catCenterY) <= reach) {
                lastToyHitTime = now
                onToyInteract?.invoke(x, catCenterY, facingRight, true)
            }
        }

        // Contacto con paredes laterales: si explora toda la pantalla y no es un lanzamiento violento, se agarra.
        val canGrabWall = exploreFullScreen &&
            !hardThrow &&
            plan != Plan.PET_AFTER_LAND &&
            y < bounds.bottom - standingPx() * 0.85f &&
            (airFromWall || abs(vx) < WALL_GRAB_AIR_SPEED_DP * density)

        if (x <= minX) {
            if (canGrabWall && vx < -30f * density) {
                grabSurface(CatSurface.LEFT_WALL, now)
                return
            }
            x = minX
            vx = abs(vx) * BOUNCE
        } else if (x >= maxX) {
            if (canGrabWall && vx > 30f * density) {
                grabSurface(CatSurface.RIGHT_WALL, now)
                return
            }
            x = maxX
            vx = -abs(vx) * BOUNCE
        }
        if (abs(vx) > 40f * density) facingRight = vx > 0

        val minY = bounds.top + h
        if (y <= minY) {
            if (exploreFullScreen && !hardThrow && plan != Plan.PET_AFTER_LAND && vy < -80f * density && abs(vy) < WALL_GRAB_AIR_SPEED_DP * density) {
                grabSurface(CatSurface.CEILING, now)
                return
            }
            y = minY
            if (vy < 0) vy = 0f
        }
        if (y >= bounds.bottom) {
            y = bounds.bottom.toFloat()
            land(now)
            return
        }
        if (!airPouncing || !sprites.hasExtra) {
            clip = if (vy < 0) Clips.RISING else Clips.FALLING
        }
    }

    private fun grabSurface(targetSurface: CatSurface, now: Long) {
        vx = 0f
        vy = 0f
        airPouncing = false
        airFromWall = false
        hardThrow = false
        plan = Plan.NONE
        val jumpH = sprites.box(Anim.JUMP).height() * baseScale
        when (targetSurface) {
            CatSurface.LEFT_WALL -> {
                surface = CatSurface.LEFT_WALL
                x = bounds.left.toFloat()
                y = clampWallTarget(y - jumpH / 2f)
                wallClimbingUp = true
                enter(State.WALL_IDLE, now)
            }
            CatSurface.RIGHT_WALL -> {
                surface = CatSurface.RIGHT_WALL
                x = bounds.right.toFloat()
                y = clampWallTarget(y - jumpH / 2f)
                wallClimbingUp = true
                enter(State.WALL_IDLE, now)
            }
            CatSurface.CEILING -> {
                surface = CatSurface.CEILING
                ceilingSteps = 0
                x = clampFloorTarget(x)
                y = bounds.top.toFloat()
                enter(State.CEILING_IDLE, now)
            }
            CatSurface.FLOOR -> {
                surface = CatSurface.FLOOR
                y = bounds.bottom.toFloat()
                enter(State.LANDING, now)
            }
        }
    }

    private fun land(now: Long) {
        val wasHardThrow = hardThrow
        vx = 0f
        vy = 0f
        airPouncing = false
        airFromWall = false
        hardThrow = false
        surface = CatSurface.FLOOR

        when {
            plan == Plan.PET_AFTER_LAND -> {
                plan = Plan.NONE
                pettingHead = false
                enter(State.PETTED, now)
                stateEnd = now + rnd(1_800, 2_800)
                heartsOverlay.spawn(x, y - standingPx(), bounds)
            }
            plan == Plan.SLEEP -> {
                goToSleep(now)
            }
            wasHardThrow && sprites.hasExtra -> {
                plan = Plan.NONE
                enter(State.SCARED, now)
            }
            else -> {
                plan = Plan.NONE
                enter(State.LANDING, now)
            }
        }
    }

    // ---------------------------------------------------------------------------------
    // Interacción con juguetes
    // ---------------------------------------------------------------------------------

    private fun handleToyBehavior(toy: ToyTarget, now: Long, force: Boolean = false) {
        if (state == State.DRAGGED || state == State.PETTED || state == State.AIRBORNE ||
            state == State.LANDING || state == State.SCARED || state == State.CEILING_DROP ||
            state == State.SLEEP || state == State.CROUCH || state == State.POUNCE_STRIKE
        ) {
            return
        }
        if (!force && now - lastToyDecisionTime < 220L) return
        lastToyDecisionTime = now

        // Si está en el techo, se suelta para ir a jugar.
        if (surface == CatSurface.CEILING) {
            plan = Plan.NONE
            enter(State.CEILING_DROP, now)
            return
        }

        val standH = standingPx()
        val nearLeftWall = toy.x - bounds.left < 92f * density
        val nearRightWall = bounds.right - toy.x < 92f * density
        val heightAboveFloor = bounds.bottom - toy.y

        // En una pared: si es el láser y está en esa misma pared, lo persigue trepando; si no, salta hacia él.
        if (surface == CatSurface.LEFT_WALL || surface == CatSurface.RIGHT_WALL) {
            val onSameWall = toy.type == ToyType.LASER && exploreFullScreen &&
                ((surface == CatSurface.LEFT_WALL && nearLeftWall) ||
                    (surface == CatSurface.RIGHT_WALL && nearRightWall))
            if (onSameWall && heightAboveFloor > standH * 0.7f) {
                val dy = abs(toy.y - y)
                if (dy > 26f * density) {
                    plan = Plan.NONE
                    startWallClimb(toy.y, now)
                } else if (now - lastToyHitTime > 650L) {
                    lastToyHitTime = now
                    onToyInteract?.invoke(x, y, surface == CatSurface.RIGHT_WALL, false)
                    enter(State.WALL_IDLE, now)
                }
            } else {
                jumpFromWall(now, targetXHint = toy.x)
            }
            return
        }

        // En el suelo:
        facingRight = toy.x >= x
        val dx = toy.x - x
        val absDx = abs(dx)

        when (toy.type) {
            ToyType.LASER -> {
                // Si el láser está alto y pegado a una pared (con exploración activa), trepa por ella.
                if (exploreFullScreen && heightAboveFloor > standH * 1.25f && (nearLeftWall || nearRightWall)) {
                    val (lo, hi) = floorWalkLimits()
                    plan = if (nearLeftWall) Plan.CLIMB_LEFT else Plan.CLIMB_RIGHT
                    startFloorWalk(if (nearLeftWall) lo else hi, run = true, now = now)
                    return
                }
                when {
                    absDx > 115f * density -> {
                        if (sprites.hasExtra && state != State.RUN && state != State.STALK && now - lastStalkTime > 4_000L && rng.nextFloat() < 0.35f) {
                            lastStalkTime = now
                            enter(State.STALK, now)
                        } else if (state != State.RUN || abs(targetX - toy.x) > 36f * density) {
                            plan = Plan.NONE
                            startFloorWalk(toy.x, run = true, now = now)
                        }
                    }
                    absDx > 36f * density || heightAboveFloor > standH * 0.8f -> {
                        if (force || state != State.STALK) {
                            toyPounceX = toy.x
                            toyPounceY = toy.y
                            plan = Plan.POUNCE_TOY
                            enter(State.CROUCH, now)
                        }
                    }
                    else -> {
                        if (now - lastToyHitTime > 550L) {
                            lastToyHitTime = now
                            onToyInteract?.invoke(x, y - standH * 0.4f, facingRight, false)
                            plan = Plan.NONE
                            enter(if (sprites.hasExtra) State.POUNCE_STRIKE else State.PLAY, now)
                        }
                    }
                }
            }

            ToyType.YARN -> {
                val closeRange = 48f * density + toy.radius
                when {
                    absDx > closeRange -> {
                        if (sprites.hasExtra && absDx in (100f * density)..(220f * density) &&
                            abs(toy.vx) < 40f * density && state != State.RUN && state != State.STALK &&
                            now - lastStalkTime > 4_500L && rng.nextFloat() < 0.35f
                        ) {
                            lastStalkTime = now
                            enter(State.STALK, now)
                        } else {
                            val run = absDx > 95f * density || abs(toy.vx) > 60f * density
                            if ((state != State.RUN && state != State.WALK) || abs(targetX - toy.x) > 28f * density) {
                                plan = Plan.NONE
                                startFloorWalk(toy.x, run = run, now = now)
                            }
                        }
                    }
                    heightAboveFloor > standH * 0.85f -> {
                        toyPounceX = toy.x
                        toyPounceY = toy.y
                        plan = Plan.POUNCE_TOY
                        enter(State.CROUCH, now)
                    }
                    else -> {
                        if (now - lastToyHitTime > 650L) {
                            lastToyHitTime = now
                            onToyInteract?.invoke(x, y - standH * 0.35f, facingRight, false)
                            plan = Plan.NONE
                            enter(State.PLAY, now)
                            stateEnd = now + 750L
                        }
                    }
                }
            }

            ToyType.FEATHER -> {
                when {
                    absDx > 92f * density -> {
                        if (state != State.RUN || abs(targetX - toy.x) > 36f * density) {
                            plan = Plan.NONE
                            startFloorWalk(toy.x, run = true, now = now)
                        }
                    }
                    heightAboveFloor <= standH * 0.82f -> {
                        if (now - lastToyHitTime > 550L) {
                            lastToyHitTime = now
                            onToyInteract?.invoke(x, y - standH * 0.5f, facingRight, false)
                            plan = Plan.NONE
                            enter(State.PLAY, now)
                            stateEnd = now + 800L
                        }
                    }
                    heightAboveFloor < standH * 3.5f -> {
                        if (force || now - lastToyHitTime > 850L) {
                            toyPounceX = toy.x
                            toyPounceY = toy.y
                            plan = Plan.POUNCE_TOY
                            enter(State.CROUCH, now)
                        } else if (state != State.STALK) {
                            enter(State.STALK, now)
                        }
                    }
                    else -> {
                        // Pluma muy alta: la mira desde abajo levantando la cabeza.
                        if (state != State.SIT || clip !== Clips.WATCH_UP) {
                            plan = Plan.NONE
                            enter(State.SIT, now)
                            clip = Clips.WATCH_UP
                            stateEnd = now + 1_100L
                        }
                    }
                }
            }

            ToyType.BUTTERFLY -> {
                when {
                    absDx > 110f * density -> {
                        if (sprites.hasExtra && state != State.RUN && state != State.STALK &&
                            now - lastStalkTime > 4_000L && rng.nextFloat() < 0.45f
                        ) {
                            lastStalkTime = now
                            enter(State.STALK, now)
                        } else if (state != State.RUN || abs(targetX - toy.x) > 45f * density) {
                            plan = Plan.NONE
                            startFloorWalk(toy.x, run = absDx > 150f * density, now = now)
                        }
                    }
                    heightAboveFloor < standH * 3.3f -> {
                        if (force && state == State.STALK) {
                            toyPounceX = toy.x
                            toyPounceY = toy.y
                            plan = Plan.POUNCE_TOY
                            enter(State.CROUCH, now)
                        } else if (now - lastToyHitTime > 1_200L && state != State.STALK) {
                            if (rng.nextFloat() < 0.45f) {
                                lastStalkTime = now
                                enter(State.STALK, now)
                            } else {
                                toyPounceX = toy.x
                                toyPounceY = toy.y
                                plan = Plan.POUNCE_TOY
                                enter(State.CROUCH, now)
                            }
                        } else if (state != State.SIT) {
                            enter(State.SIT, now)
                            clip = Clips.WATCH_UP
                            stateEnd = now + 900L
                        }
                    }
                    else -> {
                        if (state != State.SIT || clip !== Clips.WATCH_UP) {
                            enter(State.SIT, now)
                            clip = Clips.WATCH_UP
                            stateEnd = now + 1_200L
                        }
                    }
                }
            }
        }
    }

    private fun updateEnergy(seconds: Float) {
        val rate = when (state) {
            State.SLEEP -> -SLEEP_RECOVERY_PER_S
            State.RUN -> 0.012f
            State.PLAY, State.POUNCE_STRIKE -> 0.010f
            State.WALL_CLIMB, State.CEILING_MOVE -> 0.008f
            State.AIRBORNE, State.CROUCH, State.LANDING -> 0.006f
            State.WALK, State.STALK -> 0.004f
            State.DRAGGED, State.WALL_IDLE, State.CEILING_IDLE, State.CEILING_DROP -> 0.002f
            State.IDLE, State.STRETCH, State.YAWN, State.SCARED, State.MEOW -> 0.0015f
            State.SIT, State.PETTED -> 0.0005f
        }
        val nightFactor = if (rate > 0 && isNight()) 2f else 1f
        energy = (energy - rate * nightFactor * seconds).coerceIn(0f, 1f)
    }

    // ---------------------------------------------------------------------------------
    // Gestos: toques, caricias y arrastre/lanzamiento
    // ---------------------------------------------------------------------------------

    private fun onTouch(event: MotionEvent): Boolean {
        val now = SystemClock.uptimeMillis()
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                velocityTracker?.recycle()
                velocityTracker = VelocityTracker.obtain()
                trackVelocity(event)
                downRawX = event.rawX
                downRawY = event.rawY
                lastMoveX = event.rawX
                lastMoveY = event.rawY
                lastMoveTime = now
                downTime = now
                touchMode = TouchMode.NONE
                if (now - lastPetStrokeEnd > PET_CONTINUITY_MS) {
                    petAccumMs = 0L
                }
                petFellAsleep = false
                pettingHead = false

                // Punto de agarre basado en la caja visual actual (evita saltos si se coge de una pared/techo).
                val visualX = params.x + params.width / 2f
                val visualY = (params.y + params.height).toFloat()
                grabDx = visualX - event.rawX
                grabDy = visualY - event.rawY

                handler.removeCallbacks(longPressRunnable)
                handler.postDelayed(longPressRunnable, LONG_PRESS_MS)
            }

            MotionEvent.ACTION_MOVE -> {
                trackVelocity(event)
                if (touchMode == TouchMode.NONE) {
                    val dist = hypot(event.rawX - downRawX, event.rawY - downRawY)
                    if (dist > touchSlop) {
                        handler.removeCallbacks(longPressRunnable)
                    }
                    val decideDist = max(touchSlop, DECIDE_DIST_DP * density)
                    if (dist >= decideDist) {
                        val tracker = velocityTracker
                        tracker?.computeCurrentVelocity(1000)
                        val instSpeedDp = hypot(tracker?.xVelocity ?: 0f, tracker?.yVelocity ?: 0f) / density
                        val dtSec = max((now - downTime) / 1000f, 0.02f)
                        val avgSpeedDp = (dist / density) / dtSec
                        val fastSwipe = avgSpeedDp >= FAST_DRAG_SPEED_DP || instSpeedDp >= FAST_DRAG_SPEED_DP * 1.3f

                        if (fastSwipe || state == State.AIRBORNE) {
                            startDrag(now, lift = false)
                        } else {
                            startPetting(event.rawX, now)
                        }
                    }
                }

                when (touchMode) {
                    TouchMode.DRAGGING -> {
                        x = event.rawX + grabDx
                        y = event.rawY + grabDy
                        if (abs(event.rawX - downRawX) > touchSlop) facingRight = event.rawX >= downRawX
                        render(now)
                    }
                    TouchMode.PETTING -> {
                        handlePetMove(event.rawX, event.rawY, now)
                    }
                    TouchMode.NONE -> Unit
                }
                lastMoveX = event.rawX
                lastMoveY = event.rawY
                lastMoveTime = now
            }

            MotionEvent.ACTION_UP -> {
                handler.removeCallbacks(longPressRunnable)
                trackVelocity(event)
                when (touchMode) {
                    TouchMode.DRAGGING -> {
                        val tracker = velocityTracker
                        tracker?.computeCurrentVelocity(1000)
                        release(tracker?.xVelocity ?: 0f, tracker?.yVelocity ?: 0f, now)
                    }
                    TouchMode.PETTING -> {
                        touchMode = TouchMode.NONE
                        lastPetStrokeEnd = now
                        if (state == State.PETTED) {
                            stateEnd = now + rnd(1_600, 2_400)
                            scheduleNext(now)
                        }
                    }
                    TouchMode.NONE -> {
                        if (now - downTime < LONG_PRESS_MS) {
                            view.performClick()
                            onTapUp(now)
                        }
                    }
                }
                velocityTracker?.recycle()
                velocityTracker = null
            }

            MotionEvent.ACTION_CANCEL -> {
                handler.removeCallbacks(longPressRunnable)
                if (touchMode == TouchMode.DRAGGING) {
                    release(0f, 0f, now)
                } else {
                    touchMode = TouchMode.NONE
                    if (state == State.PETTED) {
                        stateEnd = now + 1_200L
                        scheduleNext(now)
                    }
                }
                velocityTracker?.recycle()
                velocityTracker = null
            }
        }
        return true
    }

    /** La ventana se mueve bajo el dedo, así que la velocidad se mide en coordenadas de pantalla. */
    private fun trackVelocity(event: MotionEvent) {
        val tracker = velocityTracker ?: return
        val copy = MotionEvent.obtain(event)
        copy.setLocation(event.rawX, event.rawY)
        tracker.addMovement(copy)
        copy.recycle()
    }

    private fun startPetting(rawX: Float, now: Long) {
        touchMode = TouchMode.PETTING
        handler.removeCallbacks(longPressRunnable)
        handler.removeCallbacks(singleTapRunnable)
        singleTapPending = false
        if (now - lastPetStrokeEnd > PET_CONTINUITY_MS) {
            petAccumMs = 0L
        }
        petFellAsleep = false

        // Si lo acaricias en una pared o en el techo, primero baja al suelo.
        if (surface != CatSurface.FLOOR) {
            plan = Plan.PET_AFTER_LAND
            val nudgeVx = when (surface) {
                CatSurface.LEFT_WALL -> 75f * density
                CatSurface.RIGHT_WALL -> -75f * density
                else -> 0f
            }
            detachToAirborne(now, pushVx = nudgeVx, pushVy = 20f * density)
            render(now)
            scheduleNext(now)
            return
        }

        if (state == State.SLEEP) {
            lastHeartTime = now
            heartsOverlay.spawn(params.x + params.width / 2f, params.y.toFloat(), bounds)
            return
        }

        plan = Plan.NONE
        vx = 0f
        vy = 0f
        pettingHead = isOverHead(rawX)
        enter(State.PETTED, now)
        lastHeartTime = now
        heartsOverlay.spawn(params.x + params.width / 2f, params.y.toFloat(), bounds)
        render(now)
        scheduleNext(now)
    }

    private fun handlePetMove(rawX: Float, rawY: Float, now: Long) {
        if (surface != CatSurface.FLOOR || state == State.AIRBORNE || petFellAsleep) return

        // Margen generoso alrededor del gato para que sea cómodo acariciar en móvil y tableta.
        val pad = 26f * density
        val inside = rawX >= params.x - pad &&
            rawX <= params.x + params.width + pad &&
            rawY >= params.y - pad &&
            rawY <= params.y + params.height + pad
        if (!inside) return

        val stepDist = hypot(rawX - lastMoveX, rawY - lastMoveY)
        if (stepDist < 1.2f * density) return

        val dtMs = (now - lastMoveTime).coerceIn(0L, 120L)
        petAccumMs += dtMs

        if (state != State.SLEEP) {
            val headNow = isOverHead(rawX)
            if (headNow != pettingHead) {
                pettingHead = headNow
                clip = selectPetClip()
                clipStart = now
            }
            if (petAccumMs >= PET_TO_SLEEP_MS) {
                petFellAsleep = true
                plan = Plan.NONE
                enter(State.SLEEP, now)
                heartsOverlay.spawn(params.x + params.width / 2f, params.y.toFloat(), bounds)
                render(now)
                scheduleNext(now)
                return
            }
        }

        if (now - lastHeartTime >= HEART_INTERVAL_MS) {
            lastHeartTime = now
            heartsOverlay.spawn(params.x + params.width / 2f, params.y.toFloat(), bounds)
        }
        render(now)
    }

    /** Tercio delantero del sprite (según hacia dónde mire) = cabeza. */
    private fun isOverHead(rawX: Float): Boolean {
        val localX = rawX - params.x
        return if (facingRight) {
            localX >= params.width * (2f / 3f)
        } else {
            localX <= params.width * (1f / 3f)
        }
    }

    private fun startDrag(now: Long, lift: Boolean) {
        if (touchMode == TouchMode.DRAGGING) return
        touchMode = TouchMode.DRAGGING
        handler.removeCallbacks(singleTapRunnable)
        singleTapPending = false
        plan = Plan.NONE
        vx = 0f
        vy = 0f
        airPouncing = false
        airFromWall = false
        hardThrow = false

        // Al cogerlo desde cualquier superficie, pasa a coordenadas libres bajo el dedo.
        surface = CatSurface.FLOOR
        x = lastMoveX + grabDx
        y = lastMoveY + grabDy
        if (lift) {
            y -= 14f * density
            grabDy -= 14f * density
        }
        enter(State.DRAGGED, now)
        render(now)
        scheduleNext(now)
    }

    /**
     * Al soltarlo: si queda pegado a una pared o al techo (y la exploración completa está activa),
     * se agarra a esa superficie; si se suelta en medio o se lanza, cae con gravedad.
     */
    private fun release(velX: Float, velY: Float, now: Long) {
        touchMode = TouchMode.NONE
        val maxV = MAX_THROW_DP * density
        vx = velX.coerceIn(-maxV, maxV)
        vy = velY.coerceIn(-maxV, maxV)
        val throwSpeed = hypot(vx, vy)
        hardThrow = throwSpeed > HARD_THROW_DP * density

        if (exploreFullScreen && throwSpeed < WALL_GRAB_RELEASE_SPEED_DP * density) {
            val grabMargin = GRAB_SURFACE_MARGIN_DP * density
            val nearLeft = params.x <= bounds.left + grabMargin && vx <= 120f * density
            val nearRight = params.x + params.width >= bounds.right - grabMargin && vx >= -120f * density
            val nearTop = params.y <= bounds.top + grabMargin && vy <= 120f * density
            when {
                nearLeft -> {
                    grabSurface(CatSurface.LEFT_WALL, now)
                    lastTick = now
                    render(now)
                    scheduleNext(now)
                    return
                }
                nearRight -> {
                    grabSurface(CatSurface.RIGHT_WALL, now)
                    lastTick = now
                    render(now)
                    scheduleNext(now)
                    return
                }
                nearTop -> {
                    grabSurface(CatSurface.CEILING, now)
                    lastTick = now
                    render(now)
                    scheduleNext(now)
                    return
                }
            }
        }

        surface = CatSurface.FLOOR
        airPouncing = false
        airFromWall = false
        enter(State.AIRBORNE, now)
        lastTick = now
        render(now)
        scheduleNext(now)
    }

    private fun onTapUp(now: Long) {
        if (now - lastTapBurstTime <= RAPID_TAP_WINDOW_MS) {
            tapBurstCount++
        } else {
            tapBurstCount = 1
        }
        lastTapBurstTime = now

        if (singleTapPending && now - lastTapUp <= doubleTapTimeout) {
            handler.removeCallbacks(singleTapRunnable)
            singleTapPending = false
            onDoubleTap(now)
        } else {
            singleTapPending = true
            lastTapUp = now
            handler.postDelayed(singleTapRunnable, doubleTapTimeout)
        }
    }

    /** Toque: se pone contento y juega, o se estira. Si lo tocas dos veces seguidas, maúlla. */
    private fun onSingleTap() {
        val now = SystemClock.uptimeMillis()
        when (state) {
            State.SLEEP -> wakeUp(now)
            State.AIRBORNE, State.DRAGGED, State.CROUCH, State.LANDING, State.CEILING_DROP -> return
            else -> {
                if (surface != CatSurface.FLOOR) {
                    if (surface == CatSurface.CEILING) enter(State.CEILING_DROP, now)
                    else jumpFromWall(now)
                } else {
                    plan = Plan.NONE
                    energy = (energy + 0.03f).coerceAtMost(1f)
                    if (sprites.hasExtra && tapBurstCount >= 2) {
                        tapBurstCount = 0
                        enter(State.MEOW, now)
                    } else {
                        enter(if (rng.nextFloat() < 0.6f) State.PLAY else State.STRETCH, now)
                    }
                }
            }
        }
        render(now)
        scheduleNext(now)
    }

    /** Doble toque: salta (o maúlla si sigues tocándolo sin parar). Sentado se duerme; dormido despierta. */
    private fun onDoubleTap(now: Long) {
        when (state) {
            State.SLEEP -> wakeUp(now)
            State.AIRBORNE, State.DRAGGED, State.CROUCH, State.LANDING, State.CEILING_DROP -> return
            else -> {
                if (surface != CatSurface.FLOOR) {
                    if (surface == CatSurface.CEILING) enter(State.CEILING_DROP, now)
                    else jumpFromWall(now)
                } else if (sprites.hasExtra && (tapBurstCount >= 3 || state == State.PLAY || state == State.STRETCH)) {
                    tapBurstCount = 0
                    plan = Plan.NONE
                    enter(State.MEOW, now)
                } else if (state == State.SIT) {
                    plan = Plan.NONE
                    if (sprites.hasExtra) {
                        plan = Plan.YAWN_THEN_SLEEP
                        enter(State.YAWN, now)
                    } else {
                        enter(State.SLEEP, now)
                    }
                } else {
                    plan = Plan.NONE
                    startJump(forward = state == State.WALK || state == State.RUN, now = now)
                }
            }
        }
        render(now)
        scheduleNext(now)
    }

    // ---------------------------------------------------------------------------------
    // Dibujo y ventana
    // ---------------------------------------------------------------------------------

    private fun render(now: Long) {
        val rate = if (state == State.WALK || state == State.RUN || state == State.WALL_CLIMB || state == State.CEILING_MOVE) {
            speedFactor
        } else {
            1f
        }
        val elapsed = ((now - clipStart) * rate).toLong()
        val anim = clip.anim
        val box = sprites.box(anim)
        val s = scaleFor(anim)
        val rawW = max(1, ceil(box.width() * s).toInt())
        val rawH = max(1, ceil(box.height() * s).toInt())

        val w: Int
        val h: Int
        val left: Int
        val top: Int
        val flipX: Boolean
        val flipY: Boolean
        val rotDeg: Float

        when (surface) {
            CatSurface.FLOOR -> {
                w = rawW
                h = rawH
                val offset = leftOffset(anim, box, facingRight)
                val minX = bounds.left - offset
                val maxX = bounds.right - offset - w
                x = if (maxX >= minX) x.coerceIn(minX, maxX) else (minX + maxX) / 2f
                val minY = (bounds.top + h).toFloat()
                val maxY = bounds.bottom.toFloat()
                y = if (isGrounded()) maxY else if (maxY >= minY) y.coerceIn(minY, maxY) else maxY
                left = (x + offset).roundToInt()
                top = y.roundToInt() - h
                flipX = !facingRight
                flipY = false
                rotDeg = 0f
            }

            CatSurface.CEILING -> {
                w = rawW
                h = rawH
                val offset = leftOffset(anim, box, facingRight)
                val minX = bounds.left - offset
                val maxX = bounds.right - offset - w
                x = if (maxX >= minX) x.coerceIn(minX, maxX) else (minX + maxX) / 2f
                y = bounds.top.toFloat()
                left = (x + offset).roundToInt()
                top = bounds.top
                flipX = !facingRight
                // Con hoja 2 el sprite ya cuelga boca abajo; sin ella volteamos verticalmente.
                flipY = !(anim == Anim.HANG && sprites.hasExtra)
                rotDeg = 0f
            }

            CatSurface.RIGHT_WALL -> {
                val direct = anim == Anim.CLIMB && sprites.hasExtra
                if (direct) {
                    w = rawW
                    h = rawH
                    flipX = false
                    flipY = false
                    rotDeg = 0f
                } else {
                    w = rawH
                    h = rawW
                    flipX = !wallClimbingUp
                    flipY = false
                    rotDeg = -90f
                }
                x = bounds.right.toFloat()
                val minY = bounds.top + h / 2f
                val maxY = bounds.bottom - h / 2f
                y = if (maxY >= minY) y.coerceIn(minY, maxY) else bounds.exactCenterY()
                left = bounds.right - w
                top = (y - h / 2f).roundToInt()
            }

            CatSurface.LEFT_WALL -> {
                val direct = anim == Anim.CLIMB && sprites.hasExtra
                if (direct) {
                    w = rawW
                    h = rawH
                    flipX = true
                    flipY = false
                    rotDeg = 0f
                } else {
                    w = rawH
                    h = rawW
                    flipX = wallClimbingUp
                    flipY = false
                    rotDeg = 90f
                }
                x = bounds.left.toFloat()
                val minY = bounds.top + h / 2f
                val maxY = bounds.bottom - h / 2f
                y = if (maxY >= minY) y.coerceIn(minY, maxY) else bounds.exactCenterY()
                left = bounds.left
                top = (y - h / 2f).roundToInt()
            }
        }

        view.show(sprites.frame(anim, clip.frameAt(elapsed)), flipX = flipX, flipY = flipY, rotationDeg = rotDeg)

        if (params.x != left || params.y != top || params.width != w || params.height != h) {
            params.x = left
            params.y = top
            params.width = w
            params.height = h
            if (attached) {
                try {
                    windowManager.updateViewLayout(view, params)
                } catch (_: RuntimeException) {
                    destroy()
                    onWindowLost()
                }
            }
        }
    }

    private fun scaleFor(anim: Anim): Float = baseScale * sprites.scaleMultiplier(anim)

    private fun standingPx(): Float = sprites.standingHeight * baseScale

    /** Distancia desde el anclaje horizontal hasta el borde izquierdo de la ventana. */
    private fun leftOffset(anim: Anim, box: Rect, right: Boolean): Float {
        val anchor = sprites.anchorX(anim)
        val s = scaleFor(anim)
        return if (right) (box.left - anchor) * s else (anchor - box.right) * s
    }

    private fun floorWalkLimits(): Pair<Float, Float> {
        val margin = sprites.maxHalfWidth * baseScale
        val lo = bounds.left + margin
        val hi = bounds.right - margin
        return if (hi > lo) lo to hi else bounds.exactCenterX().let { it to it }
    }

    private fun wallLimits(): Pair<Float, Float> {
        val halfH = if (sprites.hasExtra) {
            sprites.box(Anim.CLIMB).height() * scaleFor(Anim.CLIMB) / 2f
        } else {
            sprites.box(Anim.WALK).width() * baseScale / 2f
        }
        val lo = bounds.top + halfH
        val hi = bounds.bottom - halfH
        return if (hi > lo) lo to hi else bounds.exactCenterY().let { it to it }
    }

    private fun clampFloorTarget(target: Float): Float {
        val (lo, hi) = floorWalkLimits()
        return target.coerceIn(lo, hi)
    }

    private fun clampWallTarget(target: Float): Float {
        val (lo, hi) = wallLimits()
        return target.coerceIn(lo, hi)
    }

    private fun isNearFloorEdge(): Boolean {
        val (lo, hi) = floorWalkLimits()
        return (x - lo) < 64f * density || (hi - x) < 64f * density
    }

    private fun pickFloorTarget(minDp: Float, maxDp: Float): Float {
        val (lo, hi) = floorWalkLimits()
        val distance = (minDp + rng.nextFloat() * (maxDp - minDp)) * density * sizeFactor
        val roomRight = hi - x
        val roomLeft = x - lo
        val goRight = when {
            roomRight < distance && roomLeft >= distance -> false
            roomLeft < distance && roomRight >= distance -> true
            else -> if (roomRight < distance && roomLeft < distance) roomRight > roomLeft else rng.nextBoolean()
        }
        return clampFloorTarget(if (goRight) x + distance else x - distance)
    }

    /**
     * Zona utilizable: pantalla completa menos barras del sistema (incluida barra lateral
     * en móviles en horizontal y barra de tareas en tabletas), recorte de cámara y, cuando
     * el sistema lo informa a las ventanas superpuestas, el teclado en pantalla.
     */
    private fun computeBounds(): Rect {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val metrics = windowManager.currentWindowMetrics
            val winInsets = metrics.windowInsets
            val sys = winInsets.getInsetsIgnoringVisibility(
                WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()
            )
            val imeBottom = max(winInsets.getInsets(WindowInsets.Type.ime()).bottom, lastImeBottom)
            val b = metrics.bounds
            val top = b.top + sys.top
            val normalBottom = b.bottom - sys.bottom
            val imeAdjusted = min(normalBottom, b.bottom - imeBottom)
            val bottom = if (imeAdjusted - top >= 90f * density) imeAdjusted else normalBottom
            return Rect(b.left + sys.left, top, b.right - sys.right, bottom)
        }

        val realDm = DisplayMetrics()
        val usableDm = DisplayMetrics()
        @Suppress("DEPRECATION")
        val display = windowManager.defaultDisplay
        @Suppress("DEPRECATION")
        display.getRealMetrics(realDm)
        @Suppress("DEPRECATION")
        display.getMetrics(usableDm)

        var insetLeft = 0
        var insetTop = dimenByName("status_bar_height")
        var insetRight = 0
        var insetBottom = 0

        val rootInsets = if (attached) view.rootWindowInsets else null
        if (rootInsets != null) {
            @Suppress("DEPRECATION")
            insetLeft = max(insetLeft, rootInsets.systemWindowInsetLeft)
            @Suppress("DEPRECATION")
            insetTop = max(insetTop, rootInsets.systemWindowInsetTop)
            @Suppress("DEPRECATION")
            insetRight = max(insetRight, rootInsets.systemWindowInsetRight)
            @Suppress("DEPRECATION")
            insetBottom = max(insetBottom, rootInsets.systemWindowInsetBottom)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                rootInsets.displayCutout?.let { cut ->
                    insetLeft = max(insetLeft, cut.safeInsetLeft)
                    insetTop = max(insetTop, cut.safeInsetTop)
                    insetRight = max(insetRight, cut.safeInsetRight)
                    insetBottom = max(insetBottom, cut.safeInsetBottom)
                }
            }
        }

        // Respaldo fiable en Android 8–10: en móviles en horizontal la barra de navegación está a un lado.
        val res = context.resources
        val isPhone = res.configuration.smallestScreenWidthDp < 600
        val isLandscape = res.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE ||
            realDm.widthPixels > realDm.heightPixels
        if (isPhone && isLandscape) {
            val sideNav = max(realDm.widthPixels - usableDm.widthPixels, dimenByName("navigation_bar_width"))
            @Suppress("DEPRECATION")
            when (display.rotation) {
                Surface.ROTATION_270 -> insetLeft = max(insetLeft, sideNav)
                else -> insetRight = max(insetRight, sideNav)
            }
        } else {
            val navFallback = dimenByName(if (isLandscape) "navigation_bar_height_landscape" else "navigation_bar_height")
            val diffH = max(0, realDm.heightPixels - usableDm.heightPixels)
            insetBottom = max(insetBottom, if (diffH > 0) diffH else navFallback)
        }

        return Rect(
            insetLeft,
            insetTop,
            (realDm.widthPixels - insetRight).coerceAtLeast(insetLeft + 1),
            (realDm.heightPixels - insetBottom).coerceAtLeast(insetTop + 1),
        )
    }

    @SuppressLint("DiscouragedApi", "InternalInsetResource")
    private fun dimenByName(name: String): Int {
        val res = context.resources
        val id = res.getIdentifier(name, "dimen", "android")
        return if (id > 0) res.getDimensionPixelSize(id) else 0
    }

    // ---------------------------------------------------------------------------------
    // Utilidades
    // ---------------------------------------------------------------------------------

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

    private fun lerp(a: Float, b: Float, t: Float) = if (b > a) a + (b - a) * t else (a + b) / 2f

    private fun isNight(): Boolean {
        val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        return hour >= 23 || hour < 7
    }

    private companion object {
        const val WALK_DP = 55f
        const val RUN_DP = 170f
        const val CLIMB_UP_DP = 46f
        const val CLIMB_DOWN_DP = 52f
        const val CEILING_DP = 42f
        const val HOP_DP = 150f
        const val GRAVITY_DP = 2600f
        const val MAX_THROW_DP = 2400f
        const val HARD_THROW_DP = 1350f
        const val WALL_GRAB_RELEASE_SPEED_DP = 520f
        const val WALL_GRAB_AIR_SPEED_DP = 820f
        const val GRAB_SURFACE_MARGIN_DP = 28f
        const val JUMP_HEIGHT = 0.8f
        const val BOUNCE = 0.45f
        const val AIR_DRAG = 0.6f
        const val MOVE_FRAME_MS = 33L
        const val MIN_WALK_DP = 100f
        const val MAX_WALK_DP = 420f
        const val MIN_RUN_DP = 220f
        const val MAX_RUN_DP = 760f
        const val TIRED = 0.22f
        const val SLEEP_RECOVERY_PER_S = 0.012f
        const val MIN_SLEEP_MS = 30_000L

        // Gestos de caricias frente a arrastre (independientes de densidad)
        const val LONG_PRESS_MS = 400L
        const val DECIDE_DIST_DP = 11f
        const val FAST_DRAG_SPEED_DP = 360f
        const val PET_TO_SLEEP_MS = 3_500L
        const val PET_CONTINUITY_MS = 1_800L
        const val HEART_INTERVAL_MS = 300L
        const val RAPID_TAP_WINDOW_MS = 1_600L
    }
}
