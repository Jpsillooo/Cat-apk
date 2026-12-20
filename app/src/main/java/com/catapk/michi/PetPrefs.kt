package com.catapk.michi

import android.content.Context
import android.content.SharedPreferences

/** Preferencias compartidas entre la pantalla de ajustes, los accesos rápidos y el servicio. */
object PetPrefs {
    private const val FILE = "michi_prefs"
    const val KEY_SIZE = "size_percent"
    const val KEY_SPEED = "speed_percent"
    const val KEY_EXPLORE_FULL_SCREEN = "explore_full_screen"
    const val KEY_AUTO_BUTTERFLY = "auto_butterfly"

    /** Altura base en dp del gato de pie en tabletas con tamaño 100 %. */
    const val BASE_HEIGHT_DP = 110f

    const val SIZE_MIN = 50
    const val SIZE_MAX = 200
    const val SPEED_MIN = 50
    const val SPEED_MAX = 200

    fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    /**
     * Altura base en dp según el ancho más pequeño de la pantalla:
     * más comedida en teléfonos y de 110 dp en tabletas (>= 600 dp).
     */
    fun baseHeightDp(context: Context): Float {
        val sw = context.resources.configuration.smallestScreenWidthDp
        if (sw <= 0) return BASE_HEIGHT_DP
        if (sw >= 600) return BASE_HEIGHT_DP
        return (sw * 0.185f).coerceIn(66f, 108f)
    }

    fun sizePercent(context: Context): Int =
        prefs(context).getInt(KEY_SIZE, 100).coerceIn(SIZE_MIN, SIZE_MAX)

    fun speedPercent(context: Context): Int =
        prefs(context).getInt(KEY_SPEED, 100).coerceIn(SPEED_MIN, SPEED_MAX)

    fun exploreFullScreen(context: Context): Boolean =
        prefs(context).getBoolean(KEY_EXPLORE_FULL_SCREEN, true)

    fun autoButterfly(context: Context): Boolean =
        prefs(context).getBoolean(KEY_AUTO_BUTTERFLY, true)

    fun setSizePercent(context: Context, value: Int) =
        prefs(context).edit().putInt(KEY_SIZE, value.coerceIn(SIZE_MIN, SIZE_MAX)).apply()

    fun setSpeedPercent(context: Context, value: Int) =
        prefs(context).edit().putInt(KEY_SPEED, value.coerceIn(SPEED_MIN, SPEED_MAX)).apply()

    fun setExploreFullScreen(context: Context, enabled: Boolean) =
        prefs(context).edit().putBoolean(KEY_EXPLORE_FULL_SCREEN, enabled).apply()

    fun setAutoButterfly(context: Context, enabled: Boolean) =
        prefs(context).edit().putBoolean(KEY_AUTO_BUTTERFLY, enabled).apply()
}
