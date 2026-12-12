package com.catapk.michi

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
 * El "cerebro" del gato: decide qué hace, lo mueve con una física sencilla,
 * gestiona los toques y coloca la ventana flotante.
 *
 * Coordenadas: todo está en píxeles de pantalla. [x] es el centro horizontal del
 * gato (el centro de la celda del sprite) e [y] es la línea de sus pies.
 *
 * Batería: solo se pide un fotograma por vsync mientras el gato se mueve (andar,
 * correr, saltar, caer). Cuando está quieto (sentado, durmiendo...) el bucle se
 * despierta únicamente cuando toca cambiar de fotograma, y con la pantalla apagada
 * se detiene por completo.
 */
class CatController(
    private val context: Context,
    private val windowManager: WindowManager,
    private val onWindowLost: () -> Unit,
) {
    private enum class State { IDLE, WALK, RUN, SIT, SLEEP, PLAY, STRETCH, CROUCH, AIRBORNE, LANDING, DRAGGED }
    private enum class Plan { NONE, SLEEP, JUMP }

    private val sprites = CatSprites.get(context)
    private val density = context.resources.displayMetrics.density
    private val handler = Handler(Looper.getMainLooper())
    private val choreographer = Choreographer.getInstance()
    private val rng = Random(SystemClock.uptimeMillis())

    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private val longPressTimeout = ViewConfiguration.getLongPressTimeout().toLong()
    private val doubleTapTimeout = ViewConfiguration.getDoubleTapTimeout().toLong()

    private val view = PetView(context, ::onTouch)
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

    private var attached = false
    private var paused = false
    private var pausedAt = 0L

    // Ajustes
    private var sizeFactor = 1f
    private var speedFactor = 1f
    private var scale = 1f // píxeles de pantalla por píxel del sprite

    // Mundo
    private val bounds = Rect() // zona visible: sin barra de estado ni barra de navegación
    private var x = 0f
    private var y = 0f
    private var vx = 0f
    private var vy = 0f
    private var facingRight = true

    // Comportamiento
    private var state = State.IDLE
    private var clip: Clip = Clips.IDLE
    private var clipStart = 0L
    private var stateStart = 0L
    private var stateEnd = Long.MAX_VALUE
    private var targetX = 0f
    private var plan = Plan.NONE
    private var jumpForward = true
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

    // Toques
    private var velocityTracker: VelocityTracker? = null
    private var downRawX = 0f
    private var downRawY = 0f
    private var downTime = 0L
    private var grabDx = 0f
    private var grabDy = 0f
    private var dragging = false
    private var singleTapPending = false
    private var lastTapUp = 0L
    private val longPressRunnable = Runnable { startDrag(SystemClock.uptimeMillis(), lift = true) }
    private val singleTapRunnable = Runnable {
        singleTapPending = false
        onSingleTap()
    }

    // ---------------------------------------------------------------------------------
    // Ciclo de vida
    // ---------------------------------------------------------------------------------

    fun start(sizePercent: Int, speedPercent: Int) {
        val now = SystemClock.uptimeMillis()
        bounds.set(computeBounds())
        setSettings(sizePercent, speedPercent)

        // Entrada: el gato cae desde la parte alta de la pantalla y aterriza.
        val margin = sprites.maxHalfWidth * scale
        x = lerp(bounds.left + margin, bounds.right - margin, 0.2f + rng.nextFloat() * 0.6f)
        y = bounds.top + sprites.box(Anim.JUMP).height() * scale + bounds.height() * 0.1f
        vx = 0f
        vy = 0f
        facingRight = rng.nextBoolean()
        enter(State.AIRBORNE, now)

        render(now)
        try {
            windowManager.addView(view, params)
            attached = true
        } catch (e: RuntimeException) {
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

    /** Pantalla apagada: el gato no gasta nada. */
    fun pause() {
        if (paused) return
        paused = true
        pausedAt = SystemClock.uptimeMillis()
        handler.removeCallbacks(tickRunnable)
        cancelFrame()
    }

    /** Pantalla encendida. Si has estado fuera un rato, Michi se ha echado una siesta. */
    fun resume() {
        if (!paused || !attached) return
        paused = false
        val now = SystemClock.uptimeMillis()
        val away = now - pausedAt
        if (away > 60_000 && state != State.DRAGGED) {
            energy = (energy + away / 1000f * SLEEP_RECOVERY_PER_S).coerceAtMost(1f)
            vx = 0f
            vy = 0f
            y = bounds.bottom.toFloat()
            plan = Plan.NONE
            enter(State.SLEEP, now)
        }
        lastTick = now
        refreshBounds()
        render(now)
        scheduleNext(now)
    }

    fun setSettings(sizePercent: Int, speedPercent: Int) {
        sizeFactor = sizePercent / 100f
        speedFactor = speedPercent / 100f
        scale = PetPrefs.BASE_HEIGHT_DP * density * sizeFactor / sprites.standingHeight
        if (attached) {
            val now = SystemClock.uptimeMillis()
            if (isGrounded()) y = bounds.bottom.toFloat()
            render(now)
            scheduleNext(now)
        }
    }

    /** Rotación o cambio de pantalla: recalcula los límites (con un pequeño retraso). */
    fun onScreenChanged() {
        handler.removeCallbacks(boundsRunnable)
        handler.postDelayed(boundsRunnable, 60)
        handler.postDelayed(boundsRunnable, 400)
    }

    private fun refreshBounds() {
        val newBounds = computeBounds()
        if (newBounds == bounds || newBounds.isEmpty) return
        // Mantiene la posición relativa en horizontal para que no "salte" al girar.
        val fraction = if (bounds.width() > 0) ((x - bounds.left) / bounds.width()).coerceIn(0f, 1f) else 0.5f
        bounds.set(newBounds)
        x = bounds.left + fraction * bounds.width()
        if (isGrounded()) y = bounds.bottom.toFloat()
        if (state == State.WALK || state == State.RUN) targetX = clampTarget(targetX)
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
        // Andar y correr van a ~30 fps (de sobra para un sprite); saltos y caídas a tope.
        val minInterval = if (state == State.WALK || state == State.RUN) MOVE_FRAME_MS else 0L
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

        when (state) {
            State.WALK, State.RUN -> walkStep(dt, now)
            State.AIRBORNE -> airStep(dt, now)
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
        var delay = 10_000L // como mucho, un tick cada 10 s
        clip.timeToNextChange(now - clipStart)?.let { delay = min(delay, it) }
        if (stateEnd != Long.MAX_VALUE) delay = min(delay, stateEnd - now)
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

    private fun isContinuous() = state == State.WALK || state == State.RUN || state == State.AIRBORNE

    private fun isGrounded() = state != State.AIRBORNE && state != State.DRAGGED

    // ---------------------------------------------------------------------------------
    // Estados
    // ---------------------------------------------------------------------------------

    private fun enter(newState: State, now: Long) {
        state = newState
        stateStart = now
        clipStart = now
        stateEnd = Long.MAX_VALUE
        clip = when (newState) {
            State.IDLE -> Clips.IDLE.also { stateEnd = now + rnd(2_500, 7_000) }
            State.WALK -> Clips.WALK
            State.RUN -> Clips.RUN
            State.SIT -> Clips.SIT.also {
                stateEnd = now + if (plan == Plan.SLEEP) rnd(1_500, 3_000) else rnd(5_000, 15_000)
            }
            State.SLEEP -> Clips.SLEEP.also {
                stateEnd = now + (rnd(60_000, 150_000) * if (isNight()) 2 else 1)
            }
            State.PLAY -> Clips.PLAY.also { stateEnd = now + rnd(2_500, 5_000) }
            State.STRETCH -> Clips.STRETCH
            State.CROUCH -> Clips.CROUCH
            State.AIRBORNE -> if (vy < 0) Clips.RISING else Clips.FALLING
            State.LANDING -> Clips.LANDING
            State.DRAGGED -> Clips.HELD
        }
    }

    private fun onClipFinished(now: Long) {
        when (state) {
            State.CROUCH -> launch(now)
            State.STRETCH, State.LANDING -> chooseNext(now)
            else -> Unit
        }
    }

    private fun onStateTimeout(now: Long) {
        when (state) {
            State.SLEEP -> wakeUp(now)
            State.SIT -> if (plan == Plan.SLEEP) {
                plan = Plan.NONE
                enter(State.SLEEP, now)
            } else {
                chooseNext(now)
            }
            State.IDLE, State.PLAY -> chooseNext(now)
            else -> Unit
        }
    }

    /** Elige lo siguiente que hará el gato según lo que hacía y lo cansado que está. */
    private fun chooseNext(now: Long) {
        val from = state
        if (energy < TIRED && from != State.SLEEP) {
            goToSleep(now)
            return
        }
        val e = energy
        val tired = 1f - energy
        val options: List<Pair<State, Float>> = when (from) {
            State.IDLE -> listOf(
                State.WALK to 34f, State.RUN to 9f * e, State.SIT to 22f + 10f * tired,
                State.PLAY to 7f * e, State.STRETCH to 5f, State.CROUCH to 5f * e, State.IDLE to 10f,
            )
            State.WALK, State.RUN -> listOf(
                State.IDLE to 35f, State.SIT to 30f, State.WALK to 14f,
                State.PLAY to 8f * e, State.CROUCH to 7f * e,
            )
            State.SIT -> listOf(
                State.IDLE to 20f, State.WALK to 22f, State.SLEEP to 30f * tired,
                State.PLAY to 10f * e, State.STRETCH to 10f, State.SIT to 8f,
            )
            State.PLAY -> listOf(State.SIT to 40f, State.IDLE to 30f, State.RUN to 15f * e, State.CROUCH to 10f * e)
            State.STRETCH -> listOf(State.WALK to 50f, State.IDLE to 35f, State.RUN to 10f * e, State.SIT to 10f)
            State.LANDING -> listOf(State.IDLE to 45f, State.WALK to 25f, State.SIT to 20f, State.STRETCH to 5f)
            else -> listOf(State.IDLE to 1f)
        }
        when (val next = pick(options)) {
            State.WALK -> startWalk(pickTarget(MIN_WALK_DP, MAX_WALK_DP), run = false, now = now)
            State.RUN -> {
                plan = if (rng.nextFloat() < 0.3f) Plan.JUMP else Plan.NONE
                startWalk(pickTarget(MIN_RUN_DP, MAX_RUN_DP), run = true, now = now)
            }
            State.CROUCH -> startJump(forward = true, now = now)
            State.IDLE -> {
                // De vez en cuando se da la vuelta para mirar al otro lado.
                if (from == State.IDLE && rng.nextFloat() < 0.5f) facingRight = !facingRight
                enter(State.IDLE, now)
            }
            else -> enter(next, now)
        }
    }

    /** Cuando está cansado busca un borde de la pantalla para hacerse una bola. */
    private fun goToSleep(now: Long) {
        plan = Plan.SLEEP
        val (lo, hi) = walkLimits()
        val wantsEdge = rng.nextFloat() < 0.65f
        val target = if (x - lo < hi - x) lo else hi
        if (!wantsEdge || abs(target - x) < 40f * density) {
            enter(State.SIT, now)
        } else {
            startWalk(target, run = false, now = now)
        }
    }

    private fun wakeUp(now: Long) {
        plan = Plan.NONE
        enter(State.STRETCH, now)
    }

    private fun startWalk(target: Float, run: Boolean, now: Long) {
        targetX = clampTarget(target)
        if (abs(targetX - x) < 2f) {
            onArrive(now)
            return
        }
        facingRight = targetX > x
        enter(if (run) State.RUN else State.WALK, now)
    }

    private fun walkStep(dt: Float, now: Long) {
        val baseSpeed = if (state == State.RUN) RUN_DP else WALK_DP
        val step = baseSpeed * density * speedFactor * sizeFactor * dt
        val dx = targetX - x
        if (abs(dx) <= step) {
            x = targetX
            onArrive(now)
        } else {
            facingRight = dx > 0
            x += if (dx > 0) step else -step
        }
    }

    private fun onArrive(now: Long) {
        when (plan) {
            Plan.SLEEP -> {
                // Se gira hacia el centro antes de acurrucarse, para que le veas la cara.
                facingRight = x < bounds.exactCenterX()
                enter(State.SIT, now) // el plan SLEEP hace que la sentada sea corta
            }
            Plan.JUMP -> {
                plan = Plan.NONE
                startJump(forward = true, now = now)
            }
            Plan.NONE -> chooseNext(now)
        }
    }

    private fun startJump(forward: Boolean, now: Long) {
        jumpForward = forward
        vx = 0f
        vy = 0f
        enter(State.CROUCH, now)
    }

    private fun launch(now: Long) {
        val g = GRAVITY_DP * density
        val height = JUMP_HEIGHT * sprites.standingHeight * scale
        vy = -sqrt(2f * g * height)
        vx = 0f
        if (jumpForward) {
            val (lo, hi) = walkLimits()
            // Si está mirando a la pared, salta hacia el otro lado.
            if (facingRight && hi - x < 60f * density) facingRight = false
            else if (!facingRight && x - lo < 60f * density) facingRight = true
            val hop = HOP_DP * density * speedFactor * sizeFactor
            vx = if (facingRight) hop else -hop
        }
        enter(State.AIRBORNE, now)
    }

    private fun airStep(dt: Float, now: Long) {
        vy += GRAVITY_DP * density * dt
        vx *= (1f - AIR_DRAG * dt).coerceAtLeast(0f)
        x += vx * dt
        y += vy * dt

        val box = sprites.box(clip.anim)
        val w = box.width() * scale
        val offset = leftOffset(box)
        val minX = bounds.left - offset
        val maxX = bounds.right - offset - w
        if (x < minX) {
            x = minX
            vx = abs(vx) * BOUNCE
        } else if (x > maxX) {
            x = maxX
            vx = -abs(vx) * BOUNCE
        }
        if (abs(vx) > 40f * density) facingRight = vx > 0

        val minY = bounds.top + box.height() * scale
        if (y < minY) {
            y = minY
            if (vy < 0) vy = 0f
        }
        if (y >= bounds.bottom) {
            y = bounds.bottom.toFloat()
            land(now)
            return
        }
        clip = if (vy < 0) Clips.RISING else Clips.FALLING
    }

    private fun land(now: Long) {
        vx = 0f
        vy = 0f
        plan = Plan.NONE
        enter(State.LANDING, now)
    }

    private fun updateEnergy(seconds: Float) {
        val rate = when (state) {
            State.SLEEP -> -SLEEP_RECOVERY_PER_S
            State.RUN -> 0.012f
            State.PLAY -> 0.010f
            State.AIRBORNE, State.CROUCH, State.LANDING -> 0.006f
            State.WALK -> 0.004f
            State.DRAGGED -> 0.002f
            State.IDLE, State.STRETCH -> 0.0015f
            State.SIT -> 0.0005f
        }
        val nightFactor = if (rate > 0 && isNight()) 2f else 1f
        energy = (energy - rate * nightFactor * seconds).coerceIn(0f, 1f)
    }

    // ---------------------------------------------------------------------------------
    // Toques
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
                downTime = now
                dragging = false
                grabDx = x - event.rawX
                grabDy = y - event.rawY
                handler.postDelayed(longPressRunnable, longPressTimeout)
            }
            MotionEvent.ACTION_MOVE -> {
                trackVelocity(event)
                if (!dragging && hypot(event.rawX - downRawX, event.rawY - downRawY) > touchSlop) {
                    handler.removeCallbacks(longPressRunnable)
                    startDrag(now, lift = false)
                }
                if (dragging) {
                    x = event.rawX + grabDx
                    y = event.rawY + grabDy
                    if (abs(event.rawX - downRawX) > touchSlop) facingRight = event.rawX >= downRawX
                    render(now)
                }
            }
            MotionEvent.ACTION_UP -> {
                handler.removeCallbacks(longPressRunnable)
                trackVelocity(event)
                if (dragging) {
                    val tracker = velocityTracker
                    tracker?.computeCurrentVelocity(1000)
                    release(tracker?.xVelocity ?: 0f, tracker?.yVelocity ?: 0f, now)
                } else if (now - downTime < longPressTimeout) {
                    view.performClick()
                    onTapUp(now)
                }
                velocityTracker?.recycle()
                velocityTracker = null
            }
            MotionEvent.ACTION_CANCEL -> {
                handler.removeCallbacks(longPressRunnable)
                if (dragging) release(0f, 0f, now)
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

    private fun startDrag(now: Long, lift: Boolean) {
        if (dragging) return
        dragging = true
        handler.removeCallbacks(singleTapRunnable)
        singleTapPending = false
        plan = Plan.NONE
        vx = 0f
        vy = 0f
        if (lift) {
            // Al cogerlo con una pulsación larga se eleva un poquito.
            y -= 14f * density
            grabDy -= 14f * density
        }
        enter(State.DRAGGED, now)
        render(now)
        scheduleNext(now)
    }

    /** Al soltarlo (o lanzarlo) cae con gravedad y rebota en los laterales. */
    private fun release(velX: Float, velY: Float, now: Long) {
        dragging = false
        val maxV = MAX_THROW_DP * density
        vx = velX.coerceIn(-maxV, maxV)
        vy = velY.coerceIn(-maxV, maxV)
        enter(State.AIRBORNE, now)
        lastTick = now
        render(now)
        scheduleNext(now)
    }

    private fun onTapUp(now: Long) {
        if (singleTapPending && now - lastTapUp <= doubleTapTimeout) {
            handler.removeCallbacks(singleTapRunnable)
            singleTapPending = false
            onDoubleTap()
        } else {
            singleTapPending = true
            lastTapUp = now
            handler.postDelayed(singleTapRunnable, doubleTapTimeout)
        }
    }

    /** Toque: se pone contento y juega, o se estira. Si dormía, se despierta. */
    private fun onSingleTap() {
        val now = SystemClock.uptimeMillis()
        when (state) {
            State.SLEEP -> wakeUp(now)
            State.AIRBORNE, State.DRAGGED, State.CROUCH, State.LANDING -> return
            else -> {
                plan = Plan.NONE
                energy = (energy + 0.03f).coerceAtMost(1f) // los mimos animan
                enter(if (rng.nextFloat() < 0.6f) State.PLAY else State.STRETCH, now)
            }
        }
        render(now)
        scheduleNext(now)
    }

    /** Doble toque: salta. Si está sentado se duerme y si duerme se despierta. */
    private fun onDoubleTap() {
        val now = SystemClock.uptimeMillis()
        when (state) {
            State.SLEEP -> wakeUp(now)
            State.SIT -> {
                plan = Plan.NONE
                enter(State.SLEEP, now)
            }
            State.AIRBORNE, State.DRAGGED, State.CROUCH, State.LANDING -> return
            else -> {
                plan = Plan.NONE
                startJump(forward = state == State.WALK || state == State.RUN, now = now)
            }
        }
        render(now)
        scheduleNext(now)
    }

    // ---------------------------------------------------------------------------------
    // Dibujo y ventana
    // ---------------------------------------------------------------------------------

    private fun render(now: Long) {
        val rate = if (state == State.WALK || state == State.RUN) speedFactor else 1f
        val elapsed = ((now - clipStart) * rate).toLong()
        val anim = clip.anim
        val box = sprites.box(anim)
        val w = max(1, ceil(box.width() * scale).toInt())
        val h = max(1, ceil(box.height() * scale).toInt())

        // Siempre dentro de la zona visible.
        val offset = leftOffset(box)
        val minX = bounds.left - offset
        val maxX = bounds.right - offset - w
        x = if (maxX >= minX) x.coerceIn(minX, maxX) else (minX + maxX) / 2f
        val minY = (bounds.top + h).toFloat()
        val maxY = bounds.bottom.toFloat()
        y = if (maxY >= minY) y.coerceIn(minY, maxY) else maxY

        val left = (x + offset).roundToInt()
        val top = y.roundToInt() - h

        view.show(sprites.frame(anim, clip.frameAt(elapsed)), flip = !facingRight)

        if (params.x != left || params.y != top || params.width != w || params.height != h) {
            params.x = left
            params.y = top
            params.width = w
            params.height = h
            if (attached) {
                try {
                    windowManager.updateViewLayout(view, params)
                } catch (e: RuntimeException) {
                    // Por ejemplo, si se ha retirado el permiso de superposición.
                    destroy()
                    onWindowLost()
                }
            }
        }
    }

    /** Distancia desde el punto de anclaje hasta el borde izquierdo de la ventana. */
    private fun leftOffset(box: Rect): Float =
        if (facingRight) (box.left - sprites.anchorX) * scale else (sprites.anchorX - box.right) * scale

    /** Límites horizontales seguros para pasear con cualquier animación. */
    private fun walkLimits(): Pair<Float, Float> {
        val margin = sprites.maxHalfWidth * scale
        val lo = bounds.left + margin
        val hi = bounds.right - margin
        return if (hi > lo) lo to hi else bounds.exactCenterX().let { it to it }
    }

    private fun clampTarget(target: Float): Float {
        val (lo, hi) = walkLimits()
        return target.coerceIn(lo, hi)
    }

    /** Un destino a una distancia razonable, alejándose de la pared si está cerca. */
    private fun pickTarget(minDp: Float, maxDp: Float): Float {
        val (lo, hi) = walkLimits()
        val distance = (minDp + rng.nextFloat() * (maxDp - minDp)) * density * sizeFactor
        val roomRight = hi - x
        val roomLeft = x - lo
        val goRight = when {
            roomRight < distance && roomLeft >= distance -> false
            roomLeft < distance && roomRight >= distance -> true
            else -> if (roomRight < distance && roomLeft < distance) roomRight > roomLeft else rng.nextBoolean()
        }
        return clampTarget(if (goRight) x + distance else x - distance)
    }

    /** Zona utilizable: pantalla completa menos barras del sistema y recortes. */
    private fun computeBounds(): Rect {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val metrics = windowManager.currentWindowMetrics
            val insets = metrics.windowInsets.getInsetsIgnoringVisibility(
                WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()
            )
            val b = metrics.bounds
            return Rect(b.left + insets.left, b.top + insets.top, b.right - insets.right, b.bottom - insets.bottom)
        }
        val dm = DisplayMetrics()
        @Suppress("DEPRECATION")
        windowManager.defaultDisplay.getRealMetrics(dm)
        val res = context.resources
        val statusBar = dimenByName("status_bar_height")
        val landscape = res.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val navBar = dimenByName(if (landscape) "navigation_bar_height_landscape" else "navigation_bar_height")
        return Rect(0, statusBar, dm.widthPixels, dm.heightPixels - navBar)
    }

    @android.annotation.SuppressLint("DiscouragedApi", "InternalInsetResource")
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
        const val HOP_DP = 150f
        const val GRAVITY_DP = 2600f
        const val MAX_THROW_DP = 2400f
        const val JUMP_HEIGHT = 0.8f // en alturas de gato
        const val BOUNCE = 0.45f
        const val AIR_DRAG = 0.6f
        const val MOVE_FRAME_MS = 33L
        const val MIN_WALK_DP = 120f
        const val MAX_WALK_DP = 480f
        const val MIN_RUN_DP = 260f
        const val MAX_RUN_DP = 900f
        const val TIRED = 0.22f
        const val SLEEP_RECOVERY_PER_S = 0.012f
        const val MIN_SLEEP_MS = 30_000L
    }
}
