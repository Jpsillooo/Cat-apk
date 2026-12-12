package com.catapk.michi

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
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
import android.view.Display
import android.view.WindowManager

/**
 * Servicio en primer plano que mantiene al gato en una ventana superpuesta
 * (TYPE_APPLICATION_OVERLAY) por encima del resto de apps.
 */
class PetService : Service() {

    companion object {
        private const val CHANNEL_ID = "michi"
        private const val NOTIFICATION_ID = 1
        private const val ACTION_STOP = "com.catapk.michi.action.STOP"

        /** Para que la pantalla de ajustes sepa si el gato está fuera. */
        @Volatile
        var isRunning = false
            private set

        fun start(context: Context) {
            context.startForegroundService(Intent(context, PetService::class.java))
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, PetService::class.java))
        }
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private var controller: CatController? = null

    private val prefsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == PetPrefs.KEY_SIZE || key == PetPrefs.KEY_SPEED) {
            controller?.setSettings(PetPrefs.sizePercent(this), PetPrefs.speedPercent(this))
        }
    }

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_SCREEN_OFF -> controller?.pause()
                Intent.ACTION_SCREEN_ON -> controller?.resume()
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
        if (!goForeground() || !Settings.canDrawOverlays(this)) {
            stopSelf()
            return
        }

        val displayManager = getSystemService(DisplayManager::class.java)
        // En Android 11+ las ventanas superpuestas se crean desde un "window context".
        val windowContext: Context = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val display = displayManager.getDisplay(Display.DEFAULT_DISPLAY)
            createDisplayContext(display)
                .createWindowContext(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null)
        } else {
            this
        }
        val windowManager = windowContext.getSystemService(WindowManager::class.java)

        controller = CatController(windowContext, windowManager) {
            // Se ha perdido la ventana (p. ej. permiso retirado): paramos limpiamente.
            mainHandler.post { stopSelf() }
        }.also {
            it.start(PetPrefs.sizePercent(this), PetPrefs.speedPercent(this))
        }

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
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        controller?.onScreenChanged()
    }

    override fun onDestroy() {
        isRunning = false
        controller?.let {
            it.destroy()
            PetPrefs.prefs(this).unregisterOnSharedPreferenceChangeListener(prefsListener)
            getSystemService(DisplayManager::class.java).unregisterDisplayListener(displayListener)
            try {
                unregisterReceiver(screenReceiver)
            } catch (_: IllegalArgumentException) {
            }
        }
        controller = null
        mainHandler.removeCallbacksAndMessages(null)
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
            // ForegroundServiceStartNotAllowedException (Android 12+) hereda de IllegalStateException.
            false
        }
    }
}
