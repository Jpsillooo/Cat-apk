package com.catapk.michi

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.drawable.Icon
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.service.quicksettings.TileService
import android.util.Log
import android.view.Display
import android.view.WindowManager
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Servicio en primer plano que mantiene a Michi y a su juguete activo en ventanas
 * superpuestas (`TYPE_APPLICATION_OVERLAY`) por encima del resto de apps.
 */
class PetService : Service() {

    companion object {
        private const val TAG = "PetService"
        private const val CHANNEL_ID = "michi"
        private const val NOTIFICATION_ID = 1
        private const val ACTION_STOP = "com.catapk.michi.action.STOP"
        private const val ACTION_SPAWN_TOY = "com.catapk.michi.action.SPAWN_TOY"
        private const val ACTION_CLEAR_TOY = "com.catapk.michi.action.CLEAR_TOY"
        private const val EXTRA_TOY_TYPE = "toy_type"

        /** Para que la pantalla de ajustes y el acceso rápido sepan si Michi está suelto. */
        @Volatile
        var isRunning = false
            private set

        /** Juguete actualmente activo en pantalla, o null si no hay ninguno. */
        @Volatile
        var activeToy: ToyType? = null
            private set

        private val stateListeners = CopyOnWriteArrayList<() -> Unit>()

        fun addStateListener(listener: () -> Unit) {
            stateListeners.addIfAbsent(listener)
        }

        fun removeStateListener(listener: () -> Unit) {
            stateListeners.remove(listener)
        }

        private fun notifyStateChanged(context: Context) {
            for (listener in stateListeners) listener()
            try {
                TileService.requestListeningState(
                    context.applicationContext,
                    ComponentName(context.applicationContext, MichiTileService::class.java),
                )
            } catch (e: RuntimeException) {
                Log.w(TAG, "No se pudo actualizar el mosaico de Ajustes rápidos", e)
            }
        }

        fun start(context: Context) {
            context.startForegroundService(Intent(context, PetService::class.java))
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, PetService::class.java))
        }

        /** Saca un juguete (y suelta a Michi primero si todavía estaba descansando). */
        fun spawnToy(context: Context, type: ToyType) {
            val intent = Intent(context, PetService::class.java)
                .setAction(ACTION_SPAWN_TOY)
                .putExtra(EXTRA_TOY_TYPE, type.name)
            context.startForegroundService(intent)
        }

        /** Retira el juguete activo sin guardar a Michi. */
        fun clearToy(context: Context) {
            if (!isRunning) return
            val intent = Intent(context, PetService::class.java).setAction(ACTION_CLEAR_TOY)
            context.startService(intent)
        }
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private var controller: CatController? = null
    private var toyManager: ToyManager? = null

    private val prefsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        when (key) {
            PetPrefs.KEY_SIZE, PetPrefs.KEY_SPEED, PetPrefs.KEY_MOTION_MODE -> {
                val mode = PetPrefs.motionMode(this)
                controller?.setSettings(PetPrefs.sizePercent(this), PetPrefs.speedPercent(this), mode)
                toyManager?.setSettings(PetPrefs.autoButterfly(this), mode)
            }
            PetPrefs.KEY_AUTO_BUTTERFLY -> {
                toyManager?.setSettings(PetPrefs.autoButterfly(this), PetPrefs.motionMode(this))
            }
        }
    }

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    controller?.pause()
                    toyManager?.pause()
                }
                Intent.ACTION_SCREEN_ON -> {
                    controller?.resume()
                    toyManager?.resume()
                }
            }
        }
    }

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = Unit
        override fun onDisplayRemoved(displayId: Int) = Unit
        override fun onDisplayChanged(displayId: Int) {
            if (displayId == Display.DEFAULT_DISPLAY) controller?.onScreenChanged()
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        activeToy = null
        if (!goForeground() || !Settings.canDrawOverlays(this)) {
            isRunning = false
            notifyStateChanged(this)
            stopSelf()
            return
        }

        val displayManager = getSystemService(DisplayManager::class.java)
        val windowContext: Context = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val display = displayManager.getDisplay(Display.DEFAULT_DISPLAY)
            createDisplayContext(display)
                .createWindowContext(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null)
        } else {
            this
        }
        val windowManager = windowContext.getSystemService(WindowManager::class.java)

        val mode = PetPrefs.motionMode(this)
        val autoButterfly = PetPrefs.autoButterfly(this)

        val cat = CatController(windowContext, windowManager) {
            mainHandler.post { stopSelf() }
        }
        val toys = ToyManager(
            context = windowContext,
            windowManager = windowManager,
            boundsProvider = { cat.getVisibleBounds() },
            isCatBusy = { cat.isBusyForAutoToy() },
            onActiveToyChanged = { type, userSummoned ->
                activeToy = type
                cat.onToyChanged(userSummoned)
                notifyStateChanged(this)
            },
        )
        cat.toyTargetProvider = { toys.currentTarget() }
        cat.onToyInteract = { cx, cy, right, air -> toys.onCatInteract(cx, cy, right, air) }
        cat.onBoundsChanged = { rect -> toys.updateBounds(rect) }

        controller = cat
        toyManager = toys

        cat.start(PetPrefs.sizePercent(this), PetPrefs.speedPercent(this), mode)
        toys.start(autoButterfly, mode)

        PetPrefs.prefs(this).registerOnSharedPreferenceChangeListener(prefsListener)
        displayManager.registerDisplayListener(displayListener, mainHandler)
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(screenReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(screenReceiver, filter)
        }
        notifyStateChanged(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_SPAWN_TOY -> {
                val typeName = intent.getStringExtra(EXTRA_TOY_TYPE)
                val type = typeName?.let { runCatching { ToyType.valueOf(it) }.getOrNull() }
                if (type != null) {
                    toyManager?.spawnToy(type, userSummoned = true)
                }
            }
            ACTION_CLEAR_TOY -> {
                toyManager?.dismissToy()
            }
        }
        return START_STICKY
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        controller?.onScreenChanged()
    }

    override fun onDestroy() {
        isRunning = false
        activeToy = null
        toyManager?.destroy()
        toyManager = null
        controller?.let {
            it.destroy()
            PetPrefs.prefs(this).unregisterOnSharedPreferenceChangeListener(prefsListener)
            getSystemService(DisplayManager::class.java).unregisterDisplayListener(displayListener)
            try {
                unregisterReceiver(screenReceiver)
            } catch (e: IllegalArgumentException) {
                Log.w(TAG, "Receptor de pantalla ya desregistrado", e)
            }
        }
        controller = null
        mainHandler.removeCallbacksAndMessages(null)
        notifyStateChanged(this)
        super.onDestroy()
    }

    /** Devuelve false si el sistema no deja arrancar en primer plano (p. ej. reinicio en segundo plano). */
    private fun goForeground(): Boolean {
        val manager = getSystemService(NotificationManager::class.java)
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.notification_channel),
            NotificationManager.IMPORTANCE_MIN,
        ).apply {
            description = getString(R.string.notification_channel_desc)
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)

        val openSettings = PendingIntent.getActivity(
            this, 0,
            Intent(this, SettingsActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val openToys = PendingIntent.getActivity(
            this, 2,
            Intent(this, ToyPickerActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val stop = PendingIntent.getService(
            this, 1,
            Intent(this, PetService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val notification = Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_paw)
            .setContentTitle(getString(R.string.notification_title))
            .setContentText(getString(R.string.notification_text))
            .setContentIntent(openSettings)
            .setOngoing(true)
            .setShowWhen(false)
            .addAction(
                Notification.Action.Builder(
                    Icon.createWithResource(this, R.drawable.ic_toys),
                    getString(R.string.notification_toys),
                    openToys,
                ).build()
            )
            .addAction(
                Notification.Action.Builder(null as Icon?, getString(R.string.notification_stop), stop).build()
            )
            .build()

        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
            true
        } catch (e: IllegalStateException) {
            Log.w(TAG, "El sistema impidió iniciar el servicio en primer plano", e)
            false
        }
    }
}
