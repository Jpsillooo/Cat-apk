package com.catapk.michi

import android.content.Context
import android.content.SharedPreferences

/** Preferencias básicas compartidas entre la pantalla de ajustes y el servicio. */
object PetPrefs {
    private const val FILE = "michi_prefs"
    const val KEY_SIZE = "size_percent"
    const val KEY_SPEED = "speed_percent"

    /** Altura en dp del gato de pie con tamaño 100 %. */
    const val BASE_HEIGHT_DP = 110f

    const val SIZE_MIN = 50
    const val SIZE_MAX = 200
    const val SPEED_MIN = 50
    const val SPEED_MAX = 200

    fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun sizePercent(context: Context): Int =
        prefs(context).getInt(KEY_SIZE, 100).coerceIn(SIZE_MIN, SIZE_MAX)

    fun speedPercent(context: Context): Int =
        prefs(context).getInt(KEY_SPEED, 100).coerceIn(SPEED_MIN, SPEED_MAX)

    fun setSizePercent(context: Context, value: Int) =
        prefs(context).edit().putInt(KEY_SIZE, value.coerceIn(SIZE_MIN, SIZE_MAX)).apply()

    fun setSpeedPercent(context: Context, value: Int) =
        prefs(context).edit().putInt(KEY_SPEED, value.coerceIn(SPEED_MIN, SPEED_MAX)).apply()
}
