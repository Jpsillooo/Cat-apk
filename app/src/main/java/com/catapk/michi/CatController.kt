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
import android.util.Log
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
import kotlin.random.Random

/**
 * Controlador Android de la ventana superpuesta de Michi.
 *
 * Delega la máquina de estados, el movimiento 2D/inferior, la persecución de juguetes,
 * la selección de vista lateral/cenital y el vigilante anti-bloqueo en [CatBrain], y se
 * encarga únicamente de:
 * - Ventana flotante ajustada al tamaño exacto del sprite (incluso al rotarlo en diagonales).
 * - Bucle eficiente: `Choreographer` solo mientras se mueve; quieto, únicamente cuando toca
 *   cambiar de fotograma o terminar el estado; parado del todo con la pantalla apagada.
 * - Gestos (toque, doble toque, caricias con corazones y arrastre/lanzamiento).
 * - Límites visibles (barras del sistema, recorte de cámara, barra de tareas y teclado).
 */
class CatController(
    private val context: Context,
    private val windowManager: WindowManager,
    private val onWindowLost: () -> Unit,
) {
    private enum class TouchMode { NONE, PETTING, DRAGGING }

    private val sprites = CatSprites.get(context)
    private var density = context.resources.displayMetrics.density
    private val handler = Handler(Looper.getMainLooper())
    private val choreographer = Choreographer.getInstance()

    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private val doubleTapTimeout = ViewConfiguration.getDoubleTapTimeout().toLong()

    private val view = PetView(context, ::onTouch)
    private val heartsOverlay = HeartsOverlay(context, windowManager)

    private val params = WindowManager.LayoutParams(
        1, 1,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        // Sin foco ni modalidad: los toques fuera del gato pasan siempre a la app de debajo.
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

    // Puente con el gestor de juguetes
    var toyTargetProvider: (() -> ToyTarget?)? = null
    var onToyInteract: ((catX: Float, catY: Float, facingRight: Boolean, isAirborne: Boolean) -> Unit)? = null
    var onBoundsChanged: ((Rect) -> Unit)? = null

    private val brain = CatBrain(
        hasExtraSheet = sprites.hasExtra,
        hasTopSheet = sprites.hasTop,
        rng = Random(SystemClock.uptimeMillis()),
        isNightProvider = ::isNight,
        onToyInteract = { cx, cy, right, air -> onToyInteract?.invoke(cx, cy, right, air) },
        onWatchdogReset = { stuckState, _ ->
            Log.w(TAG, "Vigilante activado: estado $stuckState bloqueado > 8 s; volviendo a IDLE")
        },
    )

    private var attached = false
    private var paused = false
    private var pausedAt = 0L

    // Ajustes y escala
    private var sizeFactor = 1f
    private var speedFactor = 1f
    private var motionMode = MotionMode.FULL_SCREEN
    private var baseScale = 1f

    // Límites visibles
    private val bounds = Rect()
    private var lastImeBottom = 0

    // Bucle
    private var lastMotionFrame = 0L
    private var frameScheduled = false
    private val tickRunnable = Runnable { tick() }
    private val frameCallback = Choreographer.FrameCallback {
        frameScheduled = false
        onVsync()
    }
    private val boundsRunnable = Runnable { refreshBounds() }

    // Gestos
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
    private var lastHeartTime = 0L
    private var singleTapPending = false
    private var lastTapUp = 0L
    private var lastTapBurstTime = 0L
    private var tapBurstCount = 0

    private val longPressRunnable = Runnable { beginDrag(SystemClock.uptimeMillis(), lift = true) }
    private val singleTapRunnable = Runnable {
        singleTapPending = false
        handleSingleTap()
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

    fun start(sizePercent: Int, speedPercent: Int, mode: MotionMode) {
        val now = SystemClock.uptimeMillis()
        density = context.resources.displayMetrics.density
        bounds.set(computeBounds())
        onBoundsChanged?.invoke(Rect(bounds))
        motionMode = mode
        applySettingsInternal(sizePercent, speedPercent, mode)

        brain.start(now)
        render(now)

        try {
            windowManager.addView(view, params)
            attached = true
        } catch (e: RuntimeException) {
            Log.w(TAG, "No se pudo añadir la ventana de Michi al iniciar", e)
            attached = false
            onWindowLost()
            return
        }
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
            } catch (e: RuntimeException) {
                Log.w(TAG, "Error retirando la ventana de Michi al destruir", e)
            }
        }
    }

    /** Pantalla apagada: Michi detiene por completo el bucle para ahorrar batería. */
    fun pause() {
        if (paused) return
        paused = true
        pausedAt = SystemClock.uptimeMillis()
        handler.removeCallbacks(tickRunnable)
        cancelFrame()
        heartsOverlay.pause()
    }

    /** Pantalla encendida: reanuda el bucle y, tras un rato fuera, Michi echa una siesta. */
    fun resume() {
        if (!paused || !attached) return
        paused = false
        heartsOverlay.resume()
        val now = SystemClock.uptimeMillis()
        brain.onResumeFromAway(now - pausedAt, now)
        refreshBounds()
        render(now)
        scheduleNext(now)
    }

    fun setSettings(sizePercent: Int, speedPercent: Int, mode: MotionMode) {
        val modeChanged = motionMode != mode
        motionMode = mode
        applySettingsInternal(sizePercent, speedPercent, mode)
        if (attached) {
            val now = SystemClock.uptimeMillis()
            if (modeChanged) {
                brain.setMotionMode(mode, now)
            }
            render(now)
            scheduleNext(now)
        }
    }

    fun getVisibleBounds(): Rect = Rect(bounds)

    fun isBusyForAutoToy(): Boolean = paused || brain.isBusyForAutoToy()

    /** Avisa al controlador de que ha aparecido o desaparecido un juguete. */
    fun onToyChanged(userSummoned: Boolean) {
        if (paused || !attached) return
        val now = SystemClock.uptimeMillis()
        if (toyTargetProvider?.invoke() != null) {
            brain.onToySpawned(userSummoned, now)
        }
        render(now)
        scheduleNext(now)
    }

    /** Rotación o cambio de pantalla: recalcula límites y escala (con un breve margen). */
    fun onScreenChanged() {
        handler.removeCallbacks(boundsRunnable)
        handler.postDelayed(boundsRunnable, 60)
        handler.postDelayed(boundsRunnable, 360)
    }

    private fun applySettingsInternal(sizePercent: Int, speedPercent: Int, mode: MotionMode) {
        sizeFactor = sizePercent / 100f
        speedFactor = speedPercent / 100f
        density = context.resources.displayMetrics.density
        baseScale = PetPrefs.baseHeightDp(context) * density * sizeFactor / sprites.standingHeight
        val halfW = sprites.maxHalfWidth * baseScale
        val halfH = sprites.typicalHalfHeight * baseScale
        val standingH = sprites.standingHeight * baseScale
        brain.configure(
            bounds = bounds.toWorldBounds(),
            density = density,
            sizeFactor = sizeFactor,
            speedFactor = speedFactor,
            mode = mode,
            catHalfWidthPx = halfW,
            catHalfHeightPx = halfH,
            standingHeightPx = standingH,
        )
    }

    private fun refreshBounds() {
        val oldScale = baseScale
        applySettingsInternal((sizeFactor * 100f).roundToInt(), (speedFactor * 100f).roundToInt(), motionMode)
        val newBounds = computeBounds()
        if (newBounds.isEmpty) return
        if (newBounds == bounds && abs(oldScale - baseScale) < 0.001f) return

        bounds.set(newBounds)
        onBoundsChanged?.invoke(Rect(bounds))
        val now = SystemClock.uptimeMillis()
        brain.onBoundsUpdated(bounds.toWorldBounds(), now)
        if (attached && !paused) {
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
        // Caminar y correr a ~30 fps; saltos, deslizamientos y rebote de aterrizaje a tope.
        val minInterval = if (brain.state == CatState.WALK || brain.state == CatState.RUN) MOVE_FRAME_MS else 0L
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
        val toy = toyTargetProvider?.invoke()
        brain.tick(now, toy)
        render(now)
        scheduleNext(now)
    }

    private fun scheduleNext(now: Long) {
        handler.removeCallbacks(tickRunnable)
        if (paused || !attached || brain.state == CatState.DRAGGED) {
            cancelFrame()
            return
        }
        if (brain.isContinuous()) {
            postFrame()
            return
        }
        cancelFrame()
        val hasToy = toyTargetProvider?.invoke() != null
        val delay = brain.nextStationaryDelayMs(now, hasToy)
        handler.postDelayed(tickRunnable, delay)
    }

    private fun postFrame() {
        if (!frameScheduled && attached && !paused) {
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
                grabDx = brain.x - event.rawX
                grabDy = brain.y - event.rawY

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

                        if (fastSwipe || brain.state == CatState.AIRBORNE || brain.state == CatState.SLIDE) {
                            beginDrag(now, lift = false)
                        } else {
                            beginPetting(event.rawX, event.rawY, now)
                        }
                    }
                }

                when (touchMode) {
                    TouchMode.DRAGGING -> {
                        brain.moveDrag(
                            dragX = event.rawX + grabDx,
                            dragY = event.rawY + grabDy,
                            dxFromDown = event.rawX - downRawX,
                            touchSlop = touchSlop,
                        )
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
                        touchMode = TouchMode.NONE
                        val tracker = velocityTracker
                        tracker?.computeCurrentVelocity(1000)
                        brain.releaseDrag(tracker?.xVelocity ?: 0f, tracker?.yVelocity ?: 0f, now)
                        render(now)
                        scheduleNext(now)
                    }
                    TouchMode.PETTING -> {
                        touchMode = TouchMode.NONE
                        lastPetStrokeEnd = now
                        brain.endPetting(now)
                        scheduleNext(now)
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
                when (touchMode) {
                    TouchMode.DRAGGING -> {
                        touchMode = TouchMode.NONE
                        brain.releaseDrag(0f, 0f, now)
                        render(now)
                        scheduleNext(now)
                    }
                    TouchMode.PETTING -> {
                        touchMode = TouchMode.NONE
                        brain.endPetting(now)
                        scheduleNext(now)
                    }
                    TouchMode.NONE -> Unit
                }
                velocityTracker?.recycle()
                velocityTracker = null
            }
        }
        return true
    }

    private fun trackVelocity(event: MotionEvent) {
        val tracker = velocityTracker ?: return
        val copy = MotionEvent.obtain(event)
        copy.setLocation(event.rawX, event.rawY)
        tracker.addMovement(copy)
        copy.recycle()
    }

    private fun beginPetting(rawX: Float, rawY: Float, now: Long) {
        touchMode = TouchMode.PETTING
        handler.removeCallbacks(longPressRunnable)
        handler.removeCallbacks(singleTapRunnable)
        singleTapPending = false
        if (now - lastPetStrokeEnd > PET_CONTINUITY_MS) {
            petAccumMs = 0L
        }
        petFellAsleep = false

        val onHead = isTouchOverHead(rawX, rawY)
        brain.startPetting(onHead, now)
        lastHeartTime = now
        heartsOverlay.spawn(params.x + params.width / 2f, params.y.toFloat(), bounds)
        render(now)
        scheduleNext(now)
    }

    private fun handlePetMove(rawX: Float, rawY: Float, now: Long) {
        if (petFellAsleep) return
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
        val onHead = isTouchOverHead(rawX, rawY)
        val shouldSleep = brain.state != CatState.SLEEP && petAccumMs >= PET_TO_SLEEP_MS
        if (shouldSleep) petFellAsleep = true

        brain.updatePetting(onHead = onHead, fellAsleep = shouldSleep, now = now)
        if (shouldSleep || now - lastHeartTime >= HEART_INTERVAL_MS) {
            lastHeartTime = now
            heartsOverlay.spawn(params.x + params.width / 2f, params.y.toFloat(), bounds)
        }
        render(now)
        if (shouldSleep) scheduleNext(now)
    }

    private fun isTouchOverHead(rawX: Float, rawY: Float): Boolean {
        return brain.orientation.isOverHead(
            localX = rawX - params.x,
            localY = rawY - params.y,
            width = params.width.toFloat(),
            height = params.height.toFloat(),
            anim = brain.clip.anim,
        )
    }

    private fun beginDrag(now: Long, lift: Boolean) {
        if (touchMode == TouchMode.DRAGGING) return
        touchMode = TouchMode.DRAGGING
        handler.removeCallbacks(singleTapRunnable)
        singleTapPending = false
        var startY = lastMoveY + grabDy
        if (lift) {
            startY -= 14f * density
            grabDy -= 14f * density
        }
        brain.startDrag(now, lastMoveX + grabDx, startY)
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
            handleDoubleTap(now)
        } else {
            singleTapPending = true
            lastTapUp = now
            handler.postDelayed(singleTapRunnable, doubleTapTimeout)
        }
    }

    private fun handleSingleTap() {
        val now = SystemClock.uptimeMillis()
        val burst = tapBurstCount
        if (burst >= 2 && sprites.hasExtra) tapBurstCount = 0
        brain.onSingleTap(burst, now)
        render(now)
        scheduleNext(now)
    }

    private fun handleDoubleTap(now: Long) {
        val burst = tapBurstCount
        if (burst >= 3 && sprites.hasExtra) tapBurstCount = 0
        brain.onDoubleTap(burst, now)
        render(now)
        scheduleNext(now)
    }

    // ---------------------------------------------------------------------------------
    // Dibujo y posicionamiento exacto de la ventana (con caja girada en diagonales)
    // ---------------------------------------------------------------------------------

    private fun render(now: Long) {
        val anim = brain.clip.anim
        val box = sprites.box(anim)
        val s = baseScale * sprites.scaleMultiplier(anim)
        val drawW = box.width() * s
        val drawH = box.height() * s

        val transform = brain.orientation.transformFor(anim)
        val bounce = brain.visualScaleMultiplier(now)
        val (rotW, rotH) = CatOrientation.rotatedBoxSize(drawW, drawH, transform.rotationDeg)
        val padScale = max(1f, bounce)
        val w = max(1, ceil(rotW * padScale).toInt())
        val h = max(1, ceil(rotH * padScale).toInt())

        val visualCenterY = brain.y + brain.visualOffsetY()
        val maxLeft = (bounds.right - w).coerceAtLeast(bounds.left)
        val maxTop = (bounds.bottom - h).coerceAtLeast(bounds.top)

        val left = (brain.x - w / 2f).roundToInt().coerceIn(bounds.left, maxLeft)
        val top = if (motionMode == MotionMode.BOTTOM_ONLY && brain.isGrounded()) {
            // En el modo inferior clásico los pies descansan exactamente sobre el borde inferior.
            (bounds.bottom - h).coerceIn(bounds.top, maxTop)
        } else {
            (visualCenterY - h / 2f).roundToInt().coerceIn(bounds.top, maxTop)
        }

        val frame = sprites.frame(anim, brain.currentFrame(now))
        view.show(
            frame = frame,
            flipX = transform.flipX,
            flipY = transform.flipY,
            rotationDeg = transform.rotationDeg,
            drawW = drawW,
            drawH = drawH,
            scaleBounce = bounce,
        )

        if (params.x != left || params.y != top || params.width != w || params.height != h) {
            params.x = left
            params.y = top
            params.width = w
            params.height = h
            if (attached) {
                try {
                    windowManager.updateViewLayout(view, params)
                } catch (e: RuntimeException) {
                    Log.w(TAG, "No se pudo actualizar la ventana de Michi; se cierra limpiamente", e)
                    destroy()
                    onWindowLost()
                }
            }
        }
    }

    // ---------------------------------------------------------------------------------
    // Límites visibles (móvil, tableta, recorte de cámara y teclado)
    // ---------------------------------------------------------------------------------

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

    private fun Rect.toWorldBounds() = WorldBounds(
        left.toFloat(), top.toFloat(), right.toFloat(), bottom.toFloat()
    )

    private fun isNight(): Boolean {
        val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        return hour >= 23 || hour < 7
    }

    private companion object {
        const val TAG = "CatController"
        const val MOVE_FRAME_MS = 33L
        const val LONG_PRESS_MS = 400L
        const val DECIDE_DIST_DP = 11f
        const val FAST_DRAG_SPEED_DP = 360f
        const val PET_TO_SLEEP_MS = 3_500L
        const val PET_CONTINUITY_MS = 1_800L
        const val HEART_INTERVAL_MS = 300L
        const val RAPID_TAP_WINDOW_MS = 1_600L
    }
}
