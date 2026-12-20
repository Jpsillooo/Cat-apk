package com.catapk.michi

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.widget.Button
import android.widget.Toast

/**
 * Selector rápido y ligero de juguetes, abierto desde la notificación o desde el
 * mosaico de Ajustes rápidos. Se cierra automáticamente al elegir un juguete.
 */
class ToyPickerActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_toy_picker)

        findViewById<View>(R.id.picker_backdrop).setOnClickListener { finish() }
        findViewById<View>(R.id.picker_card).setOnClickListener { /* evita cerrar al tocar la tarjeta */ }

        val active = PetService.activeToy
        bindToyButton(R.id.pick_laser, ToyType.LASER, active)
        bindToyButton(R.id.pick_yarn, ToyType.YARN, active)
        bindToyButton(R.id.pick_feather, ToyType.FEATHER, active)
        bindToyButton(R.id.pick_butterfly, ToyType.BUTTERFLY, active)

        val clearButton = findViewById<Button>(R.id.pick_clear)
        if (active != null) {
            clearButton.visibility = View.VISIBLE
            clearButton.setOnClickListener {
                PetService.clearToy(this)
                finish()
            }
        } else {
            clearButton.visibility = View.GONE
        }
    }

    private fun bindToyButton(viewId: Int, type: ToyType, active: ToyType?) {
        val btn = findViewById<Button>(viewId)
        btn.isSelected = (type == active)
        btn.setOnClickListener {
            if (!Settings.canDrawOverlays(this)) {
                Toast.makeText(this, R.string.permission_missing, Toast.LENGTH_SHORT).show()
                startActivity(Intent(this, SettingsActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP))
                finish()
                return@setOnClickListener
            }
            if (type == PetService.activeToy) {
                PetService.clearToy(this)
            } else {
                PetService.spawnToy(this, type)
            }
            finish()
        }
    }
}
