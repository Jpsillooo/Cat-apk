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
import android.view.View
import android.widget.Button
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast

/**
 * Pantalla de ajustes de Michi: permiso de superposición, soltar/guardar al gato,
 * juguetes, modo de movimiento (toda la pantalla o solo abajo), tamaño y velocidad.
 */
class SettingsActivity : Activity() {

    private lateinit var statusText: TextView
    private lateinit var toggleButton: Button
    private lateinit var permissionText: TextView
    private lateinit var permissionButton: Button
    private lateinit var toysStatus: TextView
    private lateinit var toyClearBtn: Button
    private lateinit var toyButtons: Map<ToyType, Button>
    private lateinit var modeFullScreenBtn: Button
    private lateinit var modeBottomOnlyBtn: Button
    private lateinit var motionModeDesc: TextView
    private lateinit var sizeValue: TextView
    private lateinit var speedValue: TextView
    private lateinit var autoButterflySwitch: Switch
    private lateinit var preview: CatPreviewView

    /** Si el usuario pulsa "Soltar" o un juguete sin permiso, actuamos al volver con él. */
    private var startAfterPermission = false
    private var pendingToyAfterPermission: ToyType? = null

    private val serviceListener: () -> Unit = {
        runOnUiThread { updateUi() }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)

        // Desde Android 15 la app se dibuja de borde a borde: respetamos las barras del sistema.
        val root = findViewById<View>(R.id.root)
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
        toysStatus = findViewById(R.id.toys_status)
        toyClearBtn = findViewById(R.id.toy_clear_btn)
        modeFullScreenBtn = findViewById(R.id.mode_full_screen_btn)
        modeBottomOnlyBtn = findViewById(R.id.mode_bottom_only_btn)
        motionModeDesc = findViewById(R.id.motion_mode_desc)
        sizeValue = findViewById(R.id.size_value)
        speedValue = findViewById(R.id.speed_value)
        autoButterflySwitch = findViewById(R.id.auto_butterfly_switch)
        preview = findViewById(R.id.preview)

        toyButtons = mapOf(
            ToyType.LASER to findViewById(R.id.toy_laser_btn),
            ToyType.YARN to findViewById(R.id.toy_yarn_btn),
            ToyType.FEATHER to findViewById(R.id.toy_feather_btn),
            ToyType.BUTTERFLY to findViewById(R.id.toy_butterfly_btn),
        )

        startAfterPermission = savedInstanceState?.getBoolean(KEY_START_AFTER, false) ?: false
        pendingToyAfterPermission = savedInstanceState?.getString(KEY_PENDING_TOY)
            ?.let { runCatching { ToyType.valueOf(it) }.getOrNull() }

        toggleButton.setOnClickListener { onToggle() }
        permissionButton.setOnClickListener { openOverlaySettings() }

        for ((type, button) in toyButtons) {
            button.setOnClickListener { onToyClicked(type) }
        }
        toyClearBtn.setOnClickListener {
            PetService.clearToy(this)
            updateUi()
        }

        modeFullScreenBtn.setOnClickListener { selectMotionMode(MotionMode.FULL_SCREEN) }
        modeBottomOnlyBtn.setOnClickListener { selectMotionMode(MotionMode.BOTTOM_ONLY) }
        updateMotionModeUi(PetPrefs.motionMode(this))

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

        autoButterflySwitch.isChecked = PetPrefs.autoButterfly(this)
        autoButterflySwitch.setOnCheckedChangeListener { _, checked ->
            PetPrefs.setAutoButterfly(this, checked)
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(KEY_START_AFTER, startAfterPermission)
        pendingToyAfterPermission?.let { outState.putString(KEY_PENDING_TOY, it.name) }
    }

    override fun onStart() {
        super.onStart()
        PetService.addStateListener(serviceListener)
    }

    override fun onStop() {
        PetService.removeStateListener(serviceListener)
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        if (Settings.canDrawOverlays(this)) {
            val toy = pendingToyAfterPermission
            if (toy != null) {
                pendingToyAfterPermission = null
                startAfterPermission = false
                requestNotificationPermissionOnce()
                PetService.spawnToy(this, toy)
            } else if (startAfterPermission) {
                startAfterPermission = false
                startPet()
            }
        }
        updateUi()
    }

    private fun selectMotionMode(mode: MotionMode) {
        PetPrefs.setMotionMode(this, mode)
        updateMotionModeUi(mode)
    }

    private fun updateMotionModeUi(mode: MotionMode) {
        modeFullScreenBtn.isSelected = (mode == MotionMode.FULL_SCREEN)
        modeBottomOnlyBtn.isSelected = (mode == MotionMode.BOTTOM_ONLY)
        motionModeDesc.setText(
            if (mode == MotionMode.FULL_SCREEN) R.string.mode_full_screen_desc
            else R.string.mode_bottom_only_desc
        )
    }

    private fun onToggle() {
        if (PetService.isRunning) {
            PetService.stop(this)
            updateUi(runningOverride = false, toyOverride = null)
        } else if (!Settings.canDrawOverlays(this)) {
            startAfterPermission = true
            openOverlaySettings()
        } else {
            startPet()
        }
    }

    private fun onToyClicked(type: ToyType) {
        if (!Settings.canDrawOverlays(this)) {
            pendingToyAfterPermission = type
            openOverlaySettings()
            return
        }
        if (PetService.activeToy == type) {
            PetService.clearToy(this)
            updateUi(toyOverride = null)
        } else {
            requestNotificationPermissionOnce()
            PetService.spawnToy(this, type)
            updateUi(runningOverride = true, toyOverride = type)
        }
    }

    private fun startPet() {
        requestNotificationPermissionOnce()
        PetService.start(this)
        updateUi(runningOverride = true)
    }

    private fun updateUi(
        runningOverride: Boolean? = null,
        toyOverride: ToyType? = PetService.activeToy,
    ) {
        val granted = Settings.canDrawOverlays(this)
        val running = runningOverride ?: PetService.isRunning
        val activeToy = if (running) toyOverride else null

        statusText.setText(if (running) R.string.status_running else R.string.status_stopped)
        toggleButton.setText(if (running) R.string.stop_pet else R.string.start_pet)

        permissionText.setText(if (granted) R.string.permission_granted else R.string.permission_missing)
        permissionText.setTextColor(getColor(if (granted) R.color.ok else R.color.warning))
        permissionButton.visibility = if (granted) View.GONE else View.VISIBLE

        toysStatus.text = if (activeToy != null) {
            getString(R.string.toys_active_status, getString(activeToy.labelRes))
        } else {
            getString(R.string.toys_idle_status)
        }
        for ((type, button) in toyButtons) {
            button.isSelected = (type == activeToy)
        }
        toyClearBtn.visibility = if (activeToy != null) View.VISIBLE else View.GONE
        updateMotionModeUi(PetPrefs.motionMode(this))
    }

    private fun openOverlaySettings() {
        val intent = Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:$packageName"),
        )
        try {
            startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            try {
                startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION))
            } catch (_: ActivityNotFoundException) {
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
        const val KEY_PENDING_TOY = "pending_toy"
        const val KEY_ASKED_NOTIFICATIONS = "asked_notifications"
    }
}
