package com.catapk.michi

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Choreographer
import android.view.Gravity
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

/**
 * Gestiona el juguete activo (como máximo uno a la vez) en su propia ventana superpuesta
 * pequeña y ajustada a su tamaño, para que el resto de la pantalla pase todos los toques
 * a las demás apps.
 *
 * En modo [MotionMode.FULL_SCREEN] el ovillo rueda en 2D con rozamiento sin gravedad y el
 * puntero láser se mueve libremente por toda la pantalla; en [MotionMode.BOTTOM_ONLY] el
 * ovillo cae con gravedad hacia el borde inferior.
 *
 * Batería: solo usa [Choreographer] mientras el juguete se está moviendo o animando; cuando
 * se detiene apaga el vsync y conserva solo el temporizador de retirada (~30 s). Con la
 * pantalla apagada se pausa por completo.
 */
class ToyManager(
    private val context: Context,
    private val windowManager: WindowManager,
    private val boundsProvider: () -> Rect,
    private val isCatBusy: () -> Boolean,
    private val onActiveToyChanged: (ToyType?, Boolean) -> Unit,
) {
    private var density = context.resources.displayMetrics.density
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private val handler = Handler(Looper.getMainLooper())
    private val choreographer = Choreographer.getInstance()
    private val rng = Random(SystemClock.uptimeMillis() xor 0x2F91L)

    private var bounds = Rect(boundsProvider())
    private var paused = false
    private var autoButterflyEnabled = true
    private var motionMode = MotionMode.FULL_SCREEN

    var activeType: ToyType? = null
        private set

    private var view: ToyView? = null
    private var params: WindowManager.LayoutParams? = null
    private var attached = false

    // Estado común del juguete
    private var winW = 1
    private var winH = 1
    private var toyScale = 1f
    private var x = 0f
    private var y = 0f
    private var vx = 0f
    private var vy = 0f
    private var dragging = false
    private var showClose = false
    private var lastUserTouchTime = 0L
    private var spawnTime = 0L

    // Estado del láser
    private var laserAutoMove = false
    private var laserAutoStart = 0L
    private var laserTargetX = 0f
    private var laserTargetY = 0f
    private var laserPauseUntil = 0L

    // Estado del ovillo de lana
    private var yarnAngleDeg = 0f
    private var yarnRadiusPx = 22f

    // Estado de la caña con pluma (péndulo)
    private var cordLengthPx = 56f
    private var pendulumAngle = 0.25f
    private var pendulumOmega = 0f
    private var prevHandX = 0f
    private var prevHandVx = 0f

    // Estado de la mariposa
    private var butterflyTargetX = 0f
    private var butterflyTargetY = 0f
    private var butterflyPhase = 0f
    private var butterflyFacingRight = true
    private var butterflyLifetimeMs = 25_000L
    private var butterflyLeaving = false
    private var butterflyLeaveSide = 1

    // Toques
    private var velocityTracker: VelocityTracker? = null
    private var downRawX = 0f
    private var downRawY = 0f
    private var grabDx = 0f
    private var grabDy = 0f
    private var movedBeyondSlop = false

    // Bucle y temporizadores
    private var frameScheduled = false
    private var lastFrameTime = 0L
    private val frameCallback = Choreographer.FrameCallback {
        frameScheduled = false
        step()
    }
    private val longPressCloseRunnable = Runnable {
        if (!dragging && attached) {
            showClose = true
            view?.invalidate()
            handler.removeCallbacks(hideCloseRunnable)
            handler.postDelayed(hideCloseRunnable, CLOSE_VISIBLE_MS)
        }
    }
    private val hideCloseRunnable = Runnable {
        if (showClose) {
            showClose = false
            view?.invalidate()
        }
    }
    private val inactivityRunnable = Runnable { dismissToy() }
    private val autoButterflyRunnable = Runnable { trySpawnAutoButterfly() }

    // ---------------------------------------------------------------------------------
    // Ciclo de vida y configuración
    // ---------------------------------------------------------------------------------

    fun start(autoButterfly: Boolean, mode: MotionMode) {
        autoButterflyEnabled = autoButterfly
        motionMode = mode
        bounds.set(boundsProvider())
        scheduleAutoButterfly()
    }

    fun setSettings(autoButterfly: Boolean, mode: MotionMode) {
        val modeChanged = motionMode != mode
        autoButterflyEnabled = autoButterfly
        motionMode = mode
        if (modeChanged && activeType == ToyType.YARN && attached && !paused && needsContinuousLoop()) {
            lastFrameTime = SystemClock.uptimeMillis()
            scheduleFrame()
        }
        if (autoButterflyEnabled && activeType == null && !paused) {
            scheduleAutoButterfly()
        } else if (!autoButterflyEnabled) {
            handler.removeCallbacks(autoButterflyRunnable)
        }
    }

    fun updateBounds(newBounds: Rect) {
        density = context.resources.displayMetrics.density
        if (newBounds.isEmpty) return
        val old = Rect(bounds)
        bounds.set(newBounds)
        if (!attached) return
        if (old.width() > 0 && old.height() > 0) {
            val fx = ((x - old.left) / old.width()).coerceIn(0.05f, 0.95f)
            val fy = ((y - old.top) / old.height()).coerceIn(0.05f, 0.95f)
            x = bounds.left + fx * bounds.width()
            y = bounds.top + fy * bounds.height()
        }
        clampPosition()
        syncWindowPosition()
    }

    fun pause() {
        paused = true
        cancelFrame()
        handler.removeCallbacks(autoButterflyRunnable)
        handler.removeCallbacks(inactivityRunnable)
        handler.removeCallbacks(longPressCloseRunnable)
    }

    fun resume() {
        if (!paused) return
        paused = false
        bounds.set(boundsProvider())
        if (attached && activeType != null) {
            lastFrameTime = SystemClock.uptimeMillis()
            scheduleInactivityCheck()
            if (needsContinuousLoop()) scheduleFrame()
        } else {
            scheduleAutoButterfly()
        }
    }

    fun destroy() {
        paused = true
        dismissToyInternal(notify = false)
        handler.removeCallbacksAndMessages(null)
    }

    // ---------------------------------------------------------------------------------
    // Crear y retirar juguetes
    // ---------------------------------------------------------------------------------

    fun spawnToy(type: ToyType, userSummoned: Boolean = true) {
        dismissToyInternal(notify = false)
        handler.removeCallbacks(autoButterflyRunnable)

        density = context.resources.displayMetrics.density
        bounds.set(boundsProvider())
        toyScale = (PetPrefs.baseHeightDp(context) / PetPrefs.BASE_HEIGHT_DP).coerceIn(0.76f, 1.15f)

        val now = SystemClock.uptimeMillis()
        activeType = type
        spawnTime = now
        lastUserTouchTime = now
        lastFrameTime = now
        dragging = false
        showClose = false
        vx = 0f
        vy = 0f

        when (type) {
            ToyType.LASER -> {
                winW = (46f * density * toyScale).roundToInt()
                winH = (46f * density * toyScale).roundToInt()
                x = bounds.exactCenterX() + (rng.nextFloat() - 0.5f) * bounds.width() * 0.4f
                y = if (motionMode == MotionMode.FULL_SCREEN) {
                    bounds.top + bounds.height() * (0.3f + rng.nextFloat() * 0.4f)
                } else {
                    bounds.bottom - 52f * density * toyScale
                }
                laserAutoMove = true
                laserAutoStart = now
                laserPauseUntil = now + 200L
                pickNextLaserTarget()
            }
            ToyType.YARN -> {
                winW = (54f * density * toyScale).roundToInt()
                winH = (54f * density * toyScale).roundToInt()
                yarnRadiusPx = 21f * density * toyScale
                yarnAngleDeg = 0f
                x = bounds.exactCenterX() + (rng.nextFloat() - 0.5f) * bounds.width() * 0.35f
                y = bounds.top + bounds.height() * (0.32f + rng.nextFloat() * 0.25f)
                val angle = rng.nextFloat() * (2.0 * PI)
                val spd = (150f + rng.nextFloat() * 140f) * density
                if (motionMode == MotionMode.FULL_SCREEN) {
                    vx = (cos(angle) * spd).toFloat()
                    vy = (sin(angle) * spd).toFloat()
                } else {
                    vx = (if (rng.nextBoolean()) 1f else -1f) * spd
                    vy = -80f * density
                }
            }
            ToyType.FEATHER -> {
                cordLengthPx = 54f * density * toyScale
                winW = (118f * density * toyScale).roundToInt()
                winH = (118f * density * toyScale).roundToInt()
                x = bounds.exactCenterX() + (rng.nextFloat() - 0.5f) * bounds.width() * 0.3f
                y = if (motionMode == MotionMode.FULL_SCREEN) {
                    bounds.top + bounds.height() * 0.32f
                } else {
                    (bounds.bottom - 160f * density * toyScale).coerceAtLeast(bounds.top + 48f * density)
                }
                pendulumAngle = if (rng.nextBoolean()) 0.45f else -0.45f
                pendulumOmega = 0f
                prevHandX = x
                prevHandVx = 0f
            }
            ToyType.BUTTERFLY -> {
                winW = (54f * density * toyScale).roundToInt()
                winH = (44f * density * toyScale).roundToInt()
                val fromLeft = rng.nextBoolean()
                x = if (fromLeft) bounds.left + winW * 0.6f else bounds.right - winW * 0.6f
                y = bounds.top + bounds.height() * (0.25f + rng.nextFloat() * 0.4f)
                butterflyFacingRight = fromLeft
                butterflyPhase = rng.nextFloat() * 6.28f
                butterflyLifetimeMs = 22_000L + rng.nextInt(7_000)
                butterflyLeaving = false
                butterflyLeaveSide = if (fromLeft) 1 else -1
                pickNextButterflyTarget()
            }
        }

        val lp = WindowManager.LayoutParams(
            winW, winH,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            title = "MichiToy_${type.name}"
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        val toyView = ToyView(context)
        params = lp
        view = toyView
        clampPosition()
        updateLayoutCoords(lp)

        try {
            windowManager.addView(toyView, lp)
            attached = true
        } catch (e: RuntimeException) {
            Log.w(TAG, "No se pudo añadir la ventana del juguete $type", e)
            activeType = null
            params = null
            view = null
            attached = false
            onActiveToyChanged(null, false)
            return
        }

        onActiveToyChanged(type, userSummoned)
        scheduleInactivityCheck()
        if (!paused && needsContinuousLoop()) scheduleFrame()
    }

    fun dismissToy() {
        dismissToyInternal(notify = true)
        if (!paused) scheduleAutoButterfly()
    }

    private fun dismissToyInternal(notify: Boolean) {
        val hadToy = activeType != null
        cancelFrame()
        handler.removeCallbacks(inactivityRunnable)
        handler.removeCallbacks(longPressCloseRunnable)
        handler.removeCallbacks(hideCloseRunnable)
        velocityTracker?.recycle()
        velocityTracker = null
        dragging = false
        showClose = false
        activeType = null
        if (attached && view != null) {
            attached = false
            try {
                windowManager.removeViewImmediate(view)
            } catch (e: RuntimeException) {
                Log.w(TAG, "Error retirando la ventana del juguete", e)
            }
        }
        view = null
        params = null
        if (notify && hadToy) {
            onActiveToyChanged(null, false)
        }
    }

    // ---------------------------------------------------------------------------------
    // Puente con CatController
    // ---------------------------------------------------------------------------------

    fun currentTarget(): ToyTarget? {
        val type = activeType ?: return null
        if (!attached) return null
        return when (type) {
            ToyType.FEATHER -> {
                val tipX = x + sin(pendulumAngle.toDouble()).toFloat() * cordLengthPx
                val tipY = featherAnchorY() + cos(pendulumAngle.toDouble()).toFloat() * cordLengthPx
                ToyTarget(type, tipX, tipY, vx, vy, dragging, 18f * density * toyScale)
            }
            ToyType.YARN -> ToyTarget(type, x, y, vx, vy, dragging, yarnRadiusPx)
            ToyType.LASER -> ToyTarget(type, x, y, vx, vy, dragging, 14f * density * toyScale)
            ToyType.BUTTERFLY -> ToyTarget(type, x, y, vx, vy, dragging, 18f * density * toyScale)
        }
    }

    /** El gato ha golpeado o saltado a por el juguete. */
    fun onCatInteract(catX: Float, catY: Float, catFacingRight: Boolean, isAirborne: Boolean) {
        val type = activeType ?: return
        if (!attached) return
        val now = SystemClock.uptimeMillis()

        when (type) {
            ToyType.YARN -> {
                if (dragging) return
                if (motionMode == MotionMode.FULL_SCREEN) {
                    // Empuje en 2D alejándolo del gato, con una ligera variación de ángulo.
                    var dx = x - catX
                    var dy = y - catY
                    val d = hypot(dx, dy)
                    if (d < 4f) {
                        dx = if (catFacingRight) 1f else -1f
                        dy = (rng.nextFloat() - 0.5f) * 0.8f
                    } else {
                        dx /= d
                        dy /= d
                    }
                    val jitter = (rng.nextFloat() - 0.5f) * 0.55
                    val jx = (dx * cos(jitter) - dy * sin(jitter)).toFloat()
                    val jy = (dx * sin(jitter) + dy * cos(jitter)).toFloat()
                    val speed = (300f + rng.nextFloat() * 240f) * density
                    vx = jx * speed
                    vy = jy * speed
                } else {
                    val dir = when {
                        x > catX + 4f -> 1f
                        x < catX - 4f -> -1f
                        catFacingRight -> 1f
                        else -> -1f
                    }
                    vx = dir * (270f + rng.nextFloat() * 210f) * density
                    vy = -(if (isAirborne) 220f else 170f + rng.nextFloat() * 140f) * density
                }
                lastFrameTime = now
                scheduleFrame()
            }
            ToyType.FEATHER -> {
                val dir = if (catFacingRight) 1f else -1f
                pendulumOmega = (pendulumOmega + dir * (5.2f + rng.nextFloat() * 2.5f)).coerceIn(-11f, 11f)
                lastFrameTime = now
                scheduleFrame()
            }
            ToyType.BUTTERFLY -> {
                // La mariposa siempre esquiva a Michi suavemente: nunca la atrapa del todo.
                var dx = x - catX
                var dy = y - catY
                val d = hypot(dx, dy)
                if (d < 4f) {
                    dx = if (catFacingRight) 1f else -1f
                    dy = -0.7f
                } else {
                    dx /= d
                    dy /= d
                }
                val escapeDist = (130f + rng.nextFloat() * 140f) * density
                val minX = bounds.left + winW * 0.7f
                val maxX = (bounds.right - winW * 0.7f).coerceAtLeast(minX)
                val minY = bounds.top + winH * 0.8f
                val maxY = (bounds.bottom - 95f * density).coerceAtLeast(minY)
                butterflyTargetX = (x + dx * escapeDist).coerceIn(minX, maxX)
                butterflyTargetY = if (motionMode == MotionMode.FULL_SCREEN) {
                    (y + dy * escapeDist).coerceIn(minY, maxY)
                } else {
                    (min(y, catY) - (95f + rng.nextFloat() * 110f) * density).coerceIn(minY, maxY)
                }
                vx = dx * 220f * density
                vy = (if (motionMode == MotionMode.FULL_SCREEN) dy else -0.9f) * 220f * density
                butterflyFacingRight = vx >= 0f
                lastFrameTime = now
                scheduleFrame()
            }
            ToyType.LASER -> {
                if (laserAutoMove && !dragging) {
                    laserPauseUntil = now + 120L
                    pickNextLaserTarget()
                }
            }
        }
    }

    // ---------------------------------------------------------------------------------
    // Bucle de física y animación
    // ---------------------------------------------------------------------------------

    private fun step() {
        val type = activeType ?: return
        if (paused || !attached) return
        val now = SystemClock.uptimeMillis()
        val rawDt = (now - lastFrameTime).coerceAtLeast(1L)
        lastFrameTime = now
        val dt = min(rawDt, 40L) / 1000f

        when (type) {
            ToyType.LASER -> stepLaser(dt, now)
            ToyType.YARN -> stepYarn(dt)
            ToyType.FEATHER -> stepFeather(dt)
            ToyType.BUTTERFLY -> stepButterfly(dt, now)
        }

        if (!attached) return
        syncWindowPosition()
        view?.invalidate()

        if (needsContinuousLoop()) {
            scheduleFrame()
        }
    }

    private fun stepLaser(dt: Float, now: Long) {
        if (dragging) return
        if (laserAutoMove) {
            if (now - laserAutoStart >= LASER_AUTO_DURATION_MS) {
                dismissToy()
                return
            }
            if (now < laserPauseUntil) {
                vx = 0f
                vy = 0f
                return
            }
            val dx = laserTargetX - x
            val dy = laserTargetY - y
            val dist = hypot(dx, dy)
            val speed = 260f * density
            if (dist < 14f * density) {
                x = laserTargetX
                y = laserTargetY
                vx = 0f
                vy = 0f
                laserPauseUntil = now + 260L + rng.nextInt(520)
                pickNextLaserTarget()
            } else {
                vx = (dx / dist) * speed
                vy = (dy / dist) * speed
                x += vx * dt
                y += vy * dt
                clampPosition()
            }
        }
    }

    private fun pickNextLaserTarget() {
        val marginX = 36f * density
        val minX = bounds.left + marginX
        val maxX = (bounds.right - marginX).coerceAtLeast(minX)

        if (motionMode == MotionMode.FULL_SCREEN) {
            val marginY = 44f * density
            val minY = bounds.top + marginY
            val maxY = (bounds.bottom - marginY).coerceAtLeast(minY)
            laserTargetX = minX + rng.nextFloat() * (maxX - minX)
            laserTargetY = minY + rng.nextFloat() * (maxY - minY)
        } else {
            val floorBandY = bounds.bottom - (26f + rng.nextFloat() * 78f) * density
            laserTargetX = minX + rng.nextFloat() * (maxX - minX)
            laserTargetY = floorBandY.coerceIn(bounds.top + 36f * density, bounds.bottom - 20f * density)
        }
    }

    private fun stepYarn(dt: Float) {
        if (dragging) return
        val minX = bounds.left + yarnRadiusPx
        val maxX = (bounds.right - yarnRadiusPx).coerceAtLeast(minX)
        val minY = bounds.top + yarnRadiusPx
        val maxY = (bounds.bottom - yarnRadiusPx).coerceAtLeast(minY)

        if (motionMode == MotionMode.FULL_SCREEN) {
            // Rodadura libre en 2D con rozamiento, sin gravedad hacia abajo.
            x += vx * dt
            y += vy * dt

            if (x < minX) {
                x = minX
                vx = abs(vx) * 0.72f
            } else if (x > maxX) {
                x = maxX
                vx = -abs(vx) * 0.72f
            }
            if (y < minY) {
                y = minY
                vy = abs(vy) * 0.72f
            } else if (y > maxY) {
                y = maxY
                vy = -abs(vy) * 0.72f
            }

            val speed = hypot(vx, vy)
            val decel = YARN_2D_FRICTION_DP * density * dt
            if (speed <= decel || speed < 8f * density) {
                vx = 0f
                vy = 0f
            } else {
                val factor = (speed - decel) / speed
                vx *= factor
                vy *= factor
                if (yarnRadiusPx > 1f) {
                    val sign = if (abs(vx) >= abs(vy)) (if (vx >= 0f) 1f else -1f) else (if (vy >= 0f) 1f else -1f)
                    yarnAngleDeg = (yarnAngleDeg + sign * (speed * dt / yarnRadiusPx) * (180f / PI.toFloat())) % 360f
                }
            }
            return
        }

        // Modo solo parte inferior: gravedad + rebotes + rodadura.
        vy += YARN_GRAVITY_DP * density * dt
        vx *= (1f - 0.25f * dt).coerceAtLeast(0f)
        x += vx * dt
        y += vy * dt

        if (x < minX) {
            x = minX
            vx = abs(vx) * 0.68f
        } else if (x > maxX) {
            x = maxX
            vx = -abs(vx) * 0.68f
        }

        if (y < minY) {
            y = minY
            vy = abs(vy) * 0.6f
        } else if (y >= maxY) {
            y = maxY
            if (abs(vy) > 85f * density) {
                vy = -abs(vy) * 0.55f
                vx *= 0.90f
            } else {
                vy = 0f
                val decel = YARN_FRICTION_DP * density * dt
                vx = when {
                    abs(vx) <= decel -> 0f
                    vx > 0f -> vx - decel
                    else -> vx + decel
                }
            }
        }

        if (yarnRadiusPx > 1f) {
            yarnAngleDeg = (yarnAngleDeg + (vx * dt / yarnRadiusPx) * (180f / PI.toFloat())) % 360f
        }
    }

    private fun stepFeather(dt: Float) {
        val handVx = if (dragging) (x - prevHandX) / dt else 0f
        val handAccX = if (dragging) ((handVx - prevHandVx) / dt).coerceIn(-6000f * density, 6000f * density) else 0f
        prevHandX = x
        prevHandVx = handVx * 0.65f + prevHandVx * 0.35f

        val gOverL = (1950f * density) / cordLengthPx.coerceAtLeast(24f)
        val angularAcc = -gOverL * sin(pendulumAngle.toDouble()).toFloat() -
            2.4f * pendulumOmega -
            (handAccX / cordLengthPx.coerceAtLeast(24f)) * cos(pendulumAngle.toDouble()).toFloat() * 0.45f
        pendulumOmega = (pendulumOmega + angularAcc * dt).coerceIn(-12f, 12f)
        pendulumAngle = (pendulumAngle + pendulumOmega * dt).coerceIn(-0.92f, 0.92f)

        if (!dragging && abs(pendulumAngle) < 0.012f && abs(pendulumOmega) < 0.035f) {
            pendulumAngle = 0f
            pendulumOmega = 0f
        }
    }

    private fun stepButterfly(dt: Float, now: Long) {
        if (dragging) return
        butterflyPhase += dt * 7.5f

        if (!butterflyLeaving && now - spawnTime >= butterflyLifetimeMs) {
            butterflyLeaving = true
            butterflyLeaveSide = if (x < bounds.exactCenterX()) -1 else 1
            butterflyTargetX = if (butterflyLeaveSide < 0) bounds.left - winW.toFloat() else bounds.right + winW.toFloat()
            butterflyTargetY = bounds.top + bounds.height() * 0.22f
        }

        val dx = butterflyTargetX - x
        val dy = butterflyTargetY - y
        val dist = hypot(dx, dy)

        if (butterflyLeaving) {
            val leaveSpeed = 190f * density
            if (dist > 1f) {
                vx = (dx / dist) * leaveSpeed
                vy = (dy / dist) * leaveSpeed
            }
            x += vx * dt
            y += vy * dt
            butterflyFacingRight = vx >= 0f
            if (x < bounds.left - winW * 0.7f || x > bounds.right + winW * 0.7f) {
                dismissToy()
            }
            return
        }

        if (dist < 28f * density) {
            pickNextButterflyTarget()
        } else {
            val desiredSpeed = 115f * density
            val dvx = (dx / dist) * desiredSpeed
            val dvy = (dy / dist) * desiredSpeed + sin(butterflyPhase.toDouble()).toFloat() * 48f * density
            val steer = min(1f, dt * 3.4f)
            vx += (dvx - vx) * steer
            vy += (dvy - vy) * steer
            x += vx * dt
            y += vy * dt
            if (abs(vx) > 12f * density) butterflyFacingRight = vx > 0f
            clampPosition()
        }
    }

    private fun pickNextButterflyTarget() {
        val padX = winW * 0.75f
        val minX = bounds.left + padX
        val maxX = (bounds.right - padX).coerceAtLeast(minX)
        val minY = bounds.top + winH * 0.9f
        val bottomMargin = if (motionMode == MotionMode.FULL_SCREEN) 56f else 95f
        val maxY = (bounds.bottom - bottomMargin * density * toyScale).coerceAtLeast(minY)
        butterflyTargetX = minX + rng.nextFloat() * (maxX - minX)
        butterflyTargetY = minY + rng.nextFloat() * (maxY - minY)
    }

    private fun needsContinuousLoop(): Boolean = when (activeType) {
        ToyType.LASER -> laserAutoMove || dragging
        ToyType.YARN -> !dragging && (
            hypot(vx, vy) > 6f * density ||
                (motionMode == MotionMode.BOTTOM_ONLY && y < bounds.bottom - yarnRadiusPx - 1f)
            )
        ToyType.FEATHER -> dragging || abs(pendulumAngle) >= 0.012f || abs(pendulumOmega) >= 0.035f
        ToyType.BUTTERFLY -> !dragging
        null -> false
    }

    // ---------------------------------------------------------------------------------
    // Gestos sobre el juguete (arrastrar, lanzar y pulsación larga para cerrar con X)
    // ---------------------------------------------------------------------------------

    private fun onToyTouch(event: MotionEvent): Boolean {
        val type = activeType ?: return false
        val now = SystemClock.uptimeMillis()

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                lastUserTouchTime = now
                scheduleInactivityCheck()

                if (showClose && isInsideCloseBadge(event.x, event.y)) {
                    dismissToy()
                    return true
                }

                velocityTracker?.recycle()
                velocityTracker = VelocityTracker.obtain()
                trackVelocity(event)
                downRawX = event.rawX
                downRawY = event.rawY
                grabDx = x - event.rawX
                grabDy = y - event.rawY
                movedBeyondSlop = false

                handler.removeCallbacks(longPressCloseRunnable)
                handler.postDelayed(longPressCloseRunnable, LONG_PRESS_CLOSE_MS)
            }

            MotionEvent.ACTION_MOVE -> {
                lastUserTouchTime = now
                trackVelocity(event)
                if (!movedBeyondSlop && hypot(event.rawX - downRawX, event.rawY - downRawY) > touchSlop) {
                    movedBeyondSlop = true
                    dragging = true
                    handler.removeCallbacks(longPressCloseRunnable)
                    if (showClose) {
                        showClose = false
                        handler.removeCallbacks(hideCloseRunnable)
                    }
                    if (type == ToyType.LASER) {
                        laserAutoMove = false
                    }
                    lastFrameTime = now
                    scheduleFrame()
                }
                if (dragging) {
                    x = event.rawX + grabDx
                    y = event.rawY + grabDy
                    clampPosition()
                    syncWindowPosition()
                    view?.invalidate()
                }
            }

            MotionEvent.ACTION_UP -> {
                handler.removeCallbacks(longPressCloseRunnable)
                trackVelocity(event)
                lastUserTouchTime = now
                scheduleInactivityCheck()

                if (dragging) {
                    dragging = false
                    val tracker = velocityTracker
                    tracker?.computeCurrentVelocity(1000)
                    val tvx = (tracker?.xVelocity ?: 0f).coerceIn(-2200f * density, 2200f * density)
                    val tvy = (tracker?.yVelocity ?: 0f).coerceIn(-2200f * density, 2200f * density)
                    when (type) {
                        ToyType.YARN -> {
                            vx = tvx
                            vy = tvy
                        }
                        ToyType.LASER -> {
                            laserAutoMove = true
                            laserAutoStart = now
                            laserPauseUntil = now + 220L
                            pickNextLaserTarget()
                        }
                        ToyType.BUTTERFLY -> {
                            vx = tvx * 0.25f
                            vy = tvy * 0.25f
                            pickNextButterflyTarget()
                        }
                        ToyType.FEATHER -> Unit
                    }
                    lastFrameTime = now
                    if (needsContinuousLoop()) scheduleFrame()
                } else if (!showClose && type == ToyType.BUTTERFLY) {
                    pickNextButterflyTarget()
                }
                velocityTracker?.recycle()
                velocityTracker = null
            }

            MotionEvent.ACTION_CANCEL -> {
                handler.removeCallbacks(longPressCloseRunnable)
                dragging = false
                velocityTracker?.recycle()
                velocityTracker = null
            }
        }
        return true
    }

    private fun isInsideCloseBadge(localX: Float, localY: Float): Boolean {
        val hit = 28f * density
        return localX >= winW - hit && localY <= hit
    }

    private fun trackVelocity(event: MotionEvent) {
        val tracker = velocityTracker ?: return
        val copy = MotionEvent.obtain(event)
        copy.setLocation(event.rawX, event.rawY)
        tracker.addMovement(copy)
        copy.recycle()
    }

    // ---------------------------------------------------------------------------------
    // Posicionamiento de ventana y temporizadores
    // ---------------------------------------------------------------------------------

    private fun featherAnchorY(): Float = y + 18f * density * toyScale

    private fun clampPosition() {
        when (activeType) {
            ToyType.FEATHER -> {
                val minX = bounds.left + winW * 0.35f
                val maxX = (bounds.right - winW * 0.35f).coerceAtLeast(minX)
                val minY = bounds.top + 8f * density
                val maxY = (bounds.bottom - cordLengthPx - 28f * density * toyScale).coerceAtLeast(minY)
                x = x.coerceIn(minX, maxX)
                y = y.coerceIn(minY, maxY)
            }
            ToyType.YARN -> {
                val minX = bounds.left + yarnRadiusPx
                val maxX = (bounds.right - yarnRadiusPx).coerceAtLeast(minX)
                val minY = bounds.top + yarnRadiusPx
                val maxY = (bounds.bottom - yarnRadiusPx).coerceAtLeast(minY)
                x = x.coerceIn(minX, maxX)
                y = y.coerceIn(minY, maxY)
            }
            ToyType.LASER -> {
                val pad = 16f * density
                val minX = bounds.left + pad
                val maxX = (bounds.right - pad).coerceAtLeast(minX)
                val minY = bounds.top + pad
                val maxY = (bounds.bottom - pad).coerceAtLeast(minY)
                x = x.coerceIn(minX, maxX)
                y = y.coerceIn(minY, maxY)
            }
            ToyType.BUTTERFLY -> {
                if (!butterflyLeaving) {
                    val padX = winW * 0.45f
                    val padY = winH * 0.45f
                    val minX = bounds.left + padX
                    val maxX = (bounds.right - padX).coerceAtLeast(minX)
                    val minY = bounds.top + padY
                    val maxY = (bounds.bottom - padY).coerceAtLeast(minY)
                    x = x.coerceIn(minX, maxX)
                    y = y.coerceIn(minY, maxY)
                }
            }
            null -> Unit
        }
    }

    private fun updateLayoutCoords(lp: WindowManager.LayoutParams) {
        when (activeType) {
            ToyType.FEATHER -> {
                lp.x = (x - winW / 2f).roundToInt()
                lp.y = y.roundToInt()
            }
            else -> {
                lp.x = (x - winW / 2f).roundToInt()
                lp.y = (y - winH / 2f).roundToInt()
            }
        }
    }

    private fun syncWindowPosition() {
        val lp = params ?: return
        val v = view ?: return
        if (!attached) return
        val prevX = lp.x
        val prevY = lp.y
        updateLayoutCoords(lp)
        if (lp.x != prevX || lp.y != prevY) {
            try {
                windowManager.updateViewLayout(v, lp)
            } catch (e: RuntimeException) {
                Log.w(TAG, "No se pudo mover la ventana del juguete $activeType; se retira", e)
                dismissToy()
            }
        }
    }

    private fun scheduleFrame() {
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

    private fun scheduleInactivityCheck() {
        handler.removeCallbacks(inactivityRunnable)
        val type = activeType ?: return
        if (type == ToyType.BUTTERFLY) return
        val remaining = (lastUserTouchTime + INACTIVITY_TIMEOUT_MS - SystemClock.uptimeMillis())
            .coerceAtLeast(1_000L)
        handler.postDelayed(inactivityRunnable, remaining)
    }

    private fun scheduleAutoButterfly() {
        handler.removeCallbacks(autoButterflyRunnable)
        if (!autoButterflyEnabled || paused || activeType != null) return
        val delay = AUTO_BUTTERFLY_MIN_MS + rng.nextLong(AUTO_BUTTERFLY_MAX_MS - AUTO_BUTTERFLY_MIN_MS)
        handler.postDelayed(autoButterflyRunnable, delay)
    }

    private fun trySpawnAutoButterfly() {
        if (!autoButterflyEnabled || paused || activeType != null) return
        if (isCatBusy()) {
            handler.postDelayed(autoButterflyRunnable, 60_000L)
            return
        }
        spawnToy(ToyType.BUTTERFLY, userSummoned = false)
    }

    // ---------------------------------------------------------------------------------
    // Vista del juguete (pixel art cálido + insignia X al mantener pulsado)
    // ---------------------------------------------------------------------------------

    @SuppressLint("ViewConstructor")
    private inner class ToyView(context: Context) : View(context) {
        private val pixelPaint = Paint().apply {
            isFilterBitmap = false
            isAntiAlias = false
        }
        private val cordPaint = Paint().apply {
            color = 0xFF8C6B4F.toInt()
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            isAntiAlias = true
        }
        private val cordShadowPaint = Paint().apply {
            color = 0xFF3B2A1A.toInt()
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            isAntiAlias = true
        }
        private val cordPath = Path()
        private val dst = RectF()

        init {
            isFocusable = false
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }

        override fun onDraw(canvas: Canvas) {
            val type = activeType ?: return
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return

            when (type) {
                ToyType.LASER -> drawLaser(canvas, w, h)
                ToyType.YARN -> drawYarn(canvas, w, h)
                ToyType.FEATHER -> drawFeather(canvas, w, h)
                ToyType.BUTTERFLY -> drawButterfly(canvas, w, h)
            }

            if (showClose) {
                val badgeSize = 20f * density
                dst.set(w - badgeSize - 2f * density, 2f * density, w - 2f * density, 2f * density + badgeSize)
                canvas.drawBitmap(ToySprites.closeBadge, null, dst, pixelPaint)
            }
        }

        private fun drawLaser(canvas: Canvas, w: Float, h: Float) {
            val frames = ToySprites.laserFrames
            val idx = ((SystemClock.uptimeMillis() / 180L) % frames.size).toInt()
            val bmp = frames[idx]
            val dotSize = 24f * density * toyScale
            val ratio = bmp.height.toFloat() / bmp.width.toFloat()
            val dw = dotSize
            val dh = dotSize * ratio
            dst.set((w - dw) / 2f, (h - dh) / 2f, (w + dw) / 2f, (h + dh) / 2f)
            canvas.drawBitmap(bmp, null, dst, pixelPaint)
        }

        private fun drawYarn(canvas: Canvas, w: Float, h: Float) {
            val bmp = ToySprites.yarnBall
            val d = yarnRadiusPx * 2f
            val save = canvas.save()
            canvas.translate(w / 2f, h / 2f)
            canvas.rotate(yarnAngleDeg)
            dst.set(-d / 2f, -d / 2f, d / 2f, d / 2f)
            canvas.drawBitmap(bmp, null, dst, pixelPaint)
            canvas.restoreToCount(save)
        }

        private fun drawFeather(canvas: Canvas, w: Float, h: Float) {
            val anchorX = w / 2f
            val anchorY = 18f * density * toyScale
            val tipX = anchorX + sin(pendulumAngle.toDouble()).toFloat() * cordLengthPx
            val tipY = anchorY + cos(pendulumAngle.toDouble()).toFloat() * cordLengthPx

            val midX = (anchorX + tipX) / 2f - pendulumOmega * 1.6f * density
            val midY = (anchorY + tipY) / 2f + 4f * density
            cordPath.reset()
            cordPath.moveTo(anchorX, anchorY)
            cordPath.quadTo(midX, midY, tipX, tipY)
            cordShadowPaint.strokeWidth = 3.2f * density
            cordPaint.strokeWidth = 1.6f * density
            canvas.drawPath(cordPath, cordShadowPaint)
            canvas.drawPath(cordPath, cordPaint)

            val wandW = 24f * density * toyScale
            val wandH = wandW * (ToySprites.wandTip.height.toFloat() / ToySprites.wandTip.width.toFloat())
            dst.set(anchorX - wandW / 2f, anchorY - wandH * 0.78f, anchorX + wandW / 2f, anchorY + wandH * 0.22f)
            canvas.drawBitmap(ToySprites.wandTip, null, dst, pixelPaint)

            val fBmp = ToySprites.feather
            val fw = 28f * density * toyScale
            val fh = fw * (fBmp.height.toFloat() / fBmp.width.toFloat())
            val save = canvas.save()
            canvas.translate(tipX, tipY)
            canvas.rotate(-pendulumAngle * (180f / PI.toFloat()) * 0.85f)
            dst.set(-fw / 2f, -2f * density, fw / 2f, fh - 2f * density)
            canvas.drawBitmap(fBmp, null, dst, pixelPaint)
            canvas.restoreToCount(save)
        }

        private fun drawButterfly(canvas: Canvas, w: Float, h: Float) {
            val frames = ToySprites.butterflyFrames
            val cycle = intArrayOf(0, 1, 2, 1)
            val idx = cycle[((SystemClock.uptimeMillis() / 95L) % cycle.size).toInt()]
            val bmp = frames[idx]
            val bw = 40f * density * toyScale
            val bh = bw * (bmp.height.toFloat() / bmp.width.toFloat())
            val save = canvas.save()
            canvas.translate(w / 2f, h / 2f)
            if (!butterflyFacingRight) canvas.scale(-1f, 1f)
            val tilt = (vy / (280f * density)).coerceIn(-0.3f, 0.3f) * 24f
            canvas.rotate(tilt)
            dst.set(-bw / 2f, -bh / 2f, bw / 2f, bh / 2f)
            canvas.drawBitmap(bmp, null, dst, pixelPaint)
            canvas.restoreToCount(save)
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent): Boolean = onToyTouch(event)
    }

    private companion object {
        const val TAG = "ToyManager"
        const val INACTIVITY_TIMEOUT_MS = 30_000L
        const val LASER_AUTO_DURATION_MS = 12_000L
        const val LONG_PRESS_CLOSE_MS = 450L
        const val CLOSE_VISIBLE_MS = 4_500L
        const val AUTO_BUTTERFLY_MIN_MS = 150_000L // 2,5 min
        const val AUTO_BUTTERFLY_MAX_MS = 330_000L // 5,5 min
        const val YARN_GRAVITY_DP = 1800f
        const val YARN_FRICTION_DP = 240f
        const val YARN_2D_FRICTION_DP = 480f
    }
}
