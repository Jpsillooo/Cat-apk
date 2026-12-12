package com.catapk.michi

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast

/**
 * Pantalla mínima de ajustes: conceder el permiso de superposición,
 * soltar/guardar al gato y ajustar tamaño y velocidad.
 */
class SettingsActivity : Activity() {

    private lateinit var statusText: TextView
    private lateinit var toggleButton: Button
    private lateinit var permissionText: TextView
    private lateinit var permissionButton: Button
    private lateinit var sizeValue: TextView
    private lateinit var speedValue: TextView
    private lateinit var preview: CatPreviewView

    /** Si el usuario pulsa "Soltar" sin permiso, lo soltamos al volver con el permiso. */
    private var startAfterPermission = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)

        // Desde Android 15 la app se dibuja de borde a borde: respetamos las barras del sistema.
        val root = findViewById<android.view.View>(R.id.root)
        root.setOnApplyWindowInsetsListener { v, insets ->
            @Suppress("DEPRECATION")
            v.setPadding(
                insets.systemWindowInsetLeft,
                insets.systemWindowInsetTop,
                insets.systemWindowInsetRight,
                insets.systemWindowInsetBottom,
            )
            insets
        }

        statusText = findViewById(R.id.status_text)
        toggleButton = findViewById(R.id.toggle_button)
        permissionText = findViewById(R.id.permission_text)
        permissionButton = findViewById(R.id.permission_button)
        sizeValue = findViewById(R.id.size_value)
        speedValue = findViewById(R.id.speed_value)
        preview = findViewById(R.id.preview)

        startAfterPermission = savedInstanceState?.getBoolean(KEY_START_AFTER, false) ?: false

        toggleButton.setOnClickListener { onToggle() }
        permissionButton.setOnClickListener { openOverlaySettings() }

        setupSeekBar(
            findViewById(R.id.size_seek), sizeValue,
            PetPrefs.SIZE_MIN, PetPrefs.SIZE_MAX, PetPrefs.sizePercent(this),
        ) { value ->
            PetPrefs.setSizePercent(this, value)
            preview.sizePercent = value
        }
        setupSeekBar(
            findViewById(R.id.speed_seek), speedValue,
            PetPrefs.SPEED_MIN, PetPrefs.SPEED_MAX, PetPrefs.speedPercent(this),
        ) { value -> PetPrefs.setSpeedPercent(this, value) }
        preview.sizePercent = PetPrefs.sizePercent(this)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(KEY_START_AFTER, startAfterPermission)
    }

    override fun onResume() {
        super.onResume()
        if (startAfterPermission && Settings.canDrawOverlays(this)) {
            startAfterPermission = false
            startPet()
        }
        updateUi()
    }

    private fun onToggle() {
        if (PetService.isRunning) {
            PetService.stop(this)
            updateUi(runningOverride = false)
        } else if (!Settings.canDrawOverlays(this)) {
            startAfterPermission = true
            openOverlaySettings()
        } else {
            startPet()
        }
    }

    private fun startPet() {
        requestNotificationPermissionOnce()
        PetService.start(this)
        updateUi(runningOverride = true)
    }

    private fun updateUi(runningOverride: Boolean? = null) {
        val granted = Settings.canDrawOverlays(this)
        val running = runningOverride ?: PetService.isRunning

        statusText.setText(if (running) R.string.status_running else R.string.status_stopped)
        toggleButton.setText(if (running) R.string.stop_pet else R.string.start_pet)

        permissionText.setText(if (granted) R.string.permission_granted else R.string.permission_missing)
        permissionText.setTextColor(getColor(if (granted) R.color.ok else R.color.warning))
        permissionButton.visibility = if (granted) android.view.View.GONE else android.view.View.VISIBLE
    }

    private fun openOverlaySettings() {
        val intent = Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:$packageName"),
        )
        try {
            startActivity(intent)
        } catch (e: ActivityNotFoundException) {
            try {
                startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION))
            } catch (e2: ActivityNotFoundException) {
                Toast.makeText(this, R.string.permission_unavailable, Toast.LENGTH_LONG).show()
            }
        }
    }

    /** Android 13+: pide permiso para la notificación del servicio (solo una vez). */
    private fun requestNotificationPermissionOnce() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) return
        val prefs = PetPrefs.prefs(this)
        if (prefs.getBoolean(KEY_ASKED_NOTIFICATIONS, false)) return
        prefs.edit().putBoolean(KEY_ASKED_NOTIFICATIONS, true).apply()
        requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
    }

    private fun setupSeekBar(
        seekBar: SeekBar,
        label: TextView,
        min: Int,
        max: Int,
        initial: Int,
        onChange: (Int) -> Unit,
    ) {
        // Pasos de 10 %: el SeekBar va de 0 a N y se traduce a porcentaje.
        val steps = (max - min) / STEP
        seekBar.max = steps
        seekBar.progress = ((initial - min) / STEP).coerceIn(0, steps)
        label.text = getString(R.string.percent_value, initial)
        seekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar, progress: Int, fromUser: Boolean) {
                val value = min + progress * STEP
                label.text = getString(R.string.percent_value, value)
                if (fromUser) onChange(value)
            }

            override fun onStartTrackingTouch(bar: SeekBar) = Unit
            override fun onStopTrackingTouch(bar: SeekBar) = Unit
        })
    }

    private companion object {
        const val STEP = 10
        const val KEY_START_AFTER = "start_after_permission"
        const val KEY_ASKED_NOTIFICATIONS = "asked_notifications"
    }
}
